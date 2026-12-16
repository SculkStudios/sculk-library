package studio.sculk.itest.loader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.bukkit.plugin.java.JavaPlugin;

/** Uses a library only the generated loader can supply, writes {@code results.properties} and stops the server. */
public final class LibraryLoaderPlugin extends JavaPlugin {
    @Override
    public void onEnable() {
        String result;
        try {
            Class<?> library = Class.forName("kotlin.KotlinVersion", true, getClass().getClassLoader());
            String source = library.getProtectionDomain().getCodeSource().getLocation().getPath();
            result = (source.contains("/libraries/org/jetbrains/kotlin/") ? "PASS " : "FAIL ") + library.getField("CURRENT").get(null);
        } catch (ReflectiveOperationException failure) {
            result = "FAIL " + failure;
        }
        try {
            Path folder = Files.createDirectories(getDataFolder().toPath());
            Files.writeString(folder.resolve("results.properties"), "the-loader-supplied-the-library=" + result + "\n");
        } catch (IOException failure) {
            getSLF4JLogger().error("Could not write the results.", failure);
        }
        getServer().getGlobalRegionScheduler().run(this, task -> getServer().shutdown());
    }
}
