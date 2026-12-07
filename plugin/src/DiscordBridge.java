import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.plugin.java.JavaPlugin;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Two-way Discord bridge with no extra libraries.
 * Game -> Discord: REST POST to the channel. Discord -> game: gateway websocket (MESSAGE_CREATE).
 * Needs DISCORD_BOT_TOKEN and DISCORD_CHANNEL_ID; does nothing if either is missing.
 */
public class DiscordBridge implements WebSocket.Listener {
    private static final int INTENTS = (1 << 0) | (1 << 9) | (1 << 15); // GUILDS, GUILD_MESSAGES, MESSAGE_CONTENT

    private final JavaPlugin plugin;
    private final String token;
    private final String channelId;      // commands and their results
    private final java.util.List<String> chatChannels = new java.util.ArrayList<>();  // game chat, join/leave, Discord -> game (comma-separated in env)
    private final HttpClient http = HttpClient.newHttpClient();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
    private final StringBuilder buffer = new StringBuilder();
    private volatile WebSocket socket;
    private volatile Integer seq = null;
    private volatile String botId = null;
    private volatile boolean stopped = false;
    private ScheduledFuture<?> heartbeat;
    private final java.util.Set<String> commandUsers = new java.util.HashSet<>();

    public DiscordBridge(JavaPlugin plugin, String token, String channelId) {
        this.plugin = plugin;
        this.token = token;
        this.channelId = channelId;
        String cc = System.getenv("DISCORD_CHAT_CHANNEL_ID");
        if (cc == null || cc.trim().isEmpty()) chatChannels.add(channelId);
        else for (String c : cc.split(",")) if (!c.trim().isEmpty()) chatChannels.add(c.trim());
        String ids = System.getenv("DISCORD_ADMIN_IDS");
        if (ids == null || ids.trim().isEmpty()) ids = "992828767170998354";
        for (String id : ids.split(",")) if (!id.trim().isEmpty()) commandUsers.add(id.trim());
    }

    public void start() {
        connect();
    }

    public void stop() {
        stopped = true;
        if (heartbeat != null) heartbeat.cancel(true);
        WebSocket s = socket;
        if (s != null) s.sendClose(1000, "bye");
        scheduler.shutdownNow();
    }

    private void connect() {
        if (stopped) return;
        http.newWebSocketBuilder()
            .buildAsync(URI.create("wss://gateway.discord.gg/?v=10&encoding=json"), this)
            .whenComplete((ws, err) -> {
                if (err != null) {
                    plugin.getLogger().warning("Discord gateway connect failed: " + err.getMessage());
                    reconnectLater();
                }
            });
    }

    private void reconnectLater() {
        if (stopped) return;
        try { scheduler.schedule(this::connect, 10, TimeUnit.SECONDS); } catch (Exception ignored) { }
    }

    // ---- game -> Discord ----
    public void send(String text) { sendTo(channelId, text); }

    public void sendChat(String text) { for (String c : chatChannels) sendTo(c, text); }

    private void sendTo(String channel, String text) {
        if (stopped || text == null || text.isEmpty()) return;
        JsonObject body = new JsonObject();
        body.addProperty("content", text.length() > 1900 ? text.substring(0, 1900) : text);
        JsonObject allowed = new JsonObject();
        allowed.add("parse", new com.google.gson.JsonArray());
        body.add("allowed_mentions", allowed);
        HttpRequest req = HttpRequest.newBuilder(URI.create("https://discord.com/api/v10/channels/" + channel + "/messages"))
            .header("Authorization", "Bot " + token)
            .header("Content-Type", "application/json")
            .header("User-Agent", "DiscordBot (AdminTag, 1.0)")
            .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
            .build();
        http.sendAsync(req, HttpResponse.BodyHandlers.ofString()).whenComplete((res, err) -> {
            if (err != null) plugin.getLogger().warning("Discord send failed: " + err.getMessage());
            else if (res.statusCode() >= 300) plugin.getLogger().warning("Discord send HTTP " + res.statusCode());
        });
    }

    // ---- Discord -> game ----
    @Override
    public void onOpen(WebSocket ws) {
        socket = ws;
        ws.request(1);
    }

