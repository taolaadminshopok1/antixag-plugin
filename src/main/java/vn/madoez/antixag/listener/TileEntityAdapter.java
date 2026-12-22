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

import com.comphenix.protocol.PacketType;
import com.comphenix.protocol.events.ListenerPriority;
import com.comphenix.protocol.events.PacketAdapter;
import com.comphenix.protocol.events.PacketContainer;
import com.comphenix.protocol.events.PacketEvent;
import com.comphenix.protocol.wrappers.BlockPosition;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;

/**
 * Intercepts outgoing {@code TILE_ENTITY_DATA} and {@code BLOCK_ACTION}
 * packets so hidden block entities (chests, barrels, spawners, shulkers,
 * furnaces) cannot leak ESP metadata outside chunk packets.
 */
public final class TileEntityAdapter extends PacketAdapter {

    private final AntiXagPlugin plugin;

    public TileEntityAdapter(AntiXagPlugin plugin) {
        super(plugin, ListenerPriority.LOW,
                PacketType.Play.Server.TILE_ENTITY_DATA,
                PacketType.Play.Server.BLOCK_ACTION);
        this.plugin = plugin;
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
        if (settings == null || !settings.enabled() || settings.hiddenBlocks().isEmpty()) {
            return;
        }
        if (plugin.config().hideOnlyInSurvival() && player.getGameMode() != GameMode.SURVIVAL) {
            return;
        }

        PacketContainer packet = event.getPacket();
        BlockPosition pos;
        try {
            pos = packet.getBlockPositionModifier().readSafely(0);
        } catch (RuntimeException exception) {
            return;
        }
        if (pos == null) {
            return;
        }

        int x = pos.getX();
        int y = pos.getY();
        int z = pos.getZ();
        if (y < settings.minY() || y > settings.maxY()) {
            return;
        }
        if (!Bukkit.isPrimaryThread()) {
            return;
        }
        if (!world.isChunkLoaded(x >> 4, z >> 4)) {
            return;
        }

        Material type = world.getBlockAt(x, y, z).getType();
        if (!settings.hiddenBlocks().contains(type)) {
            return;
        }
        if (plugin.revealer() != null
                && plugin.revealer().isRevealed(player.getUniqueId(), world.getUID(), x, y, z)) {
            return;
        }
        if (!settings.hidePlacedBlocks() && plugin.isPlayerPlaced(world.getUID(), x, y, z)) {
            return;
        }
        if (settings.hideMode() == WorldSettings.HideMode.GRADUALLY
                && !BlockChangeAdapter.isBuriedInWorld(world, x, y, z)) {
            return;
        }

        event.setCancelled(true);
    }
}
