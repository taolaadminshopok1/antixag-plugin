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
import vn.madoez.antixag.protocol.WorldLookupTable;

import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerMultiBlockChange;

import java.util.UUID;

/**
 * PacketEvents 2.x listener adapting outgoing {@code MULTI_BLOCK_CHANGE}
 * packets in place on Netty I/O threads with zero Bukkit {@code World}/{@code Block}
 * API calls and zero intermediate array allocations.
 */
public final class MultiBlockChangeAdapter extends PacketListenerAbstract {

    /** Predicate identifying positions that must not be concealed (already revealed or player-placed). */
    @FunctionalInterface
    public interface PositionSkipCheck {
        boolean shouldSkip(int x, int y, int z, boolean isStorage);
    }

    private final AntiXagPlugin plugin;

    public MultiBlockChangeAdapter(AntiXagPlugin plugin) {
        super(PacketListenerPriority.LOW);
        this.plugin = plugin;
    }

    @Override
    public void onPacketSend(PacketSendEvent event) {
        if (event.isCancelled() || event.getPacketType() != PacketType.Play.Server.MULTI_BLOCK_CHANGE) {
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
        if (settings == null || !settings.enabled()) {
            return;
        }
        if (plugin.msptThrottle().effectiveMode(settings.engineMode()) == WorldSettings.EngineMode.OFF) {
            return;
        }

        WorldLookupTable table = plugin.obfuscator().lookupTable(settings, ctx.environment());
        if (!table.hasAnyTargets()) {
            return;
        }

        WrapperPlayServerMultiBlockChange wrapper = new WrapperPlayServerMultiBlockChange(event);
        WrapperPlayServerMultiBlockChange.EncodedBlock[] blocks = wrapper.getBlocks();
        if (blocks == null || blocks.length == 0) {
            return;
        }

        UUID worldId = ctx.worldId();
        double radiusSq = (double) settings.storageRevealRadius() * settings.storageRevealRadius();

        int rewritten = adaptEncodedBlocks(
                blocks,
                table,
                settings,
                plugin.sessionSalt(),
                (x, y, z, isStorage) -> {
                    if (plugin.revealer().isRevealed(playerId, worldId, x, y, z)) {
                        return true;
                    }
                    if (!settings.hidePlacedBlocks() && plugin.isPlayerPlaced(worldId, x, y, z)) {
                        return true;
                    }
                    if (isStorage) {
                        double dx = (x + 0.5) - ctx.x();
                        double dy = (y + 0.5) - ctx.y();
                        double dz = (z + 0.5) - ctx.z();
                        return dx * dx + dy * dy + dz * dz <= radiusSq
                                && !plugin.storageTracker().isTrackedHidden(worldId, x, y, z);
                    }
                    return false;
                });

        if (rewritten > 0) {
            event.markForReEncode(true);
            plugin.countOres(rewritten);
            if (plugin.config().debug()) {
                plugin.debug("Hid " + rewritten + " targets in MULTI_BLOCK_CHANGE for " + ctx.name());
            }
        }
    }

    /**
     * Pure, zero-allocation in-place adaptation of PacketEvents
     * {@link WrapperPlayServerMultiBlockChange.EncodedBlock} entries.
     *
     * @return number of entries rewritten to camouflage state IDs
     */
    public static int adaptEncodedBlocks(WrapperPlayServerMultiBlockChange.EncodedBlock[] blocks,
                                         WorldLookupTable table,
                                         WorldSettings settings,
                                         long salt,
                                         PositionSkipCheck skipCheck) {
        if (blocks == null || blocks.length == 0 || table == null || settings == null || !settings.enabled()) {
            return 0;
        }
        int minY = settings.minY();
        int maxY = settings.maxY();
        int rewritten = 0;

        for (int i = 0; i < blocks.length; i++) {
            WrapperPlayServerMultiBlockChange.EncodedBlock entry = blocks[i];
            if (entry == null) {
                continue;
            }
            int blockId = entry.getBlockId();
            if (!table.isHiddenTarget(blockId)) {
                continue;
            }
            boolean isStorage = table.isStorageTarget(blockId);
            int y = entry.getY();
            if (!isStorage && (y < minY || y > maxY)) {
                continue;
            }
            int x = entry.getX();
            int z = entry.getZ();
            if (skipCheck != null && skipCheck.shouldSkip(x, y, z, isStorage)) {
                continue;
            }
            int replacementId = table.replacementFor(blockId, x, y, z, salt);
            if (replacementId < 0 || replacementId == blockId) {
                continue;
            }
            entry.setBlockId(replacementId);
            rewritten++;
        }
        return rewritten;
    }
}