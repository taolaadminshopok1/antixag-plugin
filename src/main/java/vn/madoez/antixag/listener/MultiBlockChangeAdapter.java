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
package vn.madoez.antixag.listener;

import vn.madoez.antixag.AntiXagPlugin;
import vn.madoez.antixag.config.WorldSettings;
import vn.madoez.antixag.engine.Camouflage;
import vn.madoez.antixag.protocol.BlockStateRegistry;

import com.comphenix.protocol.PacketType;
import com.comphenix.protocol.events.ListenerPriority;
import com.comphenix.protocol.events.PacketAdapter;
import com.comphenix.protocol.events.PacketContainer;
import com.comphenix.protocol.events.PacketEvent;
import com.comphenix.protocol.wrappers.BlockPosition;
import com.comphenix.protocol.wrappers.MultiBlockChangeInfo;
import com.comphenix.protocol.wrappers.WrappedBlockData;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.util.Arrays;

/**
 * Rewrites batched block change packets ({@code ClientboundSectionBlocksUpdatePacket}).
 *
 * <p>Supports Minecraft 1.16.2+ section-based multi-block packets
 * ({@code SectionPosition + short[] + WrappedBlockData[]}) as well as legacy
 * wrappers, clones packets before modification to protect bypass players, and
 * reuses cached camouflage {@link WrappedBlockData} wrappers.</p>
 */
public final class MultiBlockChangeAdapter extends PacketAdapter {

    private final AntiXagPlugin plugin;
    private final BlockStateRegistry registry;

    public MultiBlockChangeAdapter(AntiXagPlugin plugin, BlockStateRegistry registry) {
        super(plugin, ListenerPriority.LOW, PacketType.Play.Server.MULTI_BLOCK_CHANGE);
        this.plugin = plugin;
        this.registry = registry;
    }

    @Override
    public void onPacketSending(PacketEvent event) {
        if (event.isCancelled()) {
            return;
        }

        Player player = event.getPlayer();
        if (player == null) {
            return;
        }
        if (plugin.isBypassedCached(player)) {
            return;
        }

        World world = player.getWorld();
        WorldSettings settings = plugin.config().settingsFor(world);
        if (settings == null || !settings.enabled()) {
            return;
        }
        if (plugin.config().hideOnlyInSurvival() && player.getGameMode() != GameMode.SURVIVAL) {
            return;
        }

        PacketContainer packet = event.getPacket();

        if (packet.getBlockDataArrays().size() > 0
                && packet.getShortArrays().size() > 0
                && packet.getSectionPositions().size() > 0) {
            handleModernPacket(event, packet, player, world, settings);
        } else {
            handleLegacyPacket(event, packet, player, world, settings);
        }
    }