    @Override
    public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
        buffer.append(data);
        if (last) {
            String msg = buffer.toString();
            buffer.setLength(0);
            try { handle(ws, new JsonParser().parse(msg).getAsJsonObject()); }
            catch (Exception e) { plugin.getLogger().warning("Discord payload error: " + e.getMessage()); }
        }
        ws.request(1);
        return null;
    }

    private void handle(WebSocket ws, JsonObject p) {
        int op = p.get("op").getAsInt();
        if (p.has("s") && !p.get("s").isJsonNull()) seq = p.get("s").getAsInt();
        if (op == 10) {
            long interval = p.getAsJsonObject("d").get("heartbeat_interval").getAsLong();
            if (heartbeat != null) heartbeat.cancel(true);
            heartbeat = scheduler.scheduleAtFixedRate(() -> {
                JsonObject hb = new JsonObject();
                hb.addProperty("op", 1);
                if (seq == null) hb.add("d", com.google.gson.JsonNull.INSTANCE); else hb.addProperty("d", seq);
                ws.sendText(hb.toString(), true);
            }, interval, interval, TimeUnit.MILLISECONDS);
            JsonObject d = new JsonObject();
            d.addProperty("token", token);
            d.addProperty("intents", INTENTS);
            JsonObject props = new JsonObject();
            props.addProperty("os", "linux");
            props.addProperty("browser", "AdminTag");
            props.addProperty("device", "AdminTag");
            d.add("properties", props);
            JsonObject id = new JsonObject();
            id.addProperty("op", 2);
            id.add("d", d);
            ws.sendText(id.toString(), true);
        } else if (op == 0) {
            String t = p.get("t").getAsString();
            JsonObject d = p.getAsJsonObject("d");
            if (t.equals("READY")) {
                botId = d.getAsJsonObject("user").get("id").getAsString();
                plugin.getLogger().info("Discord bridge connected as " + d.getAsJsonObject("user").get("username").getAsString());
            } else if (t.equals("MESSAGE_CREATE")) {
                final String chan = d.get("channel_id").getAsString();
                if (!channelId.equals(chan) && !chatChannels.contains(chan)) return;
                JsonObject author = d.getAsJsonObject("author");
                if (author.has("bot") && author.get("bot").getAsBoolean()) return;
                if (botId != null && botId.equals(author.get("id").getAsString())) return;
                String authorId = author.get("id").getAsString();
                String raw = d.get("content").getAsString().trim();
                if (raw.startsWith("!")) {
                    runCommand(chan, authorId, raw.substring(1).trim());
                    return;
                }
                if (!chatChannels.contains(chan)) return; // only the chat channel is relayed into the game
                String name = author.get("username").getAsString();
                if (d.has("member") && !d.get("member").isJsonNull()) {
                    JsonObject m = d.getAsJsonObject("member");
                    if (m.has("nick") && !m.get("nick").isJsonNull()) name = m.get("nick").getAsString();
                }
                String content = d.get("content").getAsString().replace('\n', ' ');
                if (content.isEmpty()) return;
                final String line = ChatColor.BLUE + "[Discord] " + ChatColor.RESET + name + ": " + content;
                Bukkit.getScheduler().runTask(plugin, () -> Bukkit.broadcastMessage(line));
            }
        } else if (op == 7 || op == 9) { // reconnect / invalid session
            ws.sendClose(4000, "reconnect");
        }
    }

    /** Runs a console command for allowed Discord users (!lock, !time set day, ...). */
    private void runCommand(final String chan, String userId, String cmd) {
        if (!commandUsers.contains(userId)) {
            sendTo(chan, ":no_entry: コマンドを実行する権限がありません");
            return;
        }
        if (cmd.startsWith("/")) cmd = cmd.substring(1).trim();
        if (cmd.isEmpty()) return;
        String first = cmd.split("\\s+")[0].toLowerCase();
        if (first.equals("stop") || first.equals("restart") || first.equals("reload")) {
            sendTo(chan, ":no_entry: `" + first + "` はここでは使えません。サーバーを再起動するなら `!refresh` を使ってください");
            return;
        }
        final String c = cmd;
        Bukkit.getScheduler().runTask(plugin, () -> {
            final java.util.List<String> lines = new java.util.concurrent.CopyOnWriteArrayList<>();
            final org.apache.logging.log4j.core.Logger root =
                (org.apache.logging.log4j.core.Logger) org.apache.logging.log4j.LogManager.getRootLogger();
            final org.apache.logging.log4j.core.appender.AbstractAppender cap =
                new org.apache.logging.log4j.core.appender.AbstractAppender("AdminTagCapture", null, null) {
                    @Override
                    public void append(org.apache.logging.log4j.core.LogEvent e) {
                        lines.add(e.getMessage().getFormattedMessage());
                    }
                };
            cap.start();
            root.addAppender(cap);
            boolean ok;
            try {
                ok = Bukkit.dispatchCommand(Bukkit.getConsoleSender(), c);
            } catch (Throwable t) {
                ok = false;
                lines.add("エラー: " + t);
            }
            final boolean result = ok;
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                root.removeAppender(cap);
                cap.stop();
                StringBuilder sb = new StringBuilder();
                for (String l : lines) {
                    String clean = l.replaceAll("\u001B\\[[0-9;]*m", "").replaceAll("\u00A7.", "").trim();
                    if (!clean.isEmpty()) sb.append(clean).append('\n');
                }
                String out = sb.toString().trim();
                if (out.length() > 1500) out = out.substring(0, 1500) + "\n...";
                String head = result ? ":white_check_mark: 実行しました: `" + c + "`"
                                     : ":x: 実行できませんでした (不明なコマンドか引数の誤り): `" + c + "`";
                sendTo(chan, out.isEmpty() ? head + "\n(出力なし)" : head + "\n```\n" + out.replace("```", "'''") + "\n```");
            }, 20L);
        });
    }

    @Override
    public CompletionStage<?> onClose(WebSocket ws, int code, String reason) {
        if (heartbeat != null) heartbeat.cancel(true);
        if (code == 4004 || code == 4014) {
            plugin.getLogger().severe("Discord rejected the bot (code " + code + "): check the token and Message Content intent.");
            return null;
        }
        reconnectLater();
        return null;
    }

    @Override
    public void onError(WebSocket ws, Throwable error) {
        plugin.getLogger().warning("Discord gateway error: " + error.getMessage());
        if (heartbeat != null) heartbeat.cancel(true);
        reconnectLater();
    }
}
