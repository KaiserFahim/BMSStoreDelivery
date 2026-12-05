package com.bms.storedelivery;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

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

/**
 * BMSStoreDelivery 2.1
 *
 * Flow (all HTTP happens off the main thread, all game actions on it):
 *   1. GET  /api/fulfillment/pending           -> paid orders waiting for delivery
 *   2. main thread: skip buyers who are offline (if require-player-online)
 *   3. POST /api/fulfillment/{id}/claim         -> atomic; only ONE server can win the claim
 *   4. main thread: dispatch the console commands, show title + broadcast
 *   5. POST /api/fulfillment/{id}/delivered     -> order closed, never delivered again
 *
 * The Worker only hands out an order once (queued -> delivering), so even if two servers or
 * two poll cycles see the same order, commands run once. If the server crashes between 3 and
 * 5 the order stays "delivering" and shows in /admin for staff to check and re-queue.
 */
public final class BMSStoreDelivery extends JavaPlugin {

    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private BukkitTask pollTask;
    private volatile String lastError = "none";
    private volatile long lastPollAt = 0;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        startPolling();
    }

    @Override
    public void onDisable() {
        if (pollTask != null) pollTask.cancel();
    }

    private void startPolling() {
        if (pollTask != null) {
            pollTask.cancel();
            pollTask = null;
        }
        if (!getConfig().getBoolean("enabled", true)) {
            getLogger().warning("BMSStoreDelivery is disabled in config.yml.");
            return;
        }
        if (!isConfigured()) {
            getLogger().warning("Set store-url and plugin-secret in plugins/BMSStoreDelivery/config.yml, then /bmsstore reload.");
            return;
        }
        long ticks = Math.max(5, getConfig().getInt("poll-interval-seconds", 10)) * 20L;
        pollTask = Bukkit.getScheduler().runTaskTimerAsynchronously(this, this::poll, 60L, ticks);
        getLogger().info("Polling " + storeUrl() + " every " + ticks / 20 + "s for paid orders.");
    }

    private boolean isConfigured() {
        String url = storeUrl();
        String secret = getConfig().getString("plugin-secret", "");
        return url.startsWith("https://") && !url.contains("REPLACE") && secret != null && !secret.isBlank() && !secret.startsWith("REPLACE");
    }

    private String storeUrl() {
        String url = getConfig().getString("store-url", "");
        url = url == null ? "" : url.trim();
        while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
        return url;
    }

    // ------------------------------------------------------------------ commands
    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("bmsstore.admin")) {
            sender.sendMessage(ChatColor.RED + "You do not have permission to use this command.");
            return true;
        }
        String sub = args.length > 0 ? args[0].toLowerCase() : "";
        switch (sub) {
            case "reload" -> {
                reloadConfig();
                startPolling();
                sender.sendMessage(ChatColor.AQUA + "[BMSStore] Config reloaded.");
            }
            case "poll" -> {
                Bukkit.getScheduler().runTaskAsynchronously(this, this::poll);
                sender.sendMessage(ChatColor.GREEN + "[BMSStore] Poll triggered.");
            }
            case "status" -> {
                long ago = lastPollAt == 0 ? -1 : (System.currentTimeMillis() - lastPollAt) / 1000;
                sender.sendMessage(ChatColor.AQUA + "[BMSStore] Configured: " + (isConfigured() ? ChatColor.GREEN + "YES" : ChatColor.RED + "NO")
                        + ChatColor.AQUA + " | Polling: " + (pollTask != null ? ChatColor.GREEN + "ON" : ChatColor.RED + "OFF")
                        + ChatColor.AQUA + " | Last poll: " + ChatColor.WHITE + (ago < 0 ? "never" : ago + "s ago")
                        + ChatColor.AQUA + " | In flight: " + ChatColor.YELLOW + inFlight.size());
                sender.sendMessage(ChatColor.AQUA + "[BMSStore] Last error: " + ChatColor.WHITE + lastError);
            }
            default -> sender.sendMessage(ChatColor.YELLOW + "Usage: /bmsstore <reload|poll|status>");
        }
        return true;
    }

    // ------------------------------------------------------------------ polling (async)
    private void poll() {
        if (!isConfigured()) return;
        try {
            HttpResponse<String> res = send("GET", "/api/fulfillment/pending", null);
            lastPollAt = System.currentTimeMillis();
            if (res.statusCode() != 200) {
                lastError = "pending HTTP " + res.statusCode() + ": " + truncate(res.body());
                return;
            }
            JsonObject root = JsonParser.parseString(res.body()).getAsJsonObject();
            // [id, ign, kind] where kind = "give" or "refund"
            List<String[]> candidates = new ArrayList<>();
            for (JsonElement el : root.getAsJsonArray("orders")) {
                JsonObject o = el.getAsJsonObject();
                String id = o.get("id").getAsString();
                if (inFlight.contains(id)) continue;
                candidates.add(new String[]{id, o.get("ign").getAsString(), "give"});
            }
            if (root.has("refunds")) {
                for (JsonElement el : root.getAsJsonArray("refunds")) {
                    JsonObject o = el.getAsJsonObject();
                    String id = o.get("id").getAsString();
                    if (inFlight.contains("R:" + id)) continue;
                    candidates.add(new String[]{id, o.get("ign").getAsString(), "refund"});
                }
            }
            if (candidates.isEmpty()) return;
            // Player online checks must happen on the main thread.
            Bukkit.getScheduler().runTask(this, () -> {
                boolean requireOnline = getConfig().getBoolean("require-player-online", true);
                for (String[] c : candidates) {
                    if (requireOnline && Bukkit.getPlayerExact(c[1]) == null) continue;
                    boolean refund = "refund".equals(c[2]);
                    if (!inFlight.add(refund ? "R:" + c[0] : c[0])) continue;
                    if (refund) {
                        Bukkit.getScheduler().runTaskAsynchronously(this, () -> claimAndTakeBack(c[0]));
                    } else {
                        Bukkit.getScheduler().runTaskAsynchronously(this, () -> claimAndDeliver(c[0]));
                    }
                }
            });
        } catch (Exception ex) {
            lastError = ex.getClass().getSimpleName() + ": " + ex.getMessage();
            getLogger().warning("Poll failed: " + lastError);
        }
    }

    private void claimAndDeliver(String orderId) {
        try {
            HttpResponse<String> res = send("POST", "/api/fulfillment/" + orderId + "/claim", "{}");
            if (res.statusCode() == 409) { // someone else got it, or it was cancelled
                inFlight.remove(orderId);
                return;
            }
            if (res.statusCode() != 200) {
                lastError = "claim HTTP " + res.statusCode() + ": " + truncate(res.body());
                inFlight.remove(orderId);
                return;
            }
            JsonObject order = JsonParser.parseString(res.body()).getAsJsonObject().getAsJsonObject("order");
            String ign = order.get("ign").getAsString();
            String summary = order.get("summary").getAsString();
            List<String> commands = new ArrayList<>();
            for (JsonElement c : order.getAsJsonArray("commands")) commands.add(c.getAsString());

            Bukkit.getScheduler().runTask(this, () -> runCommands(orderId, ign, summary, commands));
        } catch (Exception ex) {
            // Claim may or may not have succeeded; if it did the order shows as "delivering" in /admin.
            lastError = "claim " + orderId + ": " + ex.getMessage();
            getLogger().warning(lastError);
            inFlight.remove(orderId);
        }
    }

    // ------------------------------------------------------------------ delivery (main thread)
    private void runCommands(String orderId, String ign, String summary, List<String> commands) {
        boolean allOk = true;
        for (String cmd : commands) {
            String clean = cmd.startsWith("/") ? cmd.substring(1) : cmd;
            getLogger().info("[Order " + orderId + "] /" + clean);
            try {
                if (!Bukkit.dispatchCommand(Bukkit.getConsoleSender(), clean)) allOk = false;
            } catch (Exception ex) {
                allOk = false;
                getLogger().warning("[Order " + orderId + "] command threw: " + ex.getMessage());
            }
        }

        Player player = Bukkit.getPlayerExact(ign);
        if (player != null) {
            player.sendTitle(colorize(getConfig().getString("messages.title", "&b&lBMS STORE")),
                    colorize(getConfig().getString("messages.subtitle", "").replace("{item}", summary).replace("{player}", ign)),
                    10, 70, 20);
            player.playSound(player.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 1f, 1f);
        }
        String broadcast = getConfig().getString("messages.broadcast", "");
        if (broadcast != null && !broadcast.isBlank()) {
            Bukkit.broadcastMessage(colorize(broadcast.replace("{player}", ign).replace("{item}", summary)));
        }

        final boolean ok = allOk;
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> report(orderId, ok));
    }

    private void report(String orderId, boolean ok) {
        // Commands already ran, so always close the order as delivered. If a command returned
        // false we still log it so staff can double check.
        if (!ok) getLogger().warning("[Order " + orderId + "] one or more commands reported failure — check console output.");
        for (int attempt = 1; attempt <= 5; attempt++) {
            try {
                HttpResponse<String> res = send("POST", "/api/fulfillment/" + orderId + "/delivered", "{}");
                if (res.statusCode() == 200) {
                    getLogger().info("[Order " + orderId + "] marked delivered.");
                    inFlight.remove(orderId);
                    return;
                }
                lastError = "delivered HTTP " + res.statusCode() + ": " + truncate(res.body());
                if (res.statusCode() == 409) break;
            } catch (Exception ex) {
                lastError = "delivered " + orderId + ": " + ex.getMessage();
            }
            try {
                Thread.sleep(2000L * attempt);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        // Keep it in inFlight so this server never re-runs it; the order stays "delivering" in /admin.
        getLogger().warning("[Order " + orderId + "] delivered in-game but could not confirm with the store: " + lastError);
    }

    // ------------------------------------------------------------------ refunds (take items back)
    private void claimAndTakeBack(String orderId) {
        String key = "R:" + orderId;
        try {
            HttpResponse<String> res = send("POST", "/api/fulfillment/" + orderId + "/refund-claim", "{}");
            if (res.statusCode() != 200) {
                if (res.statusCode() != 409) lastError = "refund-claim HTTP " + res.statusCode() + ": " + truncate(res.body());
                inFlight.remove(key);
                return;
            }
            JsonObject order = JsonParser.parseString(res.body()).getAsJsonObject().getAsJsonObject("order");
            String ign = order.get("ign").getAsString();
            String summary = order.get("summary").getAsString();
            List<String> commands = new ArrayList<>();
            for (JsonElement c : order.getAsJsonArray("commands")) commands.add(c.getAsString());
            Bukkit.getScheduler().runTask(this, () -> runTakeBack(orderId, ign, summary, commands));
        } catch (Exception ex) {
            lastError = "refund-claim " + orderId + ": " + ex.getMessage();
            getLogger().warning(lastError);
            inFlight.remove(key);
        }
    }

    private void runTakeBack(String orderId, String ign, String summary, List<String> commands) {
        boolean allOk = true;
        for (String cmd : commands) {
            String clean = cmd.startsWith("/") ? cmd.substring(1) : cmd;
            getLogger().info("[Refund " + orderId + "] /" + clean);
            try {
                if (!Bukkit.dispatchCommand(Bukkit.getConsoleSender(), clean)) allOk = false;
            } catch (Exception ex) {
                allOk = false;
                getLogger().warning("[Refund " + orderId + "] command threw: " + ex.getMessage());
            }
        }
        if (commands.isEmpty()) getLogger().warning("[Refund " + orderId + "] no take-back commands set for these products.");

        Player player = Bukkit.getPlayerExact(ign);
        if (player != null) {
            player.sendTitle(colorize(getConfig().getString("messages.refund-title", "&c&lREFUNDED")),
                    colorize(getConfig().getString("messages.refund-subtitle", "&f{item} &7was removed")
                            .replace("{item}", summary).replace("{player}", ign)),
                    10, 70, 20);
            String chat = getConfig().getString("messages.refund-chat",
                    "&8[&b&lBMS&8] &7Your purchase &f{item} &7was &crefunded&7 and removed from your account.");
            if (chat != null && !chat.isBlank()) player.sendMessage(colorize(chat.replace("{item}", summary).replace("{player}", ign)));
            player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 1f, 0.8f);
        }

        final boolean ok = allOk;
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> reportTakeBack(orderId, ok));
    }

    private void reportTakeBack(String orderId, boolean ok) {
        String key = "R:" + orderId;
        if (!ok) getLogger().warning("[Refund " + orderId + "] one or more commands reported failure — check console output.");
        for (int attempt = 1; attempt <= 5; attempt++) {
            try {
                HttpResponse<String> res = send("POST", "/api/fulfillment/" + orderId + "/refund-done", "{}");
                if (res.statusCode() == 200) {
                    getLogger().info("[Refund " + orderId + "] items taken back.");
                    inFlight.remove(key);
                    return;
                }
                lastError = "refund-done HTTP " + res.statusCode() + ": " + truncate(res.body());
                if (res.statusCode() == 409) break;
            } catch (Exception ex) {
                lastError = "refund-done " + orderId + ": " + ex.getMessage();
            }
            try {
                Thread.sleep(2000L * attempt);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        getLogger().warning("[Refund " + orderId + "] taken back in-game but could not confirm with the store: " + lastError);
    }

    // ------------------------------------------------------------------ helpers
    private HttpResponse<String> send(String method, String path, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(storeUrl() + path))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + getConfig().getString("plugin-secret", ""))
                .header("Content-Type", "application/json")
                .header("User-Agent", "BMSStoreDelivery/" + getDescription().getVersion());
        if ("POST".equals(method)) {
            b.POST(HttpRequest.BodyPublishers.ofString(body == null ? "{}" : body, StandardCharsets.UTF_8));
        } else {
            b.GET();
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static String truncate(String s) {
        if (s == null) return "";
        return s.length() > 200 ? s.substring(0, 200) + "..." : s;
    }

    private static String colorize(String text) {
        return ChatColor.translateAlternateColorCodes('&', text == null ? "" : text);
    }
}
