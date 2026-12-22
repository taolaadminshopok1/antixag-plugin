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
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Loads and serves localized messages of the plugin.
 *
 * <p>Always merges built-in JAR defaults under disk files so upgrading the
 * plugin never exposes missing message keys.</p>
 */
public final class Messages {

    private static final String PREFIX = "&8[&cAntiXag&8] &r";
    private static final Pattern HEX_PATTERN = Pattern.compile("&#([A-Fa-f0-9]{6})");
    private static final Method BUNGEE_HEX_METHOD = resolveBungeeHexMethod();

    private final Plugin plugin;
    private final Map<String, String> messages = new HashMap<>();
    private String language = "en";

    public Messages(Plugin plugin) {
        this.plugin = plugin;
    }

    private static Method resolveBungeeHexMethod() {
        try {
            Class<?> clazz = Class.forName("net.md_5.bungee.api.ChatColor");
            return clazz.getMethod("of", String.class);
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    /**
     * Reloads the messages of the given language.
     *
     * @param language the language code, for example {@code en} or {@code vi}
     */
    public void load(String language) {
        this.language = language == null || language.isBlank()
                ? "en"
                : language.trim().toLowerCase(Locale.ROOT);
        messages.clear();
        installDefaults();

        // Layer bundled English -> bundled target language -> user disk target language.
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
        messages.put("no-permission", "&cYou do not have permission to use this command.");
        messages.put("player-only", "&cThis command can only be used by a player.");
        messages.put("unknown-command", "&cUnknown subcommand. Use &f/antixag help&c.");
        messages.put("reloaded", "&aConfiguration reloaded in &f{0}ms&a.");
        messages.put("status-header", "&8&m---------------------&r &cAntiXag &8&m-----------------");
        messages.put("status-version", "&fVersion: &a{0}");
        messages.put("status-server", "&fServer: &a{0}");
        messages.put("status-protocol", "&fProtocolLib: &a{0}");
        messages.put("status-wire", "&fWire format: &a{0}");
        messages.put("status-language", "&fLanguage: &a{0}");
        messages.put("status-worlds", "&fProtected worlds: &a{0}");
        messages.put("status-hidden", "&fHidden blocks: &a{0}");
        messages.put("status-chunks", "&fChunks processed: &a{0}");
        messages.put("status-ores", "&fOres hidden: &a{0}");
        messages.put("status-enabled", "&fDebug mode: &a{0}");
        messages.put("status-mode", "&fHide mode: &a{0}");
        messages.put("status-reveal", "&fReveal mode: &a{0}");
        messages.put("status-fakeores", "&fFake ores (Mode 2): &a{0}");
        messages.put("status-perf", "&fAvg chunk time: &a{0}ms &7(fast-skipped: {1}, decoys: {2})");
        messages.put("status-warnings", "&eConfig warnings: &f{0}");
        messages.put("debug-enabled", "&aDebug mode has been enabled.");
        messages.put("debug-disabled", "&eDebug mode has been disabled.");
        messages.put("world-list-header", "&8&m---------------------&r &cAntiXag worlds &8&m-----------------");
        messages.put("world-list-entry", "&f{0} &7- &aenabled &7({1})");
        messages.put("world-list-entry-disabled", "&f{0} &7- &cdisabled &7({1})");
        messages.put("world-list-entry-full", "&f{0} &7- &aenabled &7(hide={1}, reveal={2}, fake={3})");
        messages.put("world-list-entry-disabled-full", "&f{0} &7- &cdisabled &7(hide={1}, reveal={2}, fake={3})");
        messages.put("world-not-found", "&cWorld &f{0} &cwas not found.");
        messages.put("world-excluded", "&eWorld &f{0} &eis listed under excluded-worlds.");
        messages.put("world-toggled-on", "&aEnabled AntiXag protection for &f{0}&a.");
        messages.put("world-toggled-off", "&eDisabled AntiXag protection for &f{0}&e.");
        messages.put("mode-updated", "&aSet hide-mode to &f{0} &afor &f{1}&a.");
        messages.put("mode-invalid", "&cInvalid hide-mode. Use: &fGRADUALLY, FULL_VEIN, ALL&c.");
        messages.put("reveal-updated", "&aSet reveal-mode to &f{0} &afor &f{1}&a.");
        messages.put("reveal-invalid", "&cInvalid reveal-mode. Use: &fSINGLE, VEIN&c.");
        messages.put("fakeores-updated", "&aFake ores (Mode 2) &f{0} &afor &f{1}&a.");
        messages.put("language-updated", "&aSwitched plugin language to &f{0}&a.");
        messages.put("language-invalid", "&cUnsupported language. Available: &fen, vi&c.");
        messages.put("ores-list", "&fHidden blocks ({0}): &a{1}");
        messages.put("ores-added", "&aAdded &f{0} &ato hidden-blocks ({1}).");
        messages.put("ores-already-present", "&e{0} &eis already in hidden-blocks ({1}).");
        messages.put("ores-removed", "&aRemoved &f{0} &afrom hidden-blocks ({1}).");
        messages.put("ores-not-present", "&e{0} &eis not in hidden-blocks ({1}).");
        messages.put("ores-invalid", "&cUnknown or non-block material: &f{0}&c.");
        messages.put("refresh-done", "&aRefreshed &f{0} &achunk(s) in &f{1}&a.");
        messages.put("gui-opened", "&aOpened AntiXag management GUI.");
        messages.put("gui-open-hint", "&7Tip: Use &f/antixag gui &7to open the visual settings menu.");
        messages.put("gui-click-button", "&a&l[Open AntiXag Menu]");
        messages.put("help-header", "&8&m---------------------&r &cAntiXag help &8&m-----------------");
        messages.put("help-gui", "&f/antixag gui &7- opens the visual settings menu");
        messages.put("help-status", "&f/antixag status &7- shows plugin status & diagnostics");
        messages.put("help-mode", "&f/antixag mode <mode> [world] &7- sets hide mode");
        messages.put("help-reveal", "&f/antixag reveal <mode> [world] &7- sets reveal mode");
        messages.put("help-fakeores", "&f/antixag fakeores <on|off> [world] &7- toggles fake ores");
        messages.put("help-ores", "&f/antixag ores <list|add|remove> [block] [world] &7- edits hidden blocks");
        messages.put("help-toggle", "&f/antixag toggle [world] &7- enables/disables a world");
        messages.put("help-lang", "&f/antixag lang <en|vi> &7- switches language");
        messages.put("help-refresh", "&f/antixag refresh [radius|world] &7- refreshes nearby chunks");
        messages.put("help-debug", "&f/antixag debug &7- toggles debug logging");
        messages.put("help-worlds", "&f/antixag worlds &7- lists worlds & their modes");
        messages.put("help-reload", "&f/antixag reload &7- reloads config and messages");
        messages.put("help-help", "&f/antixag help &7- shows this help");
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
     * Translates legacy {@code &} color codes and {@code &#RRGGBB} hex codes.
     */
    public static String colorize(String message) {
        if (message == null) {
            return "";
        }
        String translated = message;
        if (BUNGEE_HEX_METHOD != null && message.contains("&#")) {
            Matcher matcher = HEX_PATTERN.matcher(message);
            StringBuilder out = new StringBuilder();
            while (matcher.find()) {
                String replacement = matcher.group(0);
                try {
                    Object color = BUNGEE_HEX_METHOD.invoke(null, "#" + matcher.group(1));
                    replacement = color.toString();
                } catch (ReflectiveOperationException | RuntimeException ignored) {
                    // keep literal fallback
                }
                matcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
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
