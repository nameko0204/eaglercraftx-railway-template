package dev.wing;

import org.bukkit.plugin.java.JavaPlugin;

/** Illusionary風の追尾する青い星だけを入れた、最小構成のプラグイン本体。 */
public class IllusionStar extends JavaPlugin {

    @Override
    public void onEnable() {
        StarBarrage stars = new StarBarrage(this);
        getCommand("star").setExecutor(stars);
        stars.start();
        getLogger().info("IllusionStar enabled");
    }
}
