package consumer;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import studio.sculk.SculkFailure;
import studio.sculk.SculkResult;
import studio.sculk.data.Database;
import studio.sculk.data.MigrationScript;
import studio.sculk.data.sqlite.Sqlite;
import studio.sculk.execution.SculkScope;

/** Compiles only while the Java surface stays callable from Java: no Continuation, no mangled names, no Companion. */
public final class ThroughJava {
    private ThroughJava() {
    }

    static CompletableFuture<String> greet(SculkScope scope, Path folder) {
        var settings = Sqlite.file(folder.resolve("data.db"), "sqlite", Duration.ofSeconds(5));
        return Database.openAsync(scope, settings).thenCompose(opened -> switch (opened) {
            case SculkResult.Success<Database> success -> {
                Database database = success.getValue();
                List<MigrationScript> scripts = List.of();
                yield database.migrateAsync(scope, scripts)
                    .thenCompose(migrated -> database.connectionAsync(scope, connection -> "connected"))
                    .thenApply(ThroughJava::describe);
            }
            case SculkFailure failure -> CompletableFuture.completedFuture(failure.describe());
        });
    }

    private static String describe(SculkResult<String> result) {
        return switch (result) {
            case SculkResult.Success<String> success -> success.getValue();
            case SculkFailure failure -> failure.describe();
        };
    }
}
