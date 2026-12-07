package consumer;

/** Compiles only if each Sculk class below is on the compile classpath the consumer's build resolved. */
public final class ThroughBom {
    static final Class<?>[] LINKED = {
        studio.sculk.SculkResult.class,
        studio.sculk.text.GlyphWidths.class,
        studio.sculk.config.ConfigFile.class,
    };

    private ThroughBom() {
    }
}
