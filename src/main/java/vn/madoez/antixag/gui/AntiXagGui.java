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
package vn.madoez.antixag.gui;

import vn.madoez.antixag.AntiXagPlugin;
import vn.madoez.antixag.config.WorldSettings;
import vn.madoez.antixag.lang.Messages;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Bilingual interactive chest GUI for managing AntiXag conveniently in-game.
 *
 * <p>Uses a dedicated {@link MenuHolder} so inventory clicks cannot be spoofed
 * and supports all Minecraft versions 1.20.2 through 26.x without hardcoded
 * legacy enchantment enum names.</p>
 */
public final class AntiXagGui implements Listener {

    private static final List<Material> PRESET_BLOCKS = List.of(
            Material.COAL_ORE, Material.DEEPSLATE_COAL_ORE,
            Material.COPPER_ORE, Material.DEEPSLATE_COPPER_ORE,
            Material.IRON_ORE, Material.DEEPSLATE_IRON_ORE,
            Material.GOLD_ORE, Material.DEEPSLATE_GOLD_ORE,
            Material.NETHER_GOLD_ORE, Material.NETHER_QUARTZ_ORE,
            Material.REDSTONE_ORE, Material.DEEPSLATE_REDSTONE_ORE,
            Material.LAPIS_ORE, Material.DEEPSLATE_LAPIS_ORE,
            Material.DIAMOND_ORE, Material.DEEPSLATE_DIAMOND_ORE,
            Material.EMERALD_ORE, Material.DEEPSLATE_EMERALD_ORE,
            Material.ANCIENT_DEBRIS,
            Material.RAW_IRON_BLOCK, Material.RAW_GOLD_BLOCK, Material.RAW_COPPER_BLOCK,
            Material.GILDED_BLACKSTONE, Material.BUDDING_AMETHYST,
            Material.CHEST, Material.TRAPPED_CHEST, Material.BARREL,
            Material.ENDER_CHEST, Material.SHULKER_BOX, Material.SPAWNER,
            Material.HOPPER, Material.FURNACE, Material.BLAST_FURNACE,
            Material.DIAMOND_BLOCK, Material.EMERALD_BLOCK, Material.GOLD_BLOCK,
            Material.IRON_BLOCK, Material.NETHERITE_BLOCK
    );

    private static final Method GLINT_OVERRIDE_METHOD = resolveGlintMethod();

    private final AntiXagPlugin plugin;

    public AntiXagGui(AntiXagPlugin plugin) {
        this.plugin = plugin;
    }

