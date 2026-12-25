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
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.DiggingAction;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerDigging;

import org.bukkit.GameMode;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * PacketEvents 2.x {@code PLAYER_DIGGING} guard protecting against Nuker,
 * PacketMine, and Start/Abort Dig-probe exploits on Netty I/O threads with
 * ZERO Bukkit {@code World}/{@code Player} API calls.
 */
public final class DigGuardListener extends PacketListenerAbstract {

    /** Conservative squared distance from eye position (~7.5 blocks includes sprint/latency). */
    private static final double MAX_VALID_REACH_SQUARED = 7.5 * 7.5;
    /** Extreme invalid reach packet cutoff (>12 blocks cannot be legitimate lag). */
    private static final double EXTREME_REACH_SQUARED = 12.0 * 12.0;

    private final AntiXagPlugin plugin;
    private final Map<UUID, DigTracker> trackers = new ConcurrentHashMap<>();

    public DigGuardListener(AntiXagPlugin plugin) {
        super(PacketListenerPriority.LOWEST);
        this.plugin = plugin;
    }

    @Override
    public void onPacketReceive(PacketReceiveEvent event) {
        if (event.isCancelled() || event.getPacketType() != PacketType.Play.Client.PLAYER_DIGGING) {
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
        if (ctx.gameMode() == GameMode.CREATIVE || ctx.gameMode() == GameMode.SPECTATOR) {
            return;
        }
        WorldSettings settings = plugin.config().settingsForWorldName(ctx.worldName());
        if (settings == null || !settings.enabled()) {
            return;
        }

        WrapperPlayClientPlayerDigging wrapper = new WrapperPlayClientPlayerDigging(event);
        DiggingAction action = wrapper.getAction();
        Vector3i pos = wrapper.getBlockPosition();
        if (action == null || pos == null) {
            return;
        }
        if (action != DiggingAction.START_DIGGING
                && action != DiggingAction.CANCELLED_DIGGING
                && action != DiggingAction.FINISHED_DIGGING) {
            return;
        }

        double dx = (pos.getX() + 0.5) - ctx.x();
        double dy = (pos.getY() + 0.5) - (ctx.y() + 1.62);
        double dz = (pos.getZ() + 0.5) - ctx.z();
        double distSq = dx * dx + dy * dy + dz * dz;

        DigTracker tracker = trackers.computeIfAbsent(playerId, id -> new DigTracker());
        long now = System.currentTimeMillis();

        if (distSq > MAX_VALID_REACH_SQUARED) {
            tracker.suppressUntil(now + 2000L);
            if (distSq > EXTREME_REACH_SQUARED) {
                event.setCancelled(true);
                if (plugin.config().debug()) {
                    plugin.debug("Blocked extreme-reach dig packet from " + ctx.name()
                            + " at " + pos.getX() + "/" + pos.getY() + "/" + pos.getZ());
                }
            }
            return;
        }

        if (!plugin.config().antiDigSpam()) {
            return;
        }

        int threshold = plugin.config().maxDigProbesPerSecond();
        if (action == DiggingAction.START_DIGGING || action == DiggingAction.CANCELLED_DIGGING) {
            int score = tracker.recordProbe(now, pos.getX(), pos.getY(), pos.getZ());
            if (score > threshold) {
                tracker.suppressUntil(now + 1500L);
                if (score > threshold * 2 && action == DiggingAction.CANCELLED_DIGGING) {
                    event.setCancelled(true);
                }
                if (plugin.config().debug() && score == threshold + 1) {
                    plugin.debug("Suppressed dig-probe reveals for " + ctx.name()
                            + " (probes/s=" + score + ")");
                }
            }
        }
    }

    /**
     * Records a legitimate completed block break, restoring probe budget so
     * Efficiency V + Haste II instant-mining is never flagged.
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
