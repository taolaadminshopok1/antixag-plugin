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
package vn.madoez.antixag.protocol;

import org.bukkit.Bukkit;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Detects the running Minecraft server version and resolves the matching chunk
 * packet wire format.
 *
 * <p>Supports Minecraft Java Edition from 1.20.2 through 1.21.11 and the 26.x
 * versioning scheme without relying on Paper-only APIs.</p>
 */
public final class ServerVersion implements Comparable<ServerVersion> {

    private static final Pattern VERSION_PATTERN = Pattern.compile("(\\d+)\\.(\\d+)(?:\\.(\\d+))?");

    public static final ServerVersion V1_20_2 = new ServerVersion(1, 20, 2);
    public static final ServerVersion V1_21_5 = new ServerVersion(1, 21, 5);
    public static final ServerVersion V26_1 = new ServerVersion(26, 1, 0);

    private final int major;
    private final int minor;
    private final int patch;

    public ServerVersion(int major, int minor, int patch) {
        this.major = major;
        this.minor = minor;
        this.patch = patch;
    }

    /**
     * Detects the version of the currently running Bukkit/Spigot/Paper server.
     *
     * @return the detected version, or {@link #V1_20_2} when no version is available
     */
    public static ServerVersion detect() {
        if (Bukkit.getServer() == null) {
            return V1_20_2;
        }
        ServerVersion parsed = parse(Bukkit.getBukkitVersion());
        if (parsed != null) {
            return parsed;
        }
        parsed = parse(Bukkit.getVersion());
        return parsed != null ? parsed : V1_20_2;
    }

    /**
     * Parses a version string such as {@code "1.21.5-R0.1-SNAPSHOT"} or
     * {@code "git-Paper-100 (MC: 26.2)"}.
     *
     * @param raw the version string
     * @return the parsed version, or {@code null} when none matched
     */
    public static ServerVersion parse(String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        // Prefer an explicit "(MC: ...)" segment when present.
        int mcIdx = raw.indexOf("MC:");
        String target = mcIdx >= 0 ? raw.substring(mcIdx + 3) : raw;
        Matcher matcher = VERSION_PATTERN.matcher(target);
        if (!matcher.find() && mcIdx >= 0) {
            matcher = VERSION_PATTERN.matcher(raw);
            if (!matcher.find()) {
                return null;
            }
        } else if (mcIdx < 0 && !matcher.find(0)) {
            return null;
        }
        try {
            int major = Integer.parseInt(matcher.group(1));
            int minor = Integer.parseInt(matcher.group(2));
            int patch = matcher.group(3) != null ? Integer.parseInt(matcher.group(3)) : 0;
            return new ServerVersion(major, minor, patch);
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    public int major() {
        return major;
    }

    public int minor() {
        return minor;
    }

    public int patch() {
        return patch;
    }

    public boolean isAtLeast(ServerVersion other) {
        return compareTo(other) >= 0;
    }

    /**
     * Returns the chunk section wire format for this Minecraft version.
     *
     * @return the matching wire format
     */
    public ChunkWireFormat wireFormat() {
        boolean hasPrefix = !isAtLeast(V1_21_5);
        boolean hasFluidCount = isAtLeast(V26_1);
        return new ChunkWireFormat(hasPrefix, hasFluidCount);
    }

    @Override
    public int compareTo(ServerVersion other) {
        if (this.major != other.major) {
            return Integer.compare(this.major, other.major);
        }
        if (this.minor != other.minor) {
            return Integer.compare(this.minor, other.minor);
        }
        return Integer.compare(this.patch, other.patch);
    }

    @Override
    public String toString() {
        return patch == 0 && major >= 26
                ? major + "." + minor
                : major + "." + minor + "." + patch;
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof ServerVersion)) {
            return false;
        }
        ServerVersion other = (ServerVersion) obj;
        return major == other.major && minor == other.minor && patch == other.patch;
    }

    @Override
    public int hashCode() {
        return (major * 31 + minor) * 31 + patch;
    }

    /**
     * Wire format characteristics of a chunk section buffer.
     */
    public static final class ChunkWireFormat {

        /** Minecraft 1.20.2 through 1.21.4. */
        public static final ChunkWireFormat V1_20_2 = new ChunkWireFormat(true, false);

        /** Minecraft 1.21.5 through 1.21.11 (fixed-size long arrays, no length prefix). */
        public static final ChunkWireFormat V1_21_5 = new ChunkWireFormat(false, false);

        /** Minecraft 26.1+ (fixed-size long arrays + per-section fluidCount short). */
        public static final ChunkWireFormat V26_1 = new ChunkWireFormat(false, true);

        private final boolean longArrayLengthPrefix;
        private final boolean fluidCount;

        public ChunkWireFormat(boolean longArrayLengthPrefix, boolean fluidCount) {
            this.longArrayLengthPrefix = longArrayLengthPrefix;
            this.fluidCount = fluidCount;
        }

        public boolean hasLongArrayLengthPrefix() {
            return longArrayLengthPrefix;
        }

        public boolean hasFluidCount() {
            return fluidCount;
        }

        public String describe() {
            if (fluidCount) {
                return "26.1+ (fluidCount, fixed-longs)";
            }
            if (!longArrayLengthPrefix) {
                return "1.21.5+ (fixed-longs)";
            }
            return "1.20.2-1.21.4 (prefixed-longs)";
        }
    }
}
