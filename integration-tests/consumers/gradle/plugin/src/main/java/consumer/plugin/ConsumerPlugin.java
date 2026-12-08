package consumer.plugin;

/** A Paper plugin whose Sculk modules the server loads through the loader the Sculk Gradle plugin generates. */
public final class ConsumerPlugin extends org.bukkit.plugin.java.JavaPlugin {
    @Override
    public void onEnable() {
        getLogger().info(studio.sculk.config.ConfigFile.class.getName());
    }
}
