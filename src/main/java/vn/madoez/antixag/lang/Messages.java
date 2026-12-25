/*
 * AntiXag - Anti X-Ray protection for Paper/Spigot servers.
 * Copyright (C) 2026 Madoez Vn, BakiCode, Alexander Vn
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package vn.madoez.antixag.lang;

import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Loads and serves localized {@code en}/{@code vi} messages with native
 * {@code &#RRGGBB} hex color support and zero emojis.
 */
@SuppressWarnings("deprecation")
public final class Messages {

    private static final String PREFIX = "&#64748B[&#EF4444AntiXag&#64748B] &r";
    private static final Pattern HEX_PATTERN = Pattern.compile("&#([A-Fa-f0-9]{6})");

    private final Plugin plugin;
    private final Map<String, String> messages = new HashMap<>();
    private String language = "en";

    public Messages(Plugin plugin) {
        this.plugin = plugin;
    }

    /**
     * Reloads the messages of the given language.
     */
    public void load(String language) {
        this.language = language == null || language.isBlank()
                ? "en"
                : language.trim().toLowerCase(Locale.ROOT);
        messages.clear();
        installDefaults();

        mergeConfiguration(loadResource("messages/en.yml"));
        if (!"en".equals(this.language)) {
            mergeConfiguration(loadResource("messages/" + this.language + ".yml"));
        }
        mergeConfiguration(loadDiskFile("messages/" + this.language + ".yml"));
    }

    private void mergeConfiguration(FileConfiguration configuration) {
        if (configuration == null) {
            return;
        }
        for (String key : configuration.getKeys(true)) {
            if (configuration.isString(key)) {
                messages.put(key, configuration.getString(key));
            }
        }
    }

    private FileConfiguration loadDiskFile(String path) {
        if (plugin == null) {
            return null;
        }
        File file = new File(plugin.getDataFolder(), path);
        if (!file.exists()) {
            return null;
        }
        try {
            return YamlConfiguration.loadConfiguration(file);
        } catch (RuntimeException exception) {
            plugin.getLogger().warning("Failed to read " + path + ": " + exception.getMessage());
            return null;
        }
    }

    private FileConfiguration loadResource(String path) {
        if (plugin == null) {
            return null;
        }
        try (InputStream stream = plugin.getResource(path)) {
            if (stream == null) {
                return null;
            }
            YamlConfiguration configuration = new YamlConfiguration();
            configuration.load(new InputStreamReader(stream, StandardCharsets.UTF_8));
            return configuration;
        } catch (IOException | org.bukkit.configuration.InvalidConfigurationException
                | RuntimeException exception) {
            plugin.getLogger().warning("Failed to read bundled " + path + ": " + exception.getMessage());
            return null;
        }
    }

