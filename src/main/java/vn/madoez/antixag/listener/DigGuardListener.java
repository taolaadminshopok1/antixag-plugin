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
import com.comphenix.protocol.wrappers.EnumWrappers;

import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.Player;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Protects against Block-Break / Start-Abort Dig packet spam exploits
 * (Nuker, PacketMine, OreProbe) without interfering with legitimate fast
 * mining (Efficiency V + Haste II).
 *
 * <p>Legitimate fast miners complete block breaks ({@link #recordValidBreak}),
 * resetting probe debt. Hacked clients spamming {@code START_DESTROY_BLOCK} /
 * {@code ABORT_DESTROY_BLOCK} across buried blocks or outside survival reach
 * without completing breaks are rate-limited from triggering reveals or decoy
 * clearing.</p>
 */
public final class DigGuardListener extends PacketAdapter {

    /** Conservative squared distance from eye position (~7.5 blocks includes sprint/latency). */
    private static final double MAX_VALID_REACH_SQUARED = 7.5 * 7.5;
    /** Extreme invalid reach packet cutoff (>12 blocks cannot be legitimate lag). */
    private static final double EXTREME_REACH_SQUARED = 12.0 * 12.0;

    private final AntiXagPlugin plugin;
    private final Map<UUID, DigTracker> trackers = new ConcurrentHashMap<>();

    public DigGuardListener(AntiXagPlugin plugin) {
        super(plugin, ListenerPriority.LOWEST, PacketType.Play.Client.BLOCK_DIG);
        this.plugin = plugin;
    }

    @Override
    public void onPacketReceiving(PacketEvent event) {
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
        GameMode mode = player.getGameMode();
        if (mode == GameMode.CREATIVE || mode == GameMode.SPECTATOR) {
            return;
        }
        WorldSettings settings = plugin.config().settingsFor(player.getWorld());
        if (settings == null || !settings.enabled()) {
            return;
        }

        PacketContainer packet = event.getPacket();
        EnumWrappers.PlayerDigType digType;
        BlockPosition pos;
        try {
            digType = packet.getPlayerDigTypes().readSafely(0);
            pos = packet.getBlockPositionModifier().readSafely(0);
        } catch (RuntimeException exception) {
            return;
        }
        if (digType == null || pos == null) {
            return;
        }
        if (digType != EnumWrappers.PlayerDigType.START_DESTROY_BLOCK
                && digType != EnumWrappers.PlayerDigType.ABORT_DESTROY_BLOCK
                && digType != EnumWrappers.PlayerDigType.STOP_DESTROY_BLOCK) {
            return;
        }

        Location loc = player.getLocation();
        double dx = (pos.getX() + 0.5) - loc.getX();
        double dy = (pos.getY() + 0.5) - (loc.getY() + 1.62);
        double dz = (pos.getZ() + 0.5) - loc.getZ();
        double distSq = dx * dx + dy * dy + dz * dz;

        DigTracker tracker = trackers.computeIfAbsent(player.getUniqueId(), id -> new DigTracker());
        long now = System.currentTimeMillis();

        if (distSq > MAX_VALID_REACH_SQUARED) {
            tracker.suppressUntil(now + 2000L);
            if (distSq > EXTREME_REACH_SQUARED) {
                event.setCancelled(true);
                if (plugin.config().debug()) {
                    plugin.debug("Blocked extreme-reach dig packet from " + player.getName()
                            + " at " + pos.getX() + "/" + pos.getY() + "/" + pos.getZ());
                }
            }
            return;
        }

        if (!plugin.config().antiDigSpam()) {
            return;
        }

        int threshold = plugin.config().maxDigProbesPerSecond();
        if (digType == EnumWrappers.PlayerDigType.START_DESTROY_BLOCK
                || digType == EnumWrappers.PlayerDigType.ABORT_DESTROY_BLOCK) {
            int score = tracker.recordProbe(now, pos.getX(), pos.getY(), pos.getZ());
            if (score > threshold) {
                tracker.suppressUntil(now + 1500L);
                if (score > threshold * 2 && digType == EnumWrappers.PlayerDigType.ABORT_DESTROY_BLOCK) {
                    event.setCancelled(true);
                }
                if (plugin.config().debug() && score == threshold + 1) {
                    plugin.debug("Suppressed dig-probe reveals for " + player.getName()
                            + " (probes/s=" + score + ")");
                }
            }
        }
    }

    /**
     * Records a legitimate completed block break, rewarding probe budget so
     * Efficiency V + Haste II instant-mining never gets flagged.
     */
    public void recordValidBreak(UUID playerId) {
        if (playerId == null) {
            return;
        }
        DigTracker tracker = trackers.get(playerId);
        if (tracker != null) {
            tracker.recordBreak();
        }
    }

    /**
     * Returns {@code true} if the player recently triggered dig-spam or
     * out-of-reach suppression.
     */
    public boolean isRevealSuppressed(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        DigTracker tracker = trackers.get(playerId);
        return tracker != null && tracker.isSuppressed(System.currentTimeMillis());
    }

    public void clearPlayer(UUID playerId) {
        if (playerId != null) {
            trackers.remove(playerId);
        }
    }

    public void clearAll() {
        trackers.clear();
    }

    private static final class DigTracker {
        private volatile long windowStartMs;
        private volatile long suppressedUntilMs;
        private final AtomicInteger probeCount = new AtomicInteger();
        private volatile long lastPosKey = Long.MIN_VALUE;

        int recordProbe(long now, int x, int y, int z) {
            long start = windowStartMs;
            if (now - start >= 1000L) {
                windowStartMs = now;
                probeCount.set(1);
                lastPosKey = pack(x, y, z);
                return 1;
            }
            long posKey = pack(x, y, z);
            if (posKey == lastPosKey) {
                return probeCount.get();
            }
            lastPosKey = posKey;
            return probeCount.incrementAndGet();
        }

        void recordBreak() {
            int current = probeCount.get();
            if (current > 0) {
                probeCount.updateAndGet(v -> Math.max(0, v - 2));
            }
        }

        void suppressUntil(long untilMs) {
            if (untilMs > suppressedUntilMs) {
                suppressedUntilMs = untilMs;
            }
        }

        boolean isSuppressed(long now) {
            return now < suppressedUntilMs;
        }

        private static long pack(int x, int y, int z) {
            return ((long) (x & 0x3FFFFFF) << 38)
                    | ((long) (z & 0x3FFFFFF) << 12)
                    | ((y + 2048) & 0xFFFL);
        }
    }
}
