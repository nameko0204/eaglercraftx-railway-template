package dev.wing;

import org.bukkit.plugin.java.JavaPlugin;

/** Illusionary風の技(追尾する青い星 / チェス駒の突進 / 幻影の姿 / 曲)を入れたプラグイン本体。 */
public class IllusionStar extends JavaPlugin {

    private ChessCharge chess;
    private IllusionForm form;
    private PhantomSkill phantom;
    private LuminositySkill luminosity;

    @Override
    public void onEnable() {
        StarBarrage stars = new StarBarrage(this);
        getCommand("star").setExecutor(stars);
        stars.start();

        chess = new ChessCharge(this);
        getCommand("chess").setExecutor(chess);
        chess.start();

        form = new IllusionForm(this);
        getCommand("illusion").setExecutor(form);
        form.start();

        IllusionSong song = new IllusionSong(this);
        getCommand("illu").setExecutor(song);
        song.start();

        GomuZero gomu = new GomuZero(this);
        getCommand("gomu").setExecutor(gomu);
        gomu.start();

        phantom = new PhantomSkill(this);
        getCommand("phantom").setExecutor(phantom);
        phantom.start();

        LotusSkill lotus = new LotusSkill(this);
        getCommand("lotus").setExecutor(lotus);
        lotus.start();

        luminosity = new LuminositySkill(this);
        getCommand("luminosity").setExecutor(luminosity);
        luminosity.start();

        getLogger().info("IllusionStar enabled");
    }

    @Override
    public void onDisable() {
        if (chess != null) {
            chess.cleanup();
        }
        if (luminosity != null) {
            luminosity.cleanup();
        }
        if (phantom != null) {
            phantom.cleanup();
        }
        if (form != null) {
            form.cleanup();
        }
    }
}
