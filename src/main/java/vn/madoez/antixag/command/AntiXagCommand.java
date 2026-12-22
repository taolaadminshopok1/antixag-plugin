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
import vn.madoez.antixag.lang.Messages;

import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.ComponentBuilder;
import net.md_5.bungee.api.chat.HoverEvent;
import net.md_5.bungee.api.chat.TextComponent;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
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
 * Handles the {@code /antixag} command and tab completion.
 */
public final class AntiXagCommand implements CommandExecutor, TabCompleter {

    private static final List<String> SUBCOMMANDS = List.of(
            "gui", "status", "mode", "reveal", "fakeores", "ores",
            "toggle", "lang", "refresh", "debug", "worlds", "reload", "help"
    );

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
            case "gui", "menu" -> gui(sender);
            case "reload" -> reload(sender);
            case "status" -> status(sender);
            case "debug" -> debug(sender);
            case "worlds" -> worlds(sender);
            case "mode" -> mode(sender, args);
            case "reveal" -> reveal(sender, args);
            case "fakeores" -> fakeOres(sender, args);
            case "ores" -> ores(sender, args);
            case "toggle" -> toggle(sender, args);
            case "lang", "language" -> lang(sender, args);
            case "refresh" -> refresh(sender, args);
            case "help" -> help(sender);
            default -> messages.send(sender, "unknown-command");
        }
        return true;
    }

    private void gui(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "player-only");
            return;
        }
        plugin.gui().openMain(player);
        messages.send(sender, "gui-opened");
    }

    private void reload(CommandSender sender) {
        long start = System.currentTimeMillis();
        plugin.reloadEverything();
        long elapsed = System.currentTimeMillis() - start;
        messages.send(sender, "reloaded", elapsed);
    }

    private void status(CommandSender sender) {
        WorldSettings defaults = plugin.config().defaults();
        messages.send(sender, "status-header");
        messages.send(sender, "status-version", plugin.getDescription().getVersion());
        messages.send(sender, "status-server", Bukkit.getVersion());
        messages.send(sender, "status-protocol", plugin.protocolLibVersion());
        String pipeline = plugin.isAsyncActive()
                ? "async/" + plugin.config().asyncChunkThreads() + "t"
                : "inline";
        messages.send(sender, "status-wire", plugin.wireFormat().describe() + " [" + pipeline + "]");
        messages.send(sender, "status-language", messages.language());
        messages.send(sender, "status-enabled", plugin.config().debug() ? "debug" : "normal");
        messages.send(sender, "status-mode", defaults.hideMode().name());
        messages.send(sender, "status-reveal", defaults.revealMode().name());
        messages.send(sender, "status-fakeores", defaults.fakeOresEnabled() ? "ON" : "OFF");
        messages.send(sender, "status-chunks", plugin.chunksProcessed());
        messages.send(sender, "status-ores", plugin.oresHidden());
        messages.send(sender, "status-perf",
                String.format(Locale.ROOT, "%.3f", plugin.averageChunkMillis()),
                plugin.chunksSkipped(),
                plugin.fakeOresPlaced());
        messages.send(sender, "status-worlds", plugin.protectedWorlds().size());
        messages.send(sender, "status-hidden", defaults.hiddenBlocks().size());

        List<String> warnings = plugin.config().validationWarnings();
        if (!warnings.isEmpty()) {
            messages.send(sender, "status-warnings", warnings.size());
        }
    }

    private void debug(CommandSender sender) {
        boolean enabled = !plugin.config().debug();
        plugin.setDebug(enabled);
        messages.send(sender, enabled ? "debug-enabled" : "debug-disabled");
    }

    private void worlds(CommandSender sender) {
        messages.send(sender, "world-list-header");
        for (World world : Bukkit.getWorlds()) {
            WorldSettings settings = plugin.config().settingsFor(world);
            if (settings == null) {
                messages.send(sender, "world-list-entry-disabled-full",
                        world.getName(), "excluded", "-", "-");
                continue;
            }
            String mode = settings.hideMode().name();
            String reveal = settings.revealMode().name();
            String fake = settings.fakeOresEnabled() ? "ON" : "OFF";
            messages.send(sender,
                    settings.enabled() ? "world-list-entry-full" : "world-list-entry-disabled-full",
                    world.getName(), mode, reveal, fake);
        }
    }

    private void mode(CommandSender sender, String[] args) {
        if (args.length < 2) {
            messages.send(sender, "mode-invalid");
            return;
        }
        WorldSettings.HideMode parsed;
        try {
            parsed = WorldSettings.HideMode.valueOf(args[1].trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            messages.send(sender, "mode-invalid");
            return;
        }
        String target = resolveTargetScope(args.length >= 3 ? args[2] : null);
        if (target == null) {
            messages.send(sender, "world-not-found", args[2]);
            return;
        }
        plugin.setHideMode(target, parsed);
        messages.send(sender, "mode-updated", parsed.name(), target);
    }

    private void reveal(CommandSender sender, String[] args) {
        if (args.length < 2) {
            messages.send(sender, "reveal-invalid");
            return;
        }
        WorldSettings.RevealMode parsed;
        try {
            parsed = WorldSettings.RevealMode.valueOf(args[1].trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            messages.send(sender, "reveal-invalid");
            return;
        }
        String target = resolveTargetScope(args.length >= 3 ? args[2] : null);
        if (target == null) {
            messages.send(sender, "world-not-found", args[2]);
            return;
        }
        plugin.setRevealMode(target, parsed);
        messages.send(sender, "reveal-updated", parsed.name(), target);
    }

    private void fakeOres(CommandSender sender, String[] args) {
        if (args.length < 2) {
            messages.send(sender, "help-fakeores");
            return;
        }
        String val = args[1].trim().toLowerCase(Locale.ROOT);
        boolean enabled;
        if ("on".equals(val) || "true".equals(val) || "enable".equals(val)) {
            enabled = true;
        } else if ("off".equals(val) || "false".equals(val) || "disable".equals(val)) {
            enabled = false;
        } else {
            messages.send(sender, "help-fakeores");
            return;
        }
        String target = resolveTargetScope(args.length >= 3 ? args[2] : null);
        if (target == null) {
            messages.send(sender, "world-not-found", args[2]);
            return;
        }
        plugin.setFakeOresEnabled(target, enabled);
        messages.send(sender, "fakeores-updated", enabled ? "ON" : "OFF", target);
    }

    private void ores(CommandSender sender, String[] args) {
        String action = args.length >= 2 ? args[1].toLowerCase(Locale.ROOT) : "list";
        switch (action) {
            case "list" -> {
                String scope = resolveTargetScope(args.length >= 3 ? args[2] : null);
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
                String scope = resolveTargetScope(args.length >= 4 ? args[3] : null);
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

    private void toggle(CommandSender sender, String[] args) {
        World world;
        if (args.length >= 2) {
            world = Bukkit.getWorld(args[1]);
            if (world == null) {
                messages.send(sender, "world-not-found", args[1]);
                return;
            }
        } else if (sender instanceof Player player) {
            world = player.getWorld();
        } else {
            messages.send(sender, "help-toggle");
            return;
        }
        WorldSettings settings = plugin.config().settingsFor(world);
        if (settings == null) {
            messages.send(sender, "world-excluded", world.getName());
            return;
        }
        boolean next = !settings.enabled();
        plugin.setWorldEnabled(world.getName(), next);
        messages.send(sender, next ? "world-toggled-on" : "world-toggled-off", world.getName());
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

    private void help(CommandSender sender) {
        messages.send(sender, "help-header");
        messages.send(sender, "help-gui");
        messages.send(sender, "help-status");
        messages.send(sender, "help-mode");
        messages.send(sender, "help-reveal");
        messages.send(sender, "help-fakeores");
        messages.send(sender, "help-ores");
        messages.send(sender, "help-toggle");
        messages.send(sender, "help-lang");
        messages.send(sender, "help-refresh");
        messages.send(sender, "help-debug");
        messages.send(sender, "help-worlds");
        messages.send(sender, "help-reload");
        messages.send(sender, "help-help");
        if (sender instanceof Player player) {
            sendClickableGuiHint(player);
        }
    }

    @SuppressWarnings("deprecation")
    private void sendClickableGuiHint(Player player) {
        try {
            TextComponent prefix = new TextComponent(messages.prefix());
            TextComponent button = new TextComponent(messages.get("gui-click-button"));
            button.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/antixag gui"));
            button.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                    new ComponentBuilder(messages.get("gui-open-hint")).create()));
            prefix.addExtra(button);
            player.spigot().sendMessage(prefix);
        } catch (Throwable ignored) {
            messages.send(player, "gui-open-hint");
        }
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
                case "mode" -> filterPrefix(List.of("GRADUALLY", "FULL_VEIN", "ALL"), args[1]);
                case "reveal" -> filterPrefix(List.of("SINGLE", "VEIN"), args[1]);
                case "fakeores" -> filterPrefix(List.of("on", "off"), args[1]);
                case "ores" -> filterPrefix(List.of("list", "add", "remove"), args[1]);
                case "toggle" -> filterPrefix(plugin.allKnownWorlds(), args[1]);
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
            if ("mode".equals(sub) || "reveal".equals(sub) || "fakeores".equals(sub)) {
                return filterPrefix(worldScopes(), args[2]);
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
        scopes.add("defaults");
        scopes.addAll(plugin.allKnownWorlds());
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
        register(plugin, "antixag.bypass", "Allows bypassing the AntiXag protection", PermissionDefault.FALSE);
    }

    private static void register(Plugin plugin, String name, String description, PermissionDefault def) {
        if (plugin.getServer().getPluginManager().getPermission(name) != null) {
            return;
        }
        plugin.getServer().getPluginManager().addPermission(new Permission(name, description, def));
    }

    public static void sendRaw(Player player, String text) {
        player.sendMessage(ChatColor.translateAlternateColorCodes('&', text));
    }
}
