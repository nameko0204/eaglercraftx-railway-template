package dev.wing;

import org.bukkit.plugin.java.JavaPlugin;

/** Illusionary風の技(追尾する青い星 / チェス駒の突進)を入れたプラグイン本体。 */
public class IllusionStar extends JavaPlugin {

    private ChessCharge chess;

    @Override
    public void onEnable() {
        StarBarrage stars = new StarBarrage(this);
        getCommand("star").setExecutor(stars);
        stars.start();

        chess = new ChessCharge(this);
        getCommand("chess").setExecutor(chess);
        chess.start();

        getLogger().info("IllusionStar enabled");
    }

    @Override
    public void onDisable() {
        if (chess != null) {
            chess.cleanup();
        }
    }
}
