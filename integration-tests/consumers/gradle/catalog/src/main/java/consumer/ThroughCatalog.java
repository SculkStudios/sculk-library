package consumer;

/** Compiles only if each Sculk class below is on the compile classpath the consumer's build resolved. */
public final class ThroughCatalog {
    static final Class<?>[] LINKED = {
        studio.sculk.command.Arguments.class,
        studio.sculk.cache.caffeine.CaffeineCacheKt.class,
    };

    private ThroughCatalog() {
    }
}
