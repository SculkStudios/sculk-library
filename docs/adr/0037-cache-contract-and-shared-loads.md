# ADR-0037: One cache contract, with shared loads coordinated above the backends

**Status**: Accepted · **Date**: 2026-11-17 · **Supersedes**: —

## Context

ADR-0014 makes caching its own module family: `sculk-cache` for the contract, `sculk-cache-caffeine`
for a local backend, `sculk-cache-valkey` for a shared one, and `sculk-data` never depends on any of
them. Plugins cache what they load from a database or a web API, mostly keyed by player, and the
mistakes that matter are the same in every backend: a burst of misses for one key running one query
each, a failed query cached as if it were an answer, a slow load writing back a value someone has
since changed or invalidated, and a cancelled caller cancelling the load others are waiting on.
Caffeine solves part of this for its own `AsyncCache` with `CompletableFuture`s, but not cancellation
by waiter count, not `SculkResult` failures, and not for a remote backend.

## Decision

- **A suspend contract over `SculkResult`.** `Cache<K, V>.get(key) { load }` takes a load returning
  `SculkResult<V?>`, as a Sculk repository does, and returns it. Success with null is an absence,
  kept for `CacheSettings.absentFor` if set. A failure or a thrown exception reaches every waiter and
  is never cached. `getIfPresent` returns a sealed `CacheLookup` (`Present`, `Absent`, `Missing`), so
  a remembered absence is distinct from no entry. `put`, `invalidate`, `invalidateAll` and
  `invalidateIf` neither suspend nor fail.
- **Loads are coordinated once, above a store.** An internal `CacheStore` only holds entries and
  expires them; one coordinator (`storeBackedCache`) keeps the loads in flight in a
  `ConcurrentHashMap`. A load may write only while it is still the registered flight for its key,
  checked and written inside one `compute`; `put` and invalidation unregister the flight the same way,
  so a load that started before them cannot store a stale value after them. Every backend therefore
  has the same stampede, failure and cancellation behaviour, proved by one contract test suite (test
  fixtures of `sculk-cache`, not published) that each backend runs unchanged.
- **Loads belong to the cache's scope, not to a caller.** A cache is created in a `CoroutineScope`;
  its loads are children of a supervisor job under it, so closing the scope cancels them and empties
  the cache. A load runs in its first caller's context minus that caller's job, or in an explicit
  `loadContext`. Waiters are counted: cancelling one only stops it waiting, and the load is cancelled
  when the count reaches zero. If something else cancels the load, such as a Folia entity scheduler
  retiring under it, the waiters still present load again in their own context. A
  `CancellationException` the load throws while not cancelled (its own `withTimeout`) becomes
  `SculkFailure.OperationFailed`, so callers are not silently cancelled.
- **Expiry from one function, on the Sculk clock.** `CacheSettings` holds a required `maximumSize`,
  optional `expireAfterWrite` and `expireAfterAccess` (both apply, the first to pass wins) and
  `absentFor` (not extended by reads). Both stores compute remaining life from the same function over
  `SculkClock.monotonicNanos`, so `FakeClock` drives every backend.
- **Two in-process backends.** `Cache.local` is an access-ordered `LinkedHashMap` under one lock with
  LRU eviction and no dependencies. `Cache.caffeine` uses Caffeine 3.3.1 (Apache-2.0, already on the
  licence allow-list) as an `implementation` dependency: a variable `Expiry` built from the shared
  function, the Sculk clock as its ticker, and maintenance on the calling thread so the bound holds
  when a write returns. No Caffeine type appears in the API.
- **No fake in `sculk-testkit`.** The local cache needs no server and takes a clock, so plugin tests
  use the real implementation; a fake would model the same contract less faithfully.
- **Everything is `@SculkExperimental`.** The store interface and coordinator factory are
  `@SculkInternal`, for Sculk's own backends.

## Alternatives considered

| Alternative | Why not |
| --- | --- |
| Each backend implements `Cache` itself, the Caffeine one on `AsyncCache` | Stampede, failure, cancellation and invalidation races would be written and tested once per backend; Caffeine's futures cannot count waiters or carry `SculkResult` failures. |
| Run loads in the first caller's job | Cancelling that caller would fail every other waiter. |
| Run loads on a fixed dispatcher chosen by Sculk | Sculk cannot know whether a load does I/O or is in-memory work; the caller's context plus an optional `loadContext` keeps the choice with the plugin, and the guide recommends `Async` for I/O. |
| Loads throwing for absence or failure | `SculkResult` is the contract for fallible I/O; exceptions stay for programmer errors. |
| An unbounded default size | A cache keyed by player that is never bounded is a leak; a required size makes the choice explicit. |
| Suspending `put` and invalidation, for a future remote backend | Local callers would pay for it on every call; a shared backend can publish invalidations asynchronously behind the same non-suspending calls. Revisit with `sculk-cache-valkey`. |
| Publish the contract tests | Third-party backends are not a goal yet; the store interface is internal. |

## Consequences

Plugins get one cache API whose behaviour does not depend on the backend, and a backend is a store
of a few dozen lines. Every load costs a map entry and a coroutine, which is small next to the I/O
it replaces; hits never touch the coordinator. `invalidateIf` visits every entry. `sculk-cache-valkey`
will need serialisation and a remote store, and may need the store interface to grow suspending
reads; the interface is internal, so that is not a breaking change.