    private static Method resolveGlintMethod() {
        try {
            return ItemMeta.class.getMethod("setEnchantmentGlintOverride", Boolean.class);
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }

    public void openMain(Player player) {
        openMain(player, null);
    }

    public void openMain(Player player, String targetSection) {
        boolean vi = isVietnamese();
        String scope = targetSection == null ? "defaults" : targetSection;
        String title = Messages.colorize("&c&lAntiXag &8» &f"
                + ("defaults".equals(scope) ? (vi ? "Cấu Hình Chung" : "Global Settings") : scope));

        MenuHolder holder = new MenuHolder(PageType.MAIN, scope, List.of());
        Inventory inv = Bukkit.createInventory(holder, 27, title);
        holder.setInventory(inv);

        fillBorder(inv);

        WorldSettings settings = resolveSettings(scope);
        World currentWorld = player.getWorld();
        WorldSettings currentWorldSettings = plugin.config().settingsFor(currentWorld);
        boolean currentWorldEnabled = currentWorldSettings != null && currentWorldSettings.enabled();

        // Slot 10: Current World quick toggle
        inv.setItem(10, item(
                currentWorldEnabled ? Material.GRASS_BLOCK : Material.BARRIER,
                vi ? "&aThế Giới Hiện Tại: &f" + currentWorld.getName()
                        : "&aCurrent World: &f" + currentWorld.getName(),
                Arrays.asList(
                        statusLine(vi ? "Trạng thái" : "Status", currentWorldEnabled, vi),
                        currentWorldSettings == null
                                ? Messages.colorize(vi ? "&eĐang nằm trong excluded-worlds" : "&eIn excluded-worlds")
                                : Messages.colorize(vi ? "&7Nhấn để Bật/Tắt bảo vệ" : "&7Click to toggle protection")
                ),
                currentWorldEnabled
        ));

        // Slot 11: Hide Mode
        inv.setItem(11, item(
                Material.DEEPSLATE_DIAMOND_ORE,
                vi ? "&bChế Độ Ẩn (Hide Mode): &f" + settings.hideMode().name()
                        : "&bHide Mode: &f" + settings.hideMode().name(),
                Arrays.asList(
                        "&7• GRADUALLY: " + (vi ? "Chỉ ẩn quặng bị lấp kín" : "Only buried ores"),
                        "&7• FULL_VEIN: " + (vi ? "Ẩn cả mạch nếu 1 khối bị che" : "Entire vein if any buried"),
                        "&7• ALL: " + (vi ? "Ẩn toàn bộ quặng kể cả lộ thiên" : "All configured ores"),
                        "",
                        vi ? "&eNhấn để chuyển chế độ" : "&eClick to cycle mode"
                ),
                true
        ));

        // Slot 12: Reveal Mode
        inv.setItem(12, item(
                Material.IRON_PICKAXE,
                vi ? "&eChế Độ Hiện (Reveal): &f" + settings.revealMode().name()
                        : "&eReveal Mode: &f" + settings.revealMode().name(),
                Arrays.asList(
                        "&7• SINGLE: " + (vi ? "Hiện từng viên bị lộ" : "Only exposed ore"),
                        "&7• VEIN: " + (vi ? "Hiện cả mạch khi chạm vào" : "Whole vein on expose"),
                        "",
                        vi ? "&eNhấn để chuyển chế độ" : "&eClick to cycle reveal"
                ),
                false
        ));

        // Slot 13: Fake Ores (Engine Mode 2)
        boolean fakeOn = settings.fakeOresEnabled();
        inv.setItem(13, item(
                fakeOn ? Material.ANCIENT_DEBRIS : Material.STONE,
                vi ? "&dQuặng Giả (Mode 2): " + onOff(fakeOn, vi)
                        : "&dFake Ores (Mode 2): " + onOff(fakeOn, vi),
                Arrays.asList(
                        vi ? "&7Chèn quặng giả vào đá ngầm để chống"
                                : "&7Injects decoy ores into buried stone",
                        vi ? "&7Baritone/ESP. Tự xóa trước khi đào!"
                                : "&7to blind Baritone/ESP. Auto-cleared on mine!",
                        vi ? "&fMật độ: &e" + Math.round(settings.fakeOreDensity() * 100) + "%"
                                : "&fDensity: &e" + Math.round(settings.fakeOreDensity() * 100) + "%",
                        "",
                        vi ? "&eNhấn để Bật/Tắt" : "&eClick to toggle"
                ),
                fakeOn
        ));

        // Slot 14: Hidden Blocks Editor
        inv.setItem(14, item(
                Material.DIAMOND_ORE,
                vi ? "&6Danh Sách Khối Ẩn (&f" + settings.hiddenBlocks().size() + "&6)"
                        : "&6Hidden Blocks (&f" + settings.hiddenBlocks().size() + "&6)",
                Arrays.asList(
                        vi ? "&7Thêm hoặc xóa quặng, rương, spawner..."
                                : "&7Add or remove ores, chests, spawners...",
                        "",
                        vi ? "&eNhấn để mở bộ chọn" : "&eClick to open editor"
                ),
                false
        ));

        // Slot 15: Worlds Manager
        inv.setItem(15, item(
                Material.FILLED_MAP,
                vi ? "&3Quản Lý Thế Giới (&f" + Bukkit.getWorlds().size() + "&3)"
                        : "&3Worlds Manager (&f" + Bukkit.getWorlds().size() + "&3)",
                Arrays.asList(
                        vi ? "&7Xem và chỉnh riêng từng thế giới"
                                : "&7Inspect & customize each world",
                        "",
                        vi ? "&eNhấn để mở danh sách thế giới" : "&eClick to open worlds"
                ),
                false
        ));

        // Slot 16: Live Diagnostics
        String pipeline = plugin.isAsyncActive()
                ? "async (" + plugin.config().asyncChunkThreads() + "t)"
                : "inline";
        inv.setItem(16, item(
                Material.SPYGLASS,
                vi ? "&aThống Kê Hoạt Động" : "&aLive Statistics",
                Arrays.asList(
                        (vi ? "&fPhiên bản MC: &a" : "&fMC Version: &a") + plugin.serverVersion(),
                        (vi ? "&fĐịnh dạng gói: &a" : "&fWire format: &a") + plugin.wireFormat().describe(),
                        (vi ? "&fLuồng xử lý: &a" : "&fChunk pipeline: &a") + pipeline,
                        (vi ? "&fChunk đã xử lý: &a" : "&fChunks processed: &a") + plugin.chunksProcessed(),
                        (vi ? "&fQuặng đã ẩn: &a" : "&fOres hidden: &a") + plugin.oresHidden(),
                        (vi ? "&fQuặng giả: &a" : "&fDecoy ores: &a") + plugin.fakeOresPlaced(),
                        (vi ? "&fThời gian TB: &a" : "&fAvg time: &a")
                                + String.format(Locale.ROOT, "%.3fms", plugin.averageChunkMillis())
                ),
                false
        ));

        // Bottom row toggles
        inv.setItem(19, toggleItem(
                Material.COBBLESTONE,
                vi ? "Ẩn Quặng Người Chơi Đặt" : "Hide Placed Blocks",
                plugin.config().hidePlacedBlocks(),
                vi
        ));

        inv.setItem(20, toggleItem(
                Material.TNT,
                vi ? "Chống Lộ Khi Nổ" : "Protect From Explosions",
                plugin.config().protectFromExplosions(),
                vi
        ));

        inv.setItem(21, toggleItem(
                Material.IRON_CHESTPLATE,
                vi ? "Chỉ Ẩn Ở Survival" : "Hide Only In Survival",
                plugin.config().hideOnlyInSurvival(),
                vi
        ));

        inv.setItem(22, item(
                Material.BOOK,
                vi ? "&fNgôn Ngữ: &aTiếng Việt (VI)" : "&fLanguage: &aEnglish (EN)",
                List.of(vi ? "&eNhấn để đổi sang English" : "&eClick to switch to Tiếng Việt"),
                false
        ));

        inv.setItem(23, toggleItem(
                Material.REDSTONE_TORCH,
                vi ? "Chế Độ Gỡ Lỗi (Debug)" : "Debug Mode",
                plugin.config().debug(),
                vi
        ));

        inv.setItem(24, item(
                Material.ENDER_EYE,
                vi ? "&bLàm Mới Chunk Xung Quanh" : "&bRefresh Nearby Chunks",
                List.of(vi ? "&7Áp dụng thay đổi ngay lập tức (bán kính 4)"
                        : "&7Apply config changes immediately (radius 4)"),
                false
        ));

        inv.setItem(25, item(
                Material.NETHER_STAR,
                vi ? "&aTải Lại Cấu Hình (Reload)" : "&aReload Configuration",
                List.of(vi ? "&7Đọc lại config.yml & messages" : "&7Reloads config.yml & language files"),
                false
        ));

        player.openInventory(inv);
    }

    public void openWorlds(Player player) {
        boolean vi = isVietnamese();
        List<World> worlds = Bukkit.getWorlds();
        int rows = Math.max(3, Math.min(6, (worlds.size() + 8) / 9 + 1));
        int size = rows * 9;
        String title = Messages.colorize("&c&lAntiXag &8» &f"
                + (vi ? "Danh Sách Thế Giới" : "Worlds"));

        List<String> worldNames = new ArrayList<>();
        for (World w : worlds) {
            worldNames.add(w.getName());
        }

        MenuHolder holder = new MenuHolder(PageType.WORLDS, "defaults", worldNames);
        Inventory inv = Bukkit.createInventory(holder, size, title);
        holder.setInventory(inv);

        for (int i = 0; i < worlds.size() && i < size - 9; i++) {
            World world = worlds.get(i);
            WorldSettings ws = plugin.config().settingsFor(world);
            Material icon = switch (world.getEnvironment()) {
                case NETHER -> Material.NETHERRACK;
                case THE_END -> Material.END_STONE;
                default -> Material.GRASS_BLOCK;
            };
            if (ws == null) {
                inv.setItem(i, item(
                        Material.BARRIER,
                        "&e" + world.getName(),
                        List.of(vi ? "&cĐang nằm trong excluded-worlds"
                                : "&cExcluded via settings.excluded-worlds"),
                        false
                ));
            } else {
                inv.setItem(i, item(
                        icon,
                        (ws.enabled() ? "&a" : "&c") + world.getName(),
                        Arrays.asList(
                                statusLine(vi ? "Bảo vệ" : "Enabled", ws.enabled(), vi),
                                Messages.colorize("&fHide: &b" + ws.hideMode().name()),
                                Messages.colorize("&fReveal: &e" + ws.revealMode().name()),
                                Messages.colorize("&fFake Ores: " + onOff(ws.fakeOresEnabled(), vi)),
                                Messages.colorize("&fY-Range: &7" + ws.minY() + " .. " + ws.maxY()),
                                "",
                                Messages.colorize(vi ? "&eChuột trái: &7Bật/Tắt" : "&eLeft-click: &7Enable/Disable"),
                                Messages.colorize(vi ? "&eChuột phải: &7Đổi HideMode" : "&eRight-click: &7Cycle HideMode"),
                                Messages.colorize(vi ? "&eShift+Click: &7Bật/Tắt Quặng Giả" : "&eShift-click: &7Toggle Fake Ores")
                        ),
                        ws.enabled()
                ));
            }
        }

        inv.setItem(size - 5, item(
                Material.ARROW,
                vi ? "&eQuay Lại" : "&eBack",
                List.of(vi ? "&7Về menu chính" : "&7Return to main menu"),
                false
        ));

        player.openInventory(inv);
    }

    public void openOres(Player player, String targetSection) {
        boolean vi = isVietnamese();
        String scope = targetSection == null ? "defaults" : targetSection;
        WorldSettings settings = resolveSettings(scope);

        Set<Material> ordered = new LinkedHashSet<>(PRESET_BLOCKS);
        ordered.addAll(settings.hiddenBlocks());
        List<Material> items = new ArrayList<>(ordered);

        int size = 54;
        String title = Messages.colorize("&c&lAntiXag &8» &f"
                + (vi ? "Chọn Khối Ẩn" : "Hidden Blocks"));

        List<String> names = new ArrayList<>();
        for (Material m : items) {
            names.add(m.name());
        }

        MenuHolder holder = new MenuHolder(PageType.ORES, scope, names);
        Inventory inv = Bukkit.createInventory(holder, size, title);
        holder.setInventory(inv);

        for (int i = 0; i < items.size() && i < 45; i++) {
            Material mat = items.get(i);
            boolean active = settings.hiddenBlocks().contains(mat);
            inv.setItem(i, item(
                    mat.isItem() ? mat : Material.STONE,
                    (active ? "&a✔ " : "&c✘ ") + mat.name(),
                    List.of(
                            statusLine(vi ? "Trạng thái" : "State", active, vi),
                            Messages.colorize(vi ? "&eNhấn để Thêm/Xóa" : "&eClick to toggle")
                    ),
                    active
            ));
        }

        for (int slot = 45; slot < 54; slot++) {
            inv.setItem(slot, fillerPane());
        }
        inv.setItem(49, item(
                Material.ARROW,
                vi ? "&eQuay Lại" : "&eBack",
                List.of(vi ? "&7Về menu chính" : "&7Return to main menu"),
                false
        ));

        player.openInventory(inv);
    }

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof MenuHolder holder)) {
            return;
        }
        event.setCancelled(true);

        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!player.hasPermission("antixag.admin")) {
            player.closeInventory();
            return;
        }
        int slot = event.getRawSlot();
        if (slot < 0 || slot >= event.getView().getTopInventory().getSize()) {
            return;
        }

        switch (holder.page) {
            case MAIN -> handleMainClick(player, holder.targetSection, slot);
            case WORLDS -> handleWorldsClick(player, holder, slot, event.getClick());
            case ORES -> handleOresClick(player, holder, slot);
        }
    }

    @EventHandler
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof MenuHolder) {
            event.setCancelled(true);
        }
    }

    private void handleMainClick(Player player, String scope, int slot) {
        switch (slot) {
            case 10 -> {
                World world = player.getWorld();
                WorldSettings ws = plugin.config().settingsFor(world);
                if (ws == null) {
                    plugin.messages().send(player, "world-excluded", world.getName());
                } else {
                    boolean next = !ws.enabled();
                    plugin.setWorldEnabled(world.getName(), next);
                    plugin.messages().send(player, next ? "world-toggled-on" : "world-toggled-off",
                            world.getName());
                    openMain(player, scope);
                }
            }
            case 11 -> {
                WorldSettings.HideMode current = resolveSettings(scope).hideMode();
                WorldSettings.HideMode[] values = WorldSettings.HideMode.values();
                WorldSettings.HideMode next = values[(current.ordinal() + 1) % values.length];
                plugin.setHideMode(scope, next);
                plugin.messages().send(player, "mode-updated", next.name(), scope);
                openMain(player, scope);
            }
            case 12 -> {
                WorldSettings.RevealMode current = resolveSettings(scope).revealMode();
                WorldSettings.RevealMode next = current == WorldSettings.RevealMode.SINGLE
                        ? WorldSettings.RevealMode.VEIN
                        : WorldSettings.RevealMode.SINGLE;
                plugin.setRevealMode(scope, next);
                plugin.messages().send(player, "reveal-updated", next.name(), scope);
                openMain(player, scope);
            }
            case 13 -> {
                boolean next = !resolveSettings(scope).fakeOresEnabled();
                plugin.setFakeOresEnabled(scope, next);
                plugin.messages().send(player, "fakeores-updated", next ? "ON" : "OFF", scope);
                openMain(player, scope);
            }
            case 14 -> openOres(player, scope);
            case 15 -> openWorlds(player);
            case 19 -> {
                plugin.setBooleanSetting("settings.hide-placed-blocks", !plugin.config().hidePlacedBlocks());
                openMain(player, scope);
            }
            case 20 -> {
                plugin.setBooleanSetting("settings.protect-from-explosions", !plugin.config().protectFromExplosions());
                openMain(player, scope);
            }
            case 21 -> {
                plugin.setBooleanSetting("settings.hide-only-in-survival", !plugin.config().hideOnlyInSurvival());
                openMain(player, scope);
            }
            case 22 -> {
                String nextLang = isVietnamese() ? "en" : "vi";
                plugin.setLanguage(nextLang);
                plugin.messages().send(player, "language-updated", nextLang);
                openMain(player, scope);
            }
            case 23 -> {
                boolean next = !plugin.config().debug();
                plugin.setDebug(next);
                plugin.messages().send(player, next ? "debug-enabled" : "debug-disabled");
                openMain(player, scope);
            }
            case 24 -> {
                int count = plugin.refreshChunksAround(player, 4);
                plugin.messages().send(player, "refresh-done", count, player.getWorld().getName());
            }
            case 25 -> {
                long start = System.currentTimeMillis();
                plugin.reloadEverything();
                plugin.messages().send(player, "reloaded", System.currentTimeMillis() - start);
                openMain(player, scope);
            }
            default -> {
                // ignore border slots
            }
        }
    }

    private void handleWorldsClick(Player player, MenuHolder holder, int slot, ClickType click) {
        int size = holder.getInventory().getSize();
        if (slot == size - 5) {
            openMain(player, "defaults");
            return;
        }
        if (slot >= holder.entries.size()) {
            return;
        }
        String worldName = holder.entries.get(slot);
        World world = Bukkit.getWorld(worldName);
        if (world == null) {
            return;
        }
        WorldSettings ws = plugin.config().settingsFor(world);
        if (ws == null) {
            plugin.messages().send(player, "world-excluded", worldName);
            return;
        }
        if (click.isShiftClick()) {
            boolean next = !ws.fakeOresEnabled();
            plugin.setFakeOresEnabled(worldName, next);
            plugin.messages().send(player, "fakeores-updated", next ? "ON" : "OFF", worldName);
        } else if (click.isRightClick()) {
            WorldSettings.HideMode[] values = WorldSettings.HideMode.values();
            WorldSettings.HideMode next = values[(ws.hideMode().ordinal() + 1) % values.length];
            plugin.setHideMode(worldName, next);
            plugin.messages().send(player, "mode-updated", next.name(), worldName);
        } else {
            boolean next = !ws.enabled();
            plugin.setWorldEnabled(worldName, next);
            plugin.messages().send(player, next ? "world-toggled-on" : "world-toggled-off", worldName);
        }
        openWorlds(player);
    }

    private void handleOresClick(Player player, MenuHolder holder, int slot) {
        if (slot == 49) {
            openMain(player, holder.targetSection);
            return;
        }
        if (slot < 0 || slot >= 45 || slot >= holder.entries.size()) {
            return;
        }
        Material mat = Material.matchMaterial(holder.entries.get(slot));
        if (mat == null) {
            return;
        }
        WorldSettings settings = resolveSettings(holder.targetSection);
        if (settings.hiddenBlocks().contains(mat)) {
            plugin.removeHiddenBlock(holder.targetSection, mat);
            plugin.messages().send(player, "ores-removed", mat.name(), holder.targetSection);
        } else {
            plugin.addHiddenBlock(holder.targetSection, mat);
            plugin.messages().send(player, "ores-added", mat.name(), holder.targetSection);
        }
        openOres(player, holder.targetSection);
    }

    private WorldSettings resolveSettings(String scope) {
        if ("defaults".equalsIgnoreCase(scope)) {
            return plugin.config().defaults();
        }
        WorldSettings ws = plugin.settingsForWorld(scope);
        return ws != null ? ws : plugin.config().defaults();
    }

    private boolean isVietnamese() {
        return "vi".equalsIgnoreCase(plugin.messages().language());
    }

    private String statusLine(String label, boolean enabled, boolean vi) {
        return Messages.colorize("&f" + label + ": " + onOff(enabled, vi));
    }

    private String onOff(boolean enabled, boolean vi) {
        if (enabled) {
            return vi ? "&aBẬT" : "&aON";
        }
        return vi ? "&cTẮT" : "&cOFF";
    }

    private void fillBorder(Inventory inv) {
        ItemStack pane = fillerPane();
        for (int i = 0; i < inv.getSize(); i++) {
            inv.setItem(i, pane);
        }
    }

    private ItemStack fillerPane() {
        return item(Material.GRAY_STAINED_GLASS_PANE, " ", List.of(), false);
    }

    private ItemStack toggleItem(Material material, String name, boolean state, boolean vi) {
        return item(
                material,
                "&f" + name + ": " + onOff(state, vi),
                List.of(vi ? "&eNhấn để Bật/Tắt" : "&eClick to toggle"),
                state
        );
    }

    private ItemStack item(Material material, String name, List<String> lore, boolean glint) {
        ItemStack stack = new ItemStack(material == null || !material.isItem() ? Material.STONE : material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(Messages.colorize(name));
            if (lore != null && !lore.isEmpty()) {
                List<String> colored = new ArrayList<>(lore.size());
                for (String line : lore) {
                    colored.add(Messages.colorize(line));
                }
                meta.setLore(colored);
            }
            meta.addItemFlags(ItemFlag.values());
            if (glint && GLINT_OVERRIDE_METHOD != null) {
                try {
                    GLINT_OVERRIDE_METHOD.invoke(meta, Boolean.TRUE);
                } catch (ReflectiveOperationException | RuntimeException ignored) {
                    // Fallback gracefully on 1.20.2 - 1.20.4.
                }
            }
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private enum PageType {
        MAIN,
        WORLDS,
        ORES
    }

    private static final class MenuHolder implements InventoryHolder {
        private final PageType page;
        private final String targetSection;
        private final List<String> entries;
        private Inventory inventory;

        MenuHolder(PageType page, String targetSection, List<String> entries) {
            this.page = page;
            this.targetSection = targetSection;
            this.entries = entries;
        }

        void setInventory(Inventory inventory) {
            this.inventory = inventory;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