    private void installDefaults() {
        messages.put("prefix", PREFIX);
        messages.put("no-permission", "&#F87171You do not have permission to use this command.");
        messages.put("player-only", "&#F87171This command can only be used by a player.");
        messages.put("unknown-command", "&#F87171Unknown subcommand. Use &#E2E8F0/antixag help&#F87171.");
        messages.put("reloaded", "&#4ADE80Configuration reloaded in &#F8FAFC{0}ms&#4ADE80.");

        messages.put("status-header", "&#64748B---------------- &#EF4444AntiXag Status &#64748B----------------");
        messages.put("status-version", "&#CBD5E1Version: &#4ADE80{0}");
        messages.put("status-server", "&#CBD5E1Runtime: &#38BDF8{0}");
        messages.put("status-packetevents", "&#CBD5E1PacketEvents: &#4ADE80{0}");
        messages.put("status-mode", "&#CBD5E1Default mode: &#38BDF8{0}");
        messages.put("status-mspt", "&#CBD5E1MSPT throttle: &#FACC15{0}ms &#64748B/ {1}ms [&#38BDF8{2}&#64748B]");
        messages.put("status-throughput", "&#CBD5E1Throughput: &#4ADE80{0} chunks/s &#64748B| &#CBD5E1Avg: &#4ADE80{1}us");
        messages.put("status-worlds", "&#CBD5E1Active worlds: &#4ADE80{0}");
        messages.put("status-totals", "&#CBD5E1Totals: &#4ADE80{0} chunks &#64748B| &#4ADE80{1} hidden &#64748B| &#4ADE80{2} decoys");
        messages.put("status-warnings", "&#FACC15Config warnings: &#F8FAFC{0}");

        messages.put("doctor-header", "&#64748B---------------- &#EF4444AntiXag Doctor &#64748B----------------");
        messages.put("doctor-check", "&#64748B[&#38BDF8{0}&#64748B] &#F8FAFC{1}: &#CBD5E1{2}");
        messages.put("doctor-world", "&#64748B  - &#F8FAFC{0}: &#4ADE80mode={1} &#64748B| &#CBD5E1y={2} &#64748B| &#CBD5E1storage={3}");

        messages.put("stats-header", "&#64748B---------------- &#EF4444AntiXag Stats &#64748B----------------");
        messages.put("stats-rate", "&#CBD5E1Rate: &#4ADE80{0} chunks/s &#64748B| &#CBD5E1Avg obfuscation: &#4ADE80{1}us");
        messages.put("stats-chunks", "&#CBD5E1Chunks processed: &#4ADE80{0} &#64748B(fast-skipped: {1})");
        messages.put("stats-blocks", "&#CBD5E1Ores hidden: &#4ADE80{0} &#64748B| &#CBD5E1Decoys: &#4ADE80{1} &#64748B| &#CBD5E1Tracked storage: &#38BDF8{2}");
        messages.put("stats-mspt", "&#CBD5E1MSPT: &#FACC15{0}ms &#64748B| &#CBD5E1Throttle: &#38BDF8{1} &#64748B(transitions: {2})");
        messages.put("stats-packetevents", "&#CBD5E1PacketEvents: &#4ADE80{0} &#64748B| &#CBD5E1Cached players: &#38BDF8{1}");

        messages.put("debug-enabled", "&#4ADE80Debug logging enabled.");
        messages.put("debug-disabled", "&#FACC15Debug logging disabled.");

        messages.put("world-list-header", "&#64748B---------------- &#EF4444AntiXag Worlds &#64748B----------------");
        messages.put("world-list-entry-full", "&#F8FAFC{0} &#64748B- &#4ADE80ACTIVE &#64748B(mode={1}, y={2}, storage={3})");
        messages.put("world-list-entry-disabled-full", "&#F8FAFC{0} &#64748B- &#F87171OFF &#64748B(mode={1}, y={2}, storage={3})");
        messages.put("world-not-found", "&#F87171World &#F8FAFC{0} &#F87171was not found.");
        messages.put("world-excluded", "&#FACC15World &#F8FAFC{0} &#FACC15is listed under excluded-worlds.");
        messages.put("world-toggled-on", "&#4ADE80Enabled AntiXag protection for &#F8FAFC{0}&#4ADE80.");
        messages.put("world-toggled-off", "&#FACC15Disabled AntiXag protection for &#F8FAFC{0}&#FACC15.");

        messages.put("mode-usage", "&#FACC15Usage: &#F8FAFC/antixag mode <world|defaults> <hide|decoy|off>");
        messages.put("mode-updated", "&#4ADE80Set engine mode to &#F8FAFC{0} &#4ADE80for &#F8FAFC{1}&#4ADE80.");
        messages.put("mode-invalid", "&#F87171Invalid mode. Use: &#F8FAFChide, decoy, off&#F87171.");

        messages.put("language-updated", "&#4ADE80Switched language to &#F8FAFC{0}&#4ADE80.");
        messages.put("language-invalid", "&#F87171Unsupported language. Available: &#F8FAFCen, vi&#F87171.");

        messages.put("ores-list", "&#CBD5E1Hidden blocks ({0}): &#4ADE80{1}");
        messages.put("ores-added", "&#4ADE80Added &#F8FAFC{0} &#4ADE80to hidden-blocks ({1}).");
        messages.put("ores-already-present", "&#FACC15{0} is already in hidden-blocks ({1}).");
        messages.put("ores-removed", "&#4ADE80Removed &#F8FAFC{0} &#4ADE80from hidden-blocks ({1}).");
        messages.put("ores-not-present", "&#FACC15{0} is not in hidden-blocks ({1}).");
        messages.put("ores-invalid", "&#F87171Unknown or non-block material: &#F8FAFC{0}&#F87171.");

        messages.put("refresh-done", "&#4ADE80Refreshed &#F8FAFC{0} &#4ADE80chunk(s) in &#F8FAFC{1}&#4ADE80.");
        messages.put("gui-opened", "&#4ADE80Opened AntiXag management GUI.");

        messages.put("help-header", "&#64748B---------------- &#EF4444AntiXag Help &#64748B----------------");
        messages.put("help-status", "&#F8FAFC/antixag status &#64748B- shows runtime, PacketEvents, and MSPT status");
        messages.put("help-doctor", "&#F8FAFC/antixag doctor &#64748B- runs diagnostics and per-world health checks");
        messages.put("help-stats", "&#F8FAFC/antixag stats &#64748B- shows chunks/sec, avg microseconds, and counters");
        messages.put("help-mode", "&#F8FAFC/antixag mode <world> <hide|decoy|off> &#64748B- sets world engine mode");
        messages.put("help-reload", "&#F8FAFC/antixag reload &#64748B- reloads config, lookup tables, and messages");
        messages.put("help-worlds", "&#F8FAFC/antixag worlds &#64748B- lists worlds and active modes");
        messages.put("help-ores", "&#F8FAFC/antixag ores <list|add|remove> [block] [world] &#64748B- edits hidden blocks");
        messages.put("help-gui", "&#F8FAFC/antixag gui &#64748B- opens the in-game management GUI");
        messages.put("help-lang", "&#F8FAFC/antixag lang <en|vi> &#64748B- switches language");
        messages.put("help-refresh", "&#F8FAFC/antixag refresh [radius|world] &#64748B- refreshes loaded chunks");
        messages.put("help-debug", "&#F8FAFC/antixag debug &#64748B- toggles debug logging");
    }

