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
import vn.madoez.antixag.protocol.PlayerContextCache;

import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBlockAction;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBlockEntityData;

import java.util.UUID;

/**
 * PacketEvents 2.x listener cancelling outgoing {@code BLOCK_ENTITY_DATA} and
 * {@code BLOCK_ACTION} packets for concealed storage/base-ESP blocks on Netty
 * I/O threads with ZERO Bukkit {@code World}/{@code Block} calls.
 */
public final class TileEntityAdapter extends PacketListenerAbstract {

    private final AntiXagPlugin plugin;

    public TileEntityAdapter(AntiXagPlugin plugin) {
        super(PacketListenerPriority.LOW);
        this.plugin = plugin;
    }

    @Override
    public void onPacketSend(PacketSendEvent event) {
        if (event.isCancelled()) {
            return;
        }
        var type = event.getPacketType();
        if (type != PacketType.Play.Server.BLOCK_ENTITY_DATA
                && type != PacketType.Play.Server.BLOCK_ACTION) {
            return;
        }
        User user = event.getUser();
        if (user == null || user.getUUID() == null) {
            return;
        }
        UUID playerId = user.getUUID();
        PlayerContextCache.PlayerContext ctx = plugin.playerContexts().get(playerId);
        if (ctx == null || ctx.isBypassed(plugin.config())) {
            return;
        }

        WorldSettings settings = plugin.config().settingsForWorldName(ctx.worldName());
        if (settings == null || !settings.enabled() || !settings.storageHidingEnabled()) {
            return;
        }

        Vector3i pos;
        if (type == PacketType.Play.Server.BLOCK_ENTITY_DATA) {
            pos = new WrapperPlayServerBlockEntityData(event).getPosition();
        } else {
            pos = new WrapperPlayServerBlockAction(event).getBlockPosition();
        }
        if (pos == null) {
            return;
        }

        int x = pos.getX();
        int y = pos.getY();
        int z = pos.getZ();
        UUID worldId = ctx.worldId();

        if (!plugin.storageTracker().isTrackedHidden(worldId, x, y, z)) {
            return;
        }
        if (plugin.revealer() != null && plugin.revealer().isRevealed(playerId, worldId, x, y, z)) {
            return;
        }
        if (!settings.hidePlacedBlocks() && plugin.isPlayerPlaced(worldId, x, y, z)) {
            return;
        }

        event.setCancelled(true);
    }
}
