/*
 * Decompiled with CFR 0.152.
 */
package com.bms.storedelivery;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import l.M.x.__v3_;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

public final class BMSStoreDelivery
extends JavaPlugin {
    private final Set<String> inFlight;
    private final HttpClient http;
    private BukkitTask pollTask;
    private volatile String lastError;
    private volatile long lastPollAt;

    public BMSStoreDelivery() {
        __v3_.v();
        this.inFlight = ConcurrentHashMap.newKeySet();
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5L)).build();
        this.lastError = "none";
        this.lastPollAt = 0L;
    }

    public void onEnable() {
        this.saveDefaultConfig();
        this.startPolling();
    }

    public void onDisable() {
        if (this.pollTask != null) {
            this.pollTask.cancel();
        }
    }

    private void startPolling() {
        if (this.pollTask != null) {
            this.pollTask.cancel();
            this.pollTask = null;
        }
        if (!this.getConfig().getBoolean("enabled", true)) {
            this.getLogger().warning("BMSStoreDelivery is disabled in config.yml.");
            return;
        }
        if (!this.isConfigured()) {
            this.getLogger().warning("Set store-url and plugin-secret in plugins/BMSStoreDelivery/config.yml, then /bmsstore reload.");
            return;
        }
        long ticks = (long)Math.max(5, this.getConfig().getInt("poll-interval-seconds", 10)) * 20L;
        this.pollTask = Bukkit.getScheduler().runTaskTimerAsynchronously((Plugin)this, this::poll, 60L, ticks);
        this.getLogger().info("Polling " + this.storeUrl() + " every " + ticks / 20L + "s for paid orders.");
    }

    private boolean isConfigured() {
        String url = this.storeUrl();
        String secret = this.getConfig().getString("plugin-secret", "");
        return url.startsWith("https://") && !url.contains("REPLACE") && secret != null && !secret.isBlank() && !secret.startsWith("REPLACE");
    }

    private String storeUrl() {
        String url = this.getConfig().getString("store-url", "");
        String string = url = url == null ? "" : url.trim();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        return url;
    }

    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String sub;
        if (!sender.hasPermission("bmsstore.admin")) {
            sender.sendMessage(String.valueOf(ChatColor.RED) + "You do not have permission to use this command.");
            return true;
        }
        switch (sub = args.length > 0 ? args[0].toLowerCase() : "") {
            case "reload": {
                this.reloadConfig();
                this.startPolling();
                sender.sendMessage(String.valueOf(ChatColor.AQUA) + "[BMSStore] Config reloaded.");
                break;
            }
            case "poll": {
                Bukkit.getScheduler().runTaskAsynchronously((Plugin)this, this::poll);
                sender.sendMessage(String.valueOf(ChatColor.GREEN) + "[BMSStore] Poll triggered.");
                break;
            }
            case "status": {
                long ago = this.lastPollAt == 0L ? -1L : (System.currentTimeMillis() - this.lastPollAt) / 1000L;
                sender.sendMessage(String.valueOf(ChatColor.AQUA) + "[BMSStore] Configured: " + (this.isConfigured() ? String.valueOf(ChatColor.GREEN) + "YES" : String.valueOf(ChatColor.RED) + "NO") + String.valueOf(ChatColor.AQUA) + " | Polling: " + (this.pollTask != null ? String.valueOf(ChatColor.GREEN) + "ON" : String.valueOf(ChatColor.RED) + "OFF") + String.valueOf(ChatColor.AQUA) + " | Last poll: " + String.valueOf(ChatColor.WHITE) + (String)(ago < 0L ? "never" : ago + "s ago") + String.valueOf(ChatColor.AQUA) + " | In flight: " + String.valueOf(ChatColor.YELLOW) + this.inFlight.size());
                sender.sendMessage(String.valueOf(ChatColor.AQUA) + "[BMSStore] Last error: " + String.valueOf(ChatColor.WHITE) + this.lastError);
                break;
            }
            default: {
                sender.sendMessage(String.valueOf(ChatColor.YELLOW) + "Usage: /bmsstore <reload|poll|status>");
            }
        }
        return true;
    }

    private void poll() {
        if (!this.isConfigured()) {
            return;
        }
        try {
            String id;
            JsonObject o;
            HttpResponse<String> res = this.send("GET", "/api/fulfillment/pending", null);
            this.lastPollAt = System.currentTimeMillis();
            if (res.statusCode() != 200) {
                this.lastError = "pending HTTP " + res.statusCode() + ": " + BMSStoreDelivery.truncate(res.body());
                return;
            }
            JsonObject root = JsonParser.parseString((String)res.body()).getAsJsonObject();
            ArrayList<String[]> candidates = new ArrayList<String[]>();
            for (JsonElement el : root.getAsJsonArray("orders")) {
                o = el.getAsJsonObject();
                id = o.get("id").getAsString();
                if (this.inFlight.contains(id)) continue;
                candidates.add(new String[]{id, o.get("ign").getAsString(), "give"});
            }
            if (root.has("refunds")) {
                for (JsonElement el : root.getAsJsonArray("refunds")) {
                    o = el.getAsJsonObject();
                    id = o.get("id").getAsString();
                    if (this.inFlight.contains("R:" + id)) continue;
                    candidates.add(new String[]{id, o.get("ign").getAsString(), "refund"});
                }
            }
            if (candidates.isEmpty()) {
                return;
            }
            Bukkit.getScheduler().runTask((Plugin)this, () -> {
                boolean requireOnline = this.getConfig().getBoolean("require-player-online", true);
                for (String[] c : candidates) {
                    boolean refund;
                    if (requireOnline && Bukkit.getPlayerExact((String)c[1]) == null || !this.inFlight.add((String)((refund = "refund".equals(c[2])) ? "R:" + c[0] : c[0]))) continue;
                    if (refund) {
                        Bukkit.getScheduler().runTaskAsynchronously((Plugin)this, () -> this.claimAndTakeBack(c[0]));
                        continue;
                    }
                    Bukkit.getScheduler().runTaskAsynchronously((Plugin)this, () -> this.claimAndDeliver(c[0]));
                }
            });
        }
        catch (Exception ex) {
            this.lastError = ex.getClass().getSimpleName() + ": " + ex.getMessage();
            this.getLogger().warning("Poll failed: " + this.lastError);
        }
    }

    private void claimAndDeliver(String orderId) {
        try {
            HttpResponse<String> res = this.send("POST", "/api/fulfillment/" + orderId + "/claim", "{}");
            if (res.statusCode() == 409) {
                this.inFlight.remove(orderId);
                return;
            }
            if (res.statusCode() != 200) {
                this.lastError = "claim HTTP " + res.statusCode() + ": " + BMSStoreDelivery.truncate(res.body());
                this.inFlight.remove(orderId);
                return;
            }
            JsonObject order = JsonParser.parseString((String)res.body()).getAsJsonObject().getAsJsonObject("order");
            String ign = order.get("ign").getAsString();
            String summary = order.get("summary").getAsString();
            ArrayList<String> commands = new ArrayList<String>();
            for (JsonElement c : order.getAsJsonArray("commands")) {
                commands.add(c.getAsString());
            }
            Bukkit.getScheduler().runTask((Plugin)this, () -> this.runCommands(orderId, ign, summary, commands));
        }
        catch (Exception ex) {
            this.lastError = "claim " + orderId + ": " + ex.getMessage();
            this.getLogger().warning(this.lastError);
            this.inFlight.remove(orderId);
        }
    }

    private void runCommands(String orderId, String ign, String summary, List<String> commands) {
        String broadcast;
        boolean allOk = true;
        for (String cmd : commands) {
            String clean = cmd.startsWith("/") ? cmd.substring(1) : cmd;
            this.getLogger().info("[Order " + orderId + "] /" + clean);
            try {
                if (Bukkit.dispatchCommand((CommandSender)Bukkit.getConsoleSender(), (String)clean)) continue;
                allOk = false;
            }
            catch (Exception ex) {
                allOk = false;
                this.getLogger().warning("[Order " + orderId + "] command threw: " + ex.getMessage());
            }
        }
        Player player = Bukkit.getPlayerExact((String)ign);
        if (player != null) {
            player.sendTitle(BMSStoreDelivery.colorize(this.getConfig().getString("messages.title", "&b&lBMS STORE")), BMSStoreDelivery.colorize(this.getConfig().getString("messages.subtitle", "").replace("{item}", summary).replace("{player}", ign)), 10, 70, 20);
            player.playSound(player.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 1.0f, 1.0f);
        }
        if ((broadcast = this.getConfig().getString("messages.broadcast", "")) != null && !broadcast.isBlank()) {
            Bukkit.broadcastMessage((String)BMSStoreDelivery.colorize(broadcast.replace("{player}", ign).replace("{item}", summary)));
        }
        boolean ok = allOk;
        Bukkit.getScheduler().runTaskAsynchronously((Plugin)this, () -> this.report(orderId, ok));
    }

    private void report(String orderId, boolean ok) {
        if (!ok) {
            this.getLogger().warning("[Order " + orderId + "] one or more commands reported failure \u2014 check console output.");
        }
        for (int attempt = 1; attempt <= 5; ++attempt) {
            try {
                HttpResponse<String> res = this.send("POST", "/api/fulfillment/" + orderId + "/delivered", "{}");
                if (res.statusCode() == 200) {
                    this.getLogger().info("[Order " + orderId + "] marked delivered.");
                    this.inFlight.remove(orderId);
                    return;
                }
                this.lastError = "delivered HTTP " + res.statusCode() + ": " + BMSStoreDelivery.truncate(res.body());
                if (res.statusCode() == 409) {
                    break;
                }
            }
            catch (Exception ex) {
                this.lastError = "delivered " + orderId + ": " + ex.getMessage();
            }
            try {
                Thread.sleep(2000L * (long)attempt);
                continue;
            }
            catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        this.getLogger().warning("[Order " + orderId + "] delivered in-game but could not confirm with the store: " + this.lastError);
    }

    private void claimAndTakeBack(String orderId) {
        String key = "R:" + orderId;
        try {
            HttpResponse<String> res = this.send("POST", "/api/fulfillment/" + orderId + "/refund-claim", "{}");
            if (res.statusCode() != 200) {
                if (res.statusCode() != 409) {
                    this.lastError = "refund-claim HTTP " + res.statusCode() + ": " + BMSStoreDelivery.truncate(res.body());
                }
                this.inFlight.remove(key);
                return;
            }
            JsonObject order = JsonParser.parseString((String)res.body()).getAsJsonObject().getAsJsonObject("order");
            String ign = order.get("ign").getAsString();
            String summary = order.get("summary").getAsString();
            ArrayList<String> commands = new ArrayList<String>();
            for (JsonElement c : order.getAsJsonArray("commands")) {
                commands.add(c.getAsString());
            }
            Bukkit.getScheduler().runTask((Plugin)this, () -> this.runTakeBack(orderId, ign, summary, commands));
        }
        catch (Exception ex) {
            this.lastError = "refund-claim " + orderId + ": " + ex.getMessage();
            this.getLogger().warning(this.lastError);
            this.inFlight.remove(key);
        }
    }

    private void runTakeBack(String orderId, String ign, String summary, List<String> commands) {
        Player player;
        boolean allOk = true;
        for (String cmd : commands) {
            String clean = cmd.startsWith("/") ? cmd.substring(1) : cmd;
            this.getLogger().info("[Refund " + orderId + "] /" + clean);
            try {
                if (Bukkit.dispatchCommand((CommandSender)Bukkit.getConsoleSender(), (String)clean)) continue;
                allOk = false;
            }
            catch (Exception ex) {
                allOk = false;
                this.getLogger().warning("[Refund " + orderId + "] command threw: " + ex.getMessage());
            }
        }
        if (commands.isEmpty()) {
            this.getLogger().warning("[Refund " + orderId + "] no take-back commands set for these products.");
        }
        if ((player = Bukkit.getPlayerExact((String)ign)) != null) {
            player.sendTitle(BMSStoreDelivery.colorize(this.getConfig().getString("messages.refund-title", "&c&lREFUNDED")), BMSStoreDelivery.colorize(this.getConfig().getString("messages.refund-subtitle", "&f{item} &7was removed").replace("{item}", summary).replace("{player}", ign)), 10, 70, 20);
            String chat = this.getConfig().getString("messages.refund-chat", "&8[&b&lBMS&8] &7Your purchase &f{item} &7was &crefunded&7 and removed from your account.");
            if (chat != null && !chat.isBlank()) {
                player.sendMessage(BMSStoreDelivery.colorize(chat.replace("{item}", summary).replace("{player}", ign)));
            }
            player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 1.0f, 0.8f);
        }
        boolean ok = allOk;
        Bukkit.getScheduler().runTaskAsynchronously((Plugin)this, () -> this.reportTakeBack(orderId, ok));
    }

    private void reportTakeBack(String orderId, boolean ok) {
        String key = "R:" + orderId;
        if (!ok) {
            this.getLogger().warning("[Refund " + orderId + "] one or more commands reported failure \u2014 check console output.");
        }
        for (int attempt = 1; attempt <= 5; ++attempt) {
            try {
                HttpResponse<String> res = this.send("POST", "/api/fulfillment/" + orderId + "/refund-done", "{}");
                if (res.statusCode() == 200) {
                    this.getLogger().info("[Refund " + orderId + "] items taken back.");
                    this.inFlight.remove(key);
                    return;
                }
                this.lastError = "refund-done HTTP " + res.statusCode() + ": " + BMSStoreDelivery.truncate(res.body());
                if (res.statusCode() == 409) {
                    break;
                }
            }
            catch (Exception ex) {
                this.lastError = "refund-done " + orderId + ": " + ex.getMessage();
            }
            try {
                Thread.sleep(2000L * (long)attempt);
                continue;
            }
            catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        this.getLogger().warning("[Refund " + orderId + "] taken back in-game but could not confirm with the store: " + this.lastError);
    }

    private HttpResponse<String> send(String method, String path, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(this.storeUrl() + path)).timeout(Duration.ofSeconds(10L)).header("Authorization", "Bearer " + this.getConfig().getString("plugin-secret", "")).header("Content-Type", "application/json").header("User-Agent", "BMSStoreDelivery/" + this.getDescription().getVersion());
        if ("POST".equals(method)) {
            b.POST(HttpRequest.BodyPublishers.ofString(body == null ? "{}" : body, StandardCharsets.UTF_8));
        } else {
            b.GET();
        }
        return this.http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static String truncate(String s) {
        if (s == null) {
            return "";
        }
        return s.length() > 200 ? s.substring(0, 200) + "..." : s;
    }

    private static String colorize(String text) {
        return ChatColor.translateAlternateColorCodes((char)'&', (String)(text == null ? "" : text));
    }
}

