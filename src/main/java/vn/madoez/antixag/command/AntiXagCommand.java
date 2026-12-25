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
package vn.madoez.antixag.command;

import vn.madoez.antixag.AntiXagPlugin;
import vn.madoez.antixag.config.WorldSettings;
import vn.madoez.antixag.engine.MsptThrottle;
import vn.madoez.antixag.lang.Messages;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Handles {@code /antixag} staff commands and tab completion:
 * {@code status | doctor | stats | reload | mode <world> <hide|decoy|off>}
 * plus {@code gui | worlds | ores | lang | refresh | debug | help}.
 */
public final class AntiXagCommand implements CommandExecutor, TabCompleter {

    private static final List<String> SUBCOMMANDS = List.of(
            "status", "doctor", "stats", "reload", "mode",
            "gui", "worlds", "ores", "lang", "refresh", "debug", "help"
    );

    private static final List<String> ENGINE_MODES = List.of("hide", "decoy", "off");

    private final AntiXagPlugin plugin;
    private final Messages messages;

    public AntiXagCommand(AntiXagPlugin plugin, Messages messages) {
        this.plugin = plugin;
        this.messages = messages;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("antixag.admin")) {
            messages.send(sender, "no-permission");
            return true;
        }

        if (args.length == 0) {
            help(sender);
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "status" -> status(sender);
            case "doctor" -> doctor(sender);
            case "stats" -> stats(sender);
            case "reload" -> reload(sender);
            case "mode" -> mode(sender, args);
            case "gui", "menu" -> gui(sender);
            case "worlds" -> worlds(sender);
            case "ores" -> ores(sender, args);
            case "lang", "language" -> lang(sender, args);
            case "refresh" -> refresh(sender, args);
            case "debug" -> debug(sender);
            case "help" -> help(sender);
            default -> messages.send(sender, "unknown-command");
        }
        return true;
    }

    private void status(CommandSender sender) {
        MsptThrottle throttle = plugin.msptThrottle();
        WorldSettings defaults = plugin.config().defaults();
        messages.send(sender, "status-header");
        messages.send(sender, "status-version", plugin.getPluginMeta().getVersion());
        messages.send(sender, "status-server",
                Bukkit.getMinecraftVersion() + " / Java " + System.getProperty("java.version"));
        messages.send(sender, "status-packetevents", plugin.packetEvents().statusSummary());
        messages.send(sender, "status-mode",
                throttle.effectiveMode(defaults.engineMode()).name()
                        + " (config=" + defaults.engineMode().name() + ")");
        messages.send(sender, "status-mspt",
                String.format(Locale.ROOT, "%.2f", throttle.lastMspt()),
                String.format(Locale.ROOT, "%.1f", throttle.thresholdMs()),
                throttle.statusLabel());
        messages.send(sender, "status-throughput",
                String.format(Locale.ROOT, "%.1f", plugin.chunksPerSecond()),
                String.format(Locale.ROOT, "%.1f", plugin.averageChunkMicros()));
        messages.send(sender, "status-worlds",
                plugin.protectedWorlds().size() + "/" + Bukkit.getWorlds().size());
        messages.send(sender, "status-totals",
                plugin.chunksProcessed(), plugin.oresHidden(), plugin.fakeOresPlaced());

        List<String> warnings = plugin.config().validationWarnings();
        if (!warnings.isEmpty()) {
            messages.send(sender, "status-warnings", warnings.size());
        }
    }

    private void doctor(CommandSender sender) {
        MsptThrottle throttle = plugin.msptThrottle();
        boolean peReady = plugin.packetEvents().isReady();
        int states = plugin.registry() == null ? 0 : plugin.registry().registrySize();
        List<String> warnings = plugin.config().validationWarnings();

        messages.send(sender, "doctor-header");
        messages.send(sender, "doctor-check",
                peReady ? "PASS" : "FAIL",
                "PacketEvents",
                plugin.packetEvents().statusSummary()
                        + ", listeners=" + plugin.packetEvents().registeredCount());
        messages.send(sender, "doctor-check",
                states > 0 ? "PASS" : "FAIL",
                "StateLookupTables",
                states + " global states precomputed (Zero-GC, Netty-safe)");
        messages.send(sender, "doctor-check",
                "PASS",
                "ServerRuntime",
                "Paper " + Bukkit.getMinecraftVersion()
                        + ", Java " + System.getProperty("java.version")
                        + ", update-radius=" + plugin.config().updateRadius());
        messages.send(sender, "doctor-check",
                throttle.isThrottled() ? "WARN" : "PASS",
                "MsptThrottle",
                String.format(Locale.ROOT, "%s (last=%.2fms, threshold=%.1fms, recover=%.1fms)",
                        throttle.statusLabel(), throttle.lastMspt(),
                        throttle.thresholdMs(), throttle.recoverMs()));
        messages.send(sender, "doctor-check",
                "PASS",
                "Coexistence",
                "ProtocolLib=removed, VNIAC=" + (plugin.isVniacPresent() ? "detected" : "absent"));
        messages.send(sender, "doctor-check",
                warnings.isEmpty() ? "PASS" : "WARN",
                "Configuration",
                warnings.isEmpty()
                        ? "0 warnings, " + plugin.protectedWorlds().size() + " active worlds"
                        : warnings.size() + " warning(s) - inspect console log");

        for (World world : Bukkit.getWorlds()) {
            WorldSettings ws = plugin.config().settingsFor(world);
            if (ws == null) {
                messages.send(sender, "doctor-world", world.getName(), "EXCLUDED", "-", "-");
            } else {
                WorldSettings.EngineMode active = throttle.effectiveMode(ws.engineMode());
                String ySpan = ws.minY() + ".." + ws.maxY();
                String storage = ws.storageHidingEnabled()
                        ? "ON (r=" + ws.storageRevealRadius() + ")"
                        : "OFF";
                messages.send(sender, "doctor-world", world.getName(), active.name(), ySpan, storage);
            }
        }
    }

    private void stats(CommandSender sender) {
        MsptThrottle throttle = plugin.msptThrottle();
        messages.send(sender, "stats-header");
        messages.send(sender, "stats-rate",
                String.format(Locale.ROOT, "%.2f", plugin.chunksPerSecond()),
                String.format(Locale.ROOT, "%.1f", plugin.averageChunkMicros()));
        messages.send(sender, "stats-chunks",
                plugin.chunksProcessed(), plugin.chunksSkipped());
        messages.send(sender, "stats-blocks",
                plugin.oresHidden(), plugin.fakeOresPlaced(), plugin.storageTracker().totalTracked());
        messages.send(sender, "stats-mspt",
                String.format(Locale.ROOT, "%.2f", throttle.lastMspt()),
                throttle.statusLabel(),
                throttle.throttleTransitions());
        messages.send(sender, "stats-packetevents",
                plugin.packetEvents().statusSummary(),
                plugin.playerContexts().size());
    }

    private void reload(CommandSender sender) {
        long start = System.currentTimeMillis();
        plugin.reloadEverything();
        long elapsed = System.currentTimeMillis() - start;
        messages.send(sender, "reloaded", elapsed);
    }

    /**
     * Handles {@code /antixag mode <world|defaults> <hide|decoy|off>}.
     */
    private void mode(CommandSender sender, String[] args) {
        if (args.length < 3) {
            messages.send(sender, "mode-usage");
            return;
        }
        String target = resolveTargetScope(args[1]);
        if (target == null) {
            messages.send(sender, "world-not-found", args[1]);
            return;
        }
        WorldSettings.EngineMode parsed;
        try {
            parsed = WorldSettings.EngineMode.valueOf(args[2].trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            messages.send(sender, "mode-invalid");
            return;
        }
        plugin.setEngineMode(target, parsed);
        messages.send(sender, "mode-updated", parsed.name(), target);
    }

    private void gui(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "player-only");
            return;
        }
        plugin.gui().openMain(player);
        messages.send(sender, "gui-opened");
    }

    private void worlds(CommandSender sender) {
        MsptThrottle throttle = plugin.msptThrottle();
        messages.send(sender, "world-list-header");
        for (World world : Bukkit.getWorlds()) {
            WorldSettings settings = plugin.config().settingsFor(world);
            if (settings == null) {
                messages.send(sender, "world-list-entry-disabled-full",
                        world.getName(), "EXCLUDED", "-", "OFF");
                continue;
            }
            String mode = throttle.effectiveMode(settings.engineMode()).name();
            String yRange = settings.minY() + ".." + settings.maxY();
            String storage = settings.storageHidingEnabled() ? "ON" : "OFF";
            messages.send(sender,
                    settings.enabled() ? "world-list-entry-full" : "world-list-entry-disabled-full",
                    world.getName(), mode, yRange, storage);
        }
    }

    private void ores(CommandSender sender, String[] args) {
        String action = args.length >= 2 ? args[1].toLowerCase(Locale.ROOT) : "list";
        switch (action) {
            case "list" -> {
                String scope = resolveTargetScope(args.length >= 3 ? args[2] : "defaults");
                if (scope == null) {
                    messages.send(sender, "world-not-found", args[2]);
                    return;
                }
                WorldSettings settings = "defaults".equals(scope)
                        ? plugin.config().defaults()
                        : plugin.settingsForWorld(scope);
                List<String> names = new ArrayList<>();
                if (settings != null) {
                    for (Material mat : settings.hiddenBlocks()) {
                        names.add(mat.name());
                    }
                }
                messages.send(sender, "ores-list", names.size(),
                        names.isEmpty() ? "-" : String.join(", ", names));
            }
            case "add", "remove" -> {
                if (args.length < 3) {
                    messages.send(sender, "help-ores");
                    return;
                }
                Material material = Material.matchMaterial(args[2].trim().toUpperCase(Locale.ROOT));
                if (material == null || !material.isBlock() || material.isAir()) {
                    messages.send(sender, "ores-invalid", args[2]);
                    return;
                }
                String scope = resolveTargetScope(args.length >= 4 ? args[3] : "defaults");
                if (scope == null) {
                    messages.send(sender, "world-not-found", args[3]);
                    return;
                }
                if ("add".equals(action)) {
                    boolean added = plugin.addHiddenBlock(scope, material);
                    messages.send(sender, added ? "ores-added" : "ores-already-present",
                            material.name(), scope);
                } else {
                    boolean removed = plugin.removeHiddenBlock(scope, material);
                    messages.send(sender, removed ? "ores-removed" : "ores-not-present",
                            material.name(), scope);
                }
            }
            default -> messages.send(sender, "help-ores");
        }
    }

    private void lang(CommandSender sender, String[] args) {
        if (args.length < 2) {
            messages.send(sender, "language-invalid");
            return;
        }
        String code = args[1].trim().toLowerCase(Locale.ROOT);
        if (!"en".equals(code) && !"vi".equals(code)) {
            messages.send(sender, "language-invalid");
            return;
        }
        plugin.setLanguage(code);
        messages.send(sender, "language-updated", code);
    }

    private void refresh(CommandSender sender, String[] args) {
        if (args.length >= 2) {
            World world = Bukkit.getWorld(args[1]);
            if (world != null) {
                int count = plugin.refreshWorld(world);
                messages.send(sender, "refresh-done", count, world.getName());
                return;
            }
        }
        if (!(sender instanceof Player player)) {
            messages.send(sender, "player-only");
            return;
        }
        int radius = 4;
        if (args.length >= 2) {
            try {
                radius = Integer.parseInt(args[1]);
            } catch (NumberFormatException ignored) {
                messages.send(sender, "world-not-found", args[1]);
                return;
            }
        }
        int count = plugin.refreshChunksAround(player, radius);
        messages.send(sender, "refresh-done", count, player.getWorld().getName());
    }

    private void debug(CommandSender sender) {
        boolean enabled = !plugin.config().debug();
        plugin.setDebug(enabled);
        messages.send(sender, enabled ? "debug-enabled" : "debug-disabled");
    }

    private void help(CommandSender sender) {
        messages.send(sender, "help-header");
        messages.send(sender, "help-status");
        messages.send(sender, "help-doctor");
        messages.send(sender, "help-stats");
        messages.send(sender, "help-mode");
        messages.send(sender, "help-reload");
        messages.send(sender, "help-worlds");
        messages.send(sender, "help-ores");
        messages.send(sender, "help-gui");
        messages.send(sender, "help-lang");
        messages.send(sender, "help-refresh");
        messages.send(sender, "help-debug");
    }

    private String resolveTargetScope(String raw) {
        if (raw == null || raw.isBlank() || "defaults".equalsIgnoreCase(raw)) {
            return "defaults";
        }
        for (World world : Bukkit.getWorlds()) {
            if (world.getName().equalsIgnoreCase(raw)) {
                return world.getName();
            }
        }
        return null;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!sender.hasPermission("antixag.admin")) {
            return List.of();
        }
        if (args.length == 1) {
            return filterPrefix(SUBCOMMANDS, args[0]);
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        if (args.length == 2) {
            return switch (sub) {
                case "mode" -> filterPrefix(worldScopes(), args[1]);
                case "ores" -> filterPrefix(List.of("list", "add", "remove"), args[1]);
                case "lang", "language" -> filterPrefix(List.of("en", "vi"), args[1]);
                case "refresh" -> {
                    List<String> opts = new ArrayList<>(List.of("2", "4", "6", "8"));
                    opts.addAll(plugin.allKnownWorlds());
                    yield filterPrefix(opts, args[1]);
                }
                default -> List.of();
            };
        }

        if (args.length == 3) {
            if ("mode".equals(sub)) {
                return filterPrefix(ENGINE_MODES, args[2]);
            }
            if ("ores".equals(sub)) {
                String action = args[1].toLowerCase(Locale.ROOT);
                if ("list".equals(action)) {
                    return filterPrefix(worldScopes(), args[2]);
                }
                if ("remove".equals(action)) {
                    List<String> active = new ArrayList<>();
                    for (Material mat : plugin.config().defaults().hiddenBlocks()) {
                        active.add(mat.name());
                    }
                    return filterPrefix(active, args[2]);
                }
                if ("add".equals(action)) {
                    String prefix = args[2].toUpperCase(Locale.ROOT);
                    List<String> matches = new ArrayList<>();
                    for (Material mat : Material.values()) {
                        if (mat.isBlock() && !mat.isAir() && mat.name().startsWith(prefix)) {
                            matches.add(mat.name());
                            if (matches.size() >= 40) {
                                break;
                            }
                        }
                    }
                    return matches;
                }
            }
        }

        if (args.length == 4 && "ores".equals(sub)
                && ("add".equalsIgnoreCase(args[1]) || "remove".equalsIgnoreCase(args[1]))) {
            return filterPrefix(worldScopes(), args[3]);
        }

        return List.of();
    }

    private List<String> worldScopes() {
        List<String> scopes = new ArrayList<>();
        scopes.addAll(plugin.allKnownWorlds());
        scopes.add("defaults");
        return scopes;
    }

    private static List<String> filterPrefix(List<String> candidates, String input) {
        String lower = input.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String c : candidates) {
            if (c.toLowerCase(Locale.ROOT).startsWith(lower)) {
                out.add(c);
            }
        }
        return out;
    }

    public static void registerPermissions(Plugin plugin) {
        register(plugin, "antixag.admin", "Allows managing the AntiXag plugin", PermissionDefault.OP);
        register(plugin, "antixag.bypass", "Allows bypassing AntiXag obfuscation", PermissionDefault.FALSE);
    }

    private static void register(Plugin plugin, String name, String description, PermissionDefault def) {
        if (plugin.getServer().getPluginManager().getPermission(name) != null) {
            return;
        }
        plugin.getServer().getPluginManager().addPermission(new Permission(name, description, def));
    }
}
