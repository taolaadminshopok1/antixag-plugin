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
package vn.madoez.antixag.engine;

import vn.madoez.antixag.config.WorldSettings;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Adaptive MSPT throttle protecting server tick times during heavy chunk bursts.
 *
 * <p>When server MSPT reaches or exceeds the configured threshold (default
 * {@code 42.0ms}), AntiXag automatically steps {@link WorldSettings.EngineMode#DECOY}
 * down to {@link WorldSettings.EngineMode#HIDE} so real ores stay fully concealed
 * without decoy injection CPU overhead. Once MSPT stabilizes at or below the
 * recovery threshold for {@code recoverySamples} consecutive samples, {@code DECOY}
 * mode is restored automatically.</p>
 */
public final class MsptThrottle {

    private volatile boolean enabled;
    private volatile double thresholdMs;
    private volatile double recoverMs;
    private volatile int recoverySamples;

    private volatile boolean throttled;
    private volatile double lastMspt;
    private int stableRecoveryStreak;
    private final AtomicLong throttleTransitions = new AtomicLong();

    public MsptThrottle(boolean enabled, double thresholdMs, double recoverMs, int recoverySamples) {
        configure(enabled, thresholdMs, recoverMs, recoverySamples);
    }

    public synchronized void configure(boolean enabled,
                                       double thresholdMs,
                                       double recoverMs,
                                       int recoverySamples) {
        this.enabled = enabled;
        this.thresholdMs = Math.max(10.0, thresholdMs);
        this.recoverMs = Math.max(5.0, Math.min(this.thresholdMs - 1.0, recoverMs));
        this.recoverySamples = Math.max(1, recoverySamples);
        if (!enabled) {
            this.throttled = false;
            this.stableRecoveryStreak = 0;
        }
    }

    /**
     * Feeds a new server MSPT observation (milliseconds per tick).
     *
     * @param mspt observed average tick time in milliseconds
     * @return {@code true} if the throttle state transitioned on this sample
     */
    public synchronized boolean sample(double mspt) {
        if (Double.isNaN(mspt) || Double.isInfinite(mspt) || mspt < 0.0) {
            return false;
        }
        this.lastMspt = mspt;
        if (!enabled) {
            if (throttled) {
                throttled = false;
                stableRecoveryStreak = 0;
                return true;
            }
            return false;
        }

        if (!throttled) {
            if (mspt >= thresholdMs) {
                throttled = true;
                stableRecoveryStreak = 0;
                throttleTransitions.incrementAndGet();
                return true;
            }
            return false;
        }

        if (mspt <= recoverMs) {
            stableRecoveryStreak++;
            if (stableRecoveryStreak >= recoverySamples) {
                throttled = false;
                stableRecoveryStreak = 0;
                return true;
            }
        } else {
            stableRecoveryStreak = 0;
        }
        return false;
    }

    /**
     * Resolves the active engine mode for a world given its configured mode.
     * Steps {@code DECOY -> HIDE} while throttled; leaves {@code HIDE} and
     * {@code OFF} unchanged.
     */
    public WorldSettings.EngineMode effectiveMode(WorldSettings.EngineMode configured) {
        if (configured == null) {
            return WorldSettings.EngineMode.OFF;
        }
        if (configured == WorldSettings.EngineMode.DECOY && enabled && throttled) {
            return WorldSettings.EngineMode.HIDE;
        }
        return configured;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public boolean isThrottled() {
        return enabled && throttled;
    }

    public double thresholdMs() {
        return thresholdMs;
    }

    public double recoverMs() {
        return recoverMs;
    }

    public int recoverySamples() {
        return recoverySamples;
    }

    public double lastMspt() {
        return lastMspt;
    }

    public long throttleTransitions() {
        return throttleTransitions.get();
    }

    public String statusLabel() {
        if (!enabled) {
            return "DISABLED";
        }
        return throttled ? "THROTTLED (DECOY->HIDE)" : "NORMAL";
    }
}
