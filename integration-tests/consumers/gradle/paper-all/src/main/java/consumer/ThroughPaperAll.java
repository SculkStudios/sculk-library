package consumer;

/** Compiles only if each Sculk class below is on the compile classpath the consumer's build resolved. */
public final class ThroughPaperAll {
    static final Class<?>[] LINKED = {
        studio.sculk.SculkResult.class,
        studio.sculk.paper.PaperEvents.class,
        studio.sculk.inventory.MenuLayout.class,
    };

    private ThroughPaperAll() {
    }
}