    public String raw(String key) {
        return messages.get(key);
    }

    public String get(String key, Object... values) {
        String message = messages.get(key);
        if (message == null) {
            return ChatColor.RED + "Missing message: " + key;
        }
        for (int i = 0; i < values.length; i++) {
            message = message.replace("{" + i + "}", String.valueOf(values[i]));
        }
        return colorize(message);
    }

    public void send(CommandSender sender, String key, Object... values) {
        sender.sendMessage(prefix() + get(key, values));
    }

    /**
     * Translates {@code &#RRGGBB} hex codes and legacy {@code &} color codes
     * using standard section-sign hex format ({@code §x§R§R§G§G§B§B}) so it
     * works seamlessly on Paper 1.21.x without Bungee reflection.
     */
    public static String colorize(String message) {
        if (message == null) {
            return "";
        }
        String translated = message;
        if (message.contains("&#")) {
            Matcher matcher = HEX_PATTERN.matcher(message);
            StringBuilder out = new StringBuilder(message.length() + 16);
            while (matcher.find()) {
                String hex = matcher.group(1);
                StringBuilder replacement = new StringBuilder(14);
                replacement.append(ChatColor.COLOR_CHAR).append('x');
                for (int i = 0; i < 6; i++) {
                    replacement.append(ChatColor.COLOR_CHAR).append(hex.charAt(i));
                }
                matcher.appendReplacement(out, Matcher.quoteReplacement(replacement.toString()));
            }
            matcher.appendTail(out);
            translated = out.toString();
        }
        return ChatColor.translateAlternateColorCodes('&', translated);
    }

    public String prefix() {
        String prefix = messages.get("prefix");
        if (prefix == null || prefix.isEmpty()) {
            prefix = PREFIX;
        }
        return colorize(prefix);
    }

    public String language() {
        return language;
    }

    public List<String> keys() {
        return List.copyOf(messages.keySet());
    }
}