    private void handleModernPacket(PacketEvent event,
                                    PacketContainer packet,
                                    Player player,
                                    World world,
                                    WorldSettings settings) {
        BlockPosition sectionPos;
        short[] positions;
        WrappedBlockData[] data;
        try {
            sectionPos = packet.getSectionPositions().read(0);
            positions = packet.getShortArrays().read(0);
            data = packet.getBlockDataArrays().read(0);
        } catch (RuntimeException exception) {
            return;
        }
        if (sectionPos == null || positions == null || data == null || data.length == 0) {
            return;
        }

        int baseX = sectionPos.getX() << 4;
        int baseY = sectionPos.getY() << 4;
        int baseZ = sectionPos.getZ() << 4;
        if (baseY + 15 < settings.minY() || baseY > settings.maxY()) {
            return;
        }

        int count = Math.min(positions.length, data.length);
        WrappedBlockData[] updated = null;
        int rewritten = 0;

        for (int i = 0; i < count; i++) {
            WrappedBlockData entry = data[i];
            if (entry == null) {
                continue;
            }
            Material material = entry.getType();
            if (!settings.hiddenBlocks().contains(material)) {
                continue;
            }

            short packed = positions[i];
            int x = baseX + ((packed >>> 8) & 0xF);
            int z = baseZ + ((packed >>> 4) & 0xF);
            int y = baseY + (packed & 0xF);
            if (y < settings.minY() || y > settings.maxY()) {
                continue;
            }

            if (plugin.revealer().isRevealed(player.getUniqueId(), world.getUID(), x, y, z)) {
                continue;
            }
            if (!settings.hidePlacedBlocks() && plugin.isPlayerPlaced(world.getUID(), x, y, z)) {
                continue;
            }
            if (settings.hideMode() == WorldSettings.HideMode.GRADUALLY && isPrimaryThreadSafe()) {
                if (!BlockChangeAdapter.isBuriedInWorld(world, x, y, z)) {
                    continue;
                }
            }

            Material camouflage = Camouflage.forOre(settings, world.getEnvironment(), material,
                    x, y, z, plugin.sessionSalt());
            if (registry.idOf(camouflage) < 0) {
                continue;
            }

            if (updated == null) {
                updated = Arrays.copyOf(data, data.length);
            }
            updated[i] = plugin.revealer().cachedWrapped(camouflage);
            rewritten++;
        }

        if (rewritten > 0 && updated != null) {
            try {
                PacketContainer cloned = packet.shallowClone();
                cloned.getBlockDataArrays().write(0, updated);
                event.setPacket(cloned);
            } catch (RuntimeException exception) {
                try {
                    packet.getBlockDataArrays().write(0, updated);
                } catch (RuntimeException nested) {
                    plugin.debug("Unable to write modern multi-block change packet: "
                            + nested.getMessage());
                    return;
                }
            }
            plugin.countOres(rewritten);
            if (plugin.config().debug()) {
                plugin.debug("Hid " + rewritten + " ores in multi-block change for "
                        + player.getName());
            }
        }
    }

    @SuppressWarnings("deprecation")
    private void handleLegacyPacket(PacketEvent event,
                                    PacketContainer packet,
                                    Player player,
                                    World world,
                                    WorldSettings settings) {
        MultiBlockChangeInfo[] records;
        try {
            records = packet.getMultiBlockChangeInfoArrays().read(0);
        } catch (RuntimeException exception) {
            return;
        }
        if (records == null || records.length == 0) {
            return;
        }

        MultiBlockChangeInfo[] updated = null;
        int rewritten = 0;

        for (int i = 0; i < records.length; i++) {
            MultiBlockChangeInfo record = records[i];
            if (record == null) {
                continue;
            }
            WrappedBlockData data;
            try {
                data = record.getData();
            } catch (RuntimeException exception) {
                continue;
            }
            if (data == null) {
                continue;
            }
            Material material = data.getType();
            if (!settings.hiddenBlocks().contains(material)) {
                continue;
            }
            int x = record.getAbsoluteX();
            int y = record.getY();
            int z = record.getAbsoluteZ();
            if (y < settings.minY() || y > settings.maxY()) {
                continue;
            }
            if (plugin.revealer().isRevealed(player.getUniqueId(), world.getUID(), x, y, z)) {
                continue;
            }
            Material camouflage = Camouflage.forOre(settings, world.getEnvironment(), material,
                    x, y, z, plugin.sessionSalt());
            if (registry.idOf(camouflage) < 0) {
                continue;
            }
            if (updated == null) {
                updated = Arrays.copyOf(records, records.length);
            }
            updated[i] = new MultiBlockChangeInfo(record.getLocation(world),
                    plugin.revealer().cachedWrapped(camouflage));
            rewritten++;
        }

        if (rewritten > 0 && updated != null) {
            try {
                PacketContainer cloned = packet.shallowClone();
                cloned.getMultiBlockChangeInfoArrays().write(0, updated);
                event.setPacket(cloned);
            } catch (RuntimeException exception) {
                try {
                    packet.getMultiBlockChangeInfoArrays().write(0, updated);
                } catch (RuntimeException nested) {
                    plugin.debug("Unable to write legacy multi-block change packet: "
                            + nested.getMessage());
                    return;
                }
            }
            plugin.countOres(rewritten);
        }
    }

    private static boolean isPrimaryThreadSafe() {
        return Bukkit.getServer() == null || Bukkit.isPrimaryThread();
    }
}