# ADR-0036: Repositories, transactions and the data fake

**Status**: Accepted · **Date**: 2026-11-17 · **Supersedes**: —

## Context

ADR-0014 settles the transport: JDBC and HikariCP behind suspend repositories generated from
kotlinx.serialization descriptors, a dispatcher bounded to the pool size, driver modules that never
bundle their driver, and a real-engine suite that fails when an engine is skipped. It leaves open the
shape of the repository API, how a transaction reaches repositories, how a coroutine waits for a
connection, how text compares across engines, where migration warnings go, and where the fake lives.
Sculk 5 answered some of these by accident: MySQL's default collation made `Steve` and `steve ` the
same key there and different keys on SQLite and PostgreSQL, and its `REPLACE INTO` upsert deleted
rows it should have updated.

## Decision

- **Shape.** `database.repository<T, K>("table")` maps a `@Serializable` class with exactly one
  `@Id` property to a table the caller names; `K` is checked against the key's storage type. Columns
  take the property's serial name verbatim, quoted by the dialect, and every name must be a plain
  identifier of at most 63 characters (PostgreSQL's limit), so a name valid on one engine is valid on
  all. A property is a boolean, number, character, string, enum (stored by serial name) or a value
  class over one; anything else is refused when the repository is created. Repositories offer insert,
  upsert, their batch forms, find by id, find all, find by one property's equality, count and delete;
  every value is a bound parameter.
- **Generated keys.** An `Int` or `Long` key marked `@GeneratedKey` is numbered by the engine
  (`INTEGER PRIMARY KEY AUTOINCREMENT`, `AUTO_INCREMENT`, `SERIAL`/`BIGSERIAL`) and never reused;
  `insertAndGetKey` reads it back through `RETURNING` on SQLite 3.35+, MariaDB 10.5+ and PostgreSQL, and
  through `getGeneratedKeys` on MySQL, which has no `RETURNING`.
- **Query DSL.** A `Field<V>` names a property by its serial name and carries `V`'s serializer, so a
  value is encoded at the call exactly as a row is. Conditions are named infix functions (`eq`, `ne`,
  `lt`, `le`, `gt`, `ge`, `isIn`, `like`, `isNull`, `and`, `or`), never operator overloads, and
  compile to one prepared statement whose identifiers come only from the entity schema, quoted by
  the dialect. Repositories gain `select` (order, limit, offset), `count`, `exists`, `update` with
  `setTo` assignments and `delete`. Results are identical everywhere: text compares and sorts by code
  point (PostgreSQL adds `COLLATE "C"`), nulls sort first ascending (PostgreSQL adds `NULLS
  FIRST/LAST`), `ne` matches null columns, `like` is case-sensitive (SQLite runs it as `GLOB` with the
  pattern translated), and a `Float` binds as its exact `Double` so MySQL's single-precision columns
  compare as the others do. The engine suite runs the same queries on each engine and on
  `FakeDatabase` and compares the rows.
- **Versioned scripts.** `database.migrate(scripts)` takes `MigrationScript(version, description,
  statements)`, Flyway-shaped without Flyway: a history table (`sculk_schema_history` by default:
  version, description, SHA-256 checksum over the trimmed statements with line endings normalised,
  installer, time, duration, success), versions applied in order, each script and its history row in
  one transaction. Nothing runs when an applied script's checksum changed, an applied version has no
  script, a new script is older than the latest applied, or an earlier run failed part-way; that is
  `MigrationRefused`, which names the version and the repair. Concurrent starts take an engine lock:
  `GET_LOCK` (named from the database and history table) on MySQL and MariaDB, a session advisory
  lock polled with `pg_try_advisory_lock` on PostgreSQL, both bounded at two minutes; on SQLite the
  pool's single connection serialises a server, and `transaction_mode=IMMEDIATE`, now a connection
  default, makes a second process wait for the writer and then find the script recorded. Where DDL
  commits implicitly (MySQL, MariaDB) a failed script is recorded with `success = false` and blocks
  later runs until an operator repairs it; where DDL is transactional it rolls back and is retried.
- **Waiting for a connection.** A coroutine takes one of `maximumPoolSize` semaphore permits before
  it asks the pool, so `getConnection()` never waits, and the wait for a permit suspends rather than
  blocks, up to `connectionTimeout`, then fails with `Timeout`. JDBC runs on
  `Dispatchers.IO.limitedParallelism(maximumPoolSize)` and the caller resumes in its own context.
- **Transactions.** `database.transaction { }` puts its connection in the coroutine context under a
  key private to that database, so every repository of that database called inside it, from any
  context, joins it; the block itself runs in the caller's context. Any failed operation inside marks
  the transaction for rollback even if the block carries on, because PostgreSQL aborts the
  transaction anyway and the other engines would otherwise commit half the work. Cancellation rolls
  back and rethrows; an inner transaction on the same database joins the outer one. Opening a
  connection and committing are non-cancellable, so a connection is always returned and a commit that
  ran is reported as one.
- **Text compares exactly everywhere.** MySQL and MariaDB columns use binary no-pad collations
  (`utf8mb4_0900_bin`, `utf8mb4_nopad_bin`), and text keys are `VARCHAR(255)` there, so every engine
  refuses a text key over 255 characters before the statement is sent.
- **Migration reports, never guesses.** Missing tables are created, new properties get nullable
  columns, and a null in a column whose property has a default reads as the default. Renames, type
  changes, nullability conflicts, a different primary key and unmodelled `NOT NULL` columns become
  sentences passed to the `onWarning` callback of `Database.open`; `sculk-data` has no logger of its
  own because it depends only on core and coroutines.
- **The fake lives in the module.** `FakeDatabase` is in `studio.sculk.data.testing`, as
  `FakeScenes` is (ADR-0032): it shares the schema rules and the codec, so rows read back as an engine
  returns them, and `sculk-testkit` stays free of HikariCP. It runs transactions one at a time and
  throws for a repository call from outside the open transaction, the isolation it cannot model. It
  evaluates the query DSL with the engines' semantics through the same validation, and its `migrate`
  plans and records versions and checksums with the engines' rules but runs no SQL, which it says.
- **The engine suite is its own project.** `integration-tests/databases` runs the same contract on
  SQLite, MySQL 8.4, MariaDB 11.8 and PostgreSQL 18 through Testcontainers in `verifyDatabases`,
  which fails when any engine class ran nothing or skipped anything. `build` does not need Docker.

## Alternatives considered

| Alternative | Why not |
| --- | --- |
| Table and key from annotations alone (`@Table`) | The table is deployment data, often prefixed per server; naming it at the call keeps the entity reusable. |
| snake_case column names | Sculk 5 used property names verbatim; converting would make every 5.x table look renamed. |
| A transaction receiver (`transaction { accounts.insert(...) }` on a `Transaction` scope) | A receiver would need repository overloads per scope and reads as an ambiguous nested receiver; the context element joins every repository without changing its API. |
| Waiting inside `getConnection()` on the bounded dispatcher | Holds a dispatcher thread while a suspended transaction keeps its connection, and can exhaust the dispatcher while every connection is idle in a suspended block. |
| Engine default collations | The same key would be one row on MySQL and two on PostgreSQL. |
| Fakes in `sculk-testkit` | Would put HikariCP and the codec on every plugin's test classpath, or duplicate the schema rules the fake must share. |
| Savepoints for nested transactions | Not portable to every engine's behaviour after an error; joining is predictable and enough for this slice. |
| Flyway or Liquibase for scripts | Flyway core pulls Jackson and is heavy for a plugin; Liquibase is FSL-licensed (research E2). The history shape is borrowed, not the library. |
| Operator overloads or property references (`Account::balance greater 5`) | CLAUDE.md forbids operator DSLs; a property reference gives the Kotlin name, not the serial name the column uses. |
| `like` as SQL `LIKE` on SQLite with `PRAGMA case_sensitive_like` | The pragma is deprecated upstream; `GLOB` is case-sensitive and the pattern translates exactly. |
| Refusing `Float` equality | Binding the float's exact double makes MySQL's single-precision comparison agree with the other engines, which the suite checks. |
| One lock table for every engine | A crashed holder leaves a row behind; session locks die with the session. |

## Consequences

Repository semantics are identical on the four engines and in the fake, and the suite proves it on
every CI run. Writing a value of a retyped column can still fail on a strict engine (PostgreSQL)
until the operator converts it; the warning says so. A plugin cannot store nested data in one row;
nested data goes in its own table until a JSON column type is decided. Shutdown saves cannot block on
a suspend repository, which THREADING.md rule 8 requires; that stays open for the lifecycle. A script
that fails part-way on MySQL or MariaDB needs an operator; the refusal says which version and what to
do. `parse` does not understand dollar quoting or bodies with their own `;`; those scripts pass a
statement list. SQLite's oldest supported version rises from 3.24 to 3.35 for `RETURNING`; Paper
ships 3.49. Revisit the collation choice if a supported engine drops the no-pad binary collations,
and the fake's isolation refusal if tests need overlapping transactions.
