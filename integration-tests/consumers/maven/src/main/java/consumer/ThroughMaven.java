package consumer;

/**
 * Compiles only if each Sculk class below is on the compile classpath Maven resolved: the first three
 * through sculk-paper-all, Sqlite through the BOM's version alone.
 */
public final class ThroughMaven {
    static final Class<?>[] LINKED = {
        studio.sculk.paper.PaperEvents.class,
        studio.sculk.inventory.MenuLayout.class,
        studio.sculk.config.ConfigFile.class,
        studio.sculk.data.sqlite.Sqlite.class,
    };

    private ThroughMaven() {
    }
}
