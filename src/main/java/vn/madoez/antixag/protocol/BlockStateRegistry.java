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

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.github.retrooper.packetevents.protocol.world.states.type.StateType;
import com.github.retrooper.packetevents.protocol.world.states.type.StateTypes;
import com.github.retrooper.packetevents.protocol.world.states.type.StateValue;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;

import org.bukkit.Material;
import org.bukkit.block.data.BlockData;

import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe, Zero-GC registry mapping Minecraft global block state IDs to
 * precomputed immutable primitive lookup arrays using PacketEvents 2.x
 * {@link StateTypes} and {@link WrappedBlockState} (zero NMS reflection and
 * zero ProtocolLib usage).
 *
 * <p>On startup, precomputes dense primitive arrays ({@code boolean[] isOccludingSolid},
 * {@code byte[] flagTable}, {@code Material[] materialTable}, and per-material
 * default state IDs) so Netty hot paths perform strictly O(1) array lookups
 * without heap allocations or Bukkit world/block calls.</p>
 */
public final class BlockStateRegistry {

    /** Bit 0: block exposes adjacent ores (air, liquids, glass, stairs, slabs, grates, spawners, etc.). */
    public static final int FLAG_TRANSPARENT = 1;
    /** Bit 1: Overworld stone host rock (STONE, ANDESITE, DIORITE, GRANITE). */
    public static final int FLAG_OVERWORLD_STONE = 1 << 1;
    /** Bit 2: Deepslate host rock (DEEPSLATE). */
    public static final int FLAG_DEEPSLATE_HOST = 1 << 2;
    /** Bit 3: Tuff host rock (TUFF). */
    public static final int FLAG_TUFF_HOST = 1 << 3;
    /** Bit 4: Nether stone host rock (NETHERRACK, BASALT, BLACKSTONE). */
    public static final int FLAG_NETHER_HOST = 1 << 4;
    /** Bit 5: End stone host rock (END_STONE). */
    public static final int FLAG_END_HOST = 1 << 5;

    private static final int ANY_HOST_MASK = FLAG_OVERWORLD_STONE | FLAG_DEEPSLATE_HOST
            | FLAG_TUFF_HOST | FLAG_NETHER_HOST | FLAG_END_HOST;

    private static final int MAX_STATE_SCAN = 65536;
    private static final int STOP_AFTER_CONSECUTIVE_MISSES = 256;

    private final ClientVersion clientVersion;
    private final int registrySize;
    private final boolean inMemoryOnly;

    /** Dense O(1) primitive tables indexed directly by global block state ID. */
    private final Material[] materialTable;
    private final boolean[] occludingSolidTable;
    private final byte[] flagTable;
    private final int[] defaultIdByMaterial;

    private final Map<Material, Integer> idCache = new ConcurrentHashMap<>(512);
    private final Map<Integer, Material> materialCache = new ConcurrentHashMap<>(2048);

    private BlockStateRegistry(ClientVersion clientVersion,
                               int registrySize,
                               boolean inMemoryOnly,
                               Material[] materialTable,
                               boolean[] occludingSolidTable,
                               byte[] flagTable,
                               int[] defaultIdByMaterial) {
        this.clientVersion = clientVersion;
        this.registrySize = registrySize;
        this.inMemoryOnly = inMemoryOnly;
        this.materialTable = materialTable;
        this.occludingSolidTable = occludingSolidTable;
        this.flagTable = flagTable;
        this.defaultIdByMaterial = defaultIdByMaterial;
    }

    /**
     * Creates a precomputed state registry from the running PacketEvents 2.x
     * protocol mappings for the active server version (1.21.x / 1.21.11 / 26.x).
     *
     * @param lifecycle verified external PacketEvents lifecycle guard
     * @throws IllegalStateException if PacketEvents is not initialized
     */
    public static BlockStateRegistry create(PacketEventsLifecycle lifecycle) {
        if (lifecycle == null || !lifecycle.isReady()) {
            throw new IllegalStateException("PacketEvents is not initialized");
        }
        return createFromPacketEvents(lifecycle.serverClientVersion());
    }

    /**
     * Creates a registry directly from PacketEvents {@link WrappedBlockState}
     * mappings for the specified {@link ClientVersion}. Requires PacketEvents
     * to be initialized.
     */
    public static BlockStateRegistry createFromPacketEvents(ClientVersion version) {
        if (PacketEvents.getAPI() == null || !PacketEvents.getAPI().isInitialized()) {
            throw new IllegalStateException("PacketEvents API is not initialized");
        }
        ClientVersion targetVersion = version != null ? version : ClientVersion.V_1_21_11;

        int maxValidId = 0;
        int misses = 0;
        for (int id = 0; id < MAX_STATE_SCAN; id++) {
            WrappedBlockState state = WrappedBlockState.getByGlobalId(targetVersion, id, false);
            if (state != null && state.getGlobalId() == id) {
                maxValidId = id;
                misses = 0;
            } else {
                misses++;
                if (id > 0 && misses >= STOP_AFTER_CONSECUTIVE_MISSES) {
                    break;
                }
            }
        }

        int tableSize = maxValidId + 1;
        Material[] matTable = new Material[tableSize];
        boolean[] occludingTable = new boolean[tableSize];
        byte[] flags = new byte[tableSize];
        int[] defaultIds = new int[Material.values().length];
        Arrays.fill(defaultIds, -1);

        BlockStateRegistry reg = new BlockStateRegistry(
                targetVersion, tableSize, false, matTable, occludingTable, flags, defaultIds);

        for (int id = 0; id < tableSize; id++) {
            WrappedBlockState state = WrappedBlockState.getByGlobalId(targetVersion, id, false);
            if (state == null || state.getGlobalId() != id) {
                flags[id] = FLAG_TRANSPARENT;
                occludingTable[id] = false;
                continue;
            }
            StateType type = state.getType();
            Material mat = matchMaterial(type);
            if (mat != null) {
                matTable[id] = mat;
                reg.materialCache.put(id, mat);
                int ord = mat.ordinal();
                if (defaultIds[ord] < 0) {
                    defaultIds[ord] = id;
                    reg.idCache.put(mat, id);
                }
            }
            boolean occluding = isOccludingState(state, type, mat);
            occludingTable[id] = occluding;
            int computed = computeFlags(mat);
            if (!occluding) {
                computed |= FLAG_TRANSPARENT;
            } else {
                computed &= ~FLAG_TRANSPARENT;
            }
            flags[id] = (byte) computed;
        }

        // Resolve exact canonical default state ID for every block material via StateTypes.
        for (Material mat : Material.values()) {
            if (!mat.isBlock()) {
                continue;
            }
            StateType st = StateTypes.getByName(mat.name().toLowerCase(Locale.ROOT));
            if (st == null) {
                continue;
            }
            WrappedBlockState def = WrappedBlockState.getDefaultState(targetVersion, st, false);
            if (def != null) {
                int gid = def.getGlobalId();
                if (gid >= 0 && gid < tableSize) {
                    defaultIds[mat.ordinal()] = gid;
                    reg.idCache.put(mat, gid);
                }
            }
        }

        return reg;
    }

    /**
     * Creates an in-memory registry for unit testing without a running server.
     */
    public static BlockStateRegistry inMemory(Map<Material, Integer> mapping) {
        int maxId = 0;
        for (int id : mapping.values()) {
            maxId = Math.max(maxId, id);
        }
        int tableLen = Math.max(mapping.size(), maxId + 1);
        Material[] matTable = new Material[tableLen];
        boolean[] occluding = new boolean[tableLen];
        byte[] flags = new byte[tableLen];
        int[] defaultIds = new int[Material.values().length];
        Arrays.fill(defaultIds, -1);

        BlockStateRegistry reg = new BlockStateRegistry(
                ClientVersion.V_1_21_11, tableLen, true, matTable, occluding, flags, defaultIds);
        for (Map.Entry<Material, Integer> entry : mapping.entrySet()) {
            int id = entry.getValue();
            Material mat = entry.getKey();
            reg.idCache.put(mat, id);
            reg.materialCache.put(id, mat);
            defaultIds[mat.ordinal()] = id;
            if (id >= 0 && id < tableLen) {
                matTable[id] = mat;
                int f = computeFlags(mat);
                flags[id] = (byte) f;
                occluding[id] = (f & FLAG_TRANSPARENT) == 0;
            }
        }
        return reg;
    }

    /**
     * Creates an in-memory registry mapping multiple numeric block state IDs to
     * shared Bukkit {@link Material}s (for testing non-default block state
     * variants such as {@code redstone_ore[lit=true]} or rotated chests).
     */
    public static BlockStateRegistry inMemoryStates(Map<Integer, Material> states,
                                                    Map<Material, Integer> defaultIdsMap) {
        int maxId = 0;
        for (int id : states.keySet()) {
            maxId = Math.max(maxId, id);
        }
        for (int id : defaultIdsMap.values()) {
            maxId = Math.max(maxId, id);
        }
        int tableLen = Math.max(states.size(), maxId + 1);
        Material[] matTable = new Material[tableLen];
        boolean[] occluding = new boolean[tableLen];
        byte[] flags = new byte[tableLen];
        int[] defaultIds = new int[Material.values().length];
        Arrays.fill(defaultIds, -1);

        BlockStateRegistry reg = new BlockStateRegistry(
                ClientVersion.V_1_21_11, tableLen, true, matTable, occluding, flags, defaultIds);
        for (Map.Entry<Integer, Material> entry : states.entrySet()) {
            int id = entry.getKey();
            Material mat = entry.getValue();
            reg.materialCache.put(id, mat);
            reg.idCache.putIfAbsent(mat, id);
            if (defaultIds[mat.ordinal()] < 0) {
                defaultIds[mat.ordinal()] = id;
            }
            if (id >= 0 && id < tableLen) {
                matTable[id] = mat;
                int f = computeFlags(mat);
                flags[id] = (byte) f;
                occluding[id] = (f & FLAG_TRANSPARENT) == 0;
            }
        }
        for (Map.Entry<Material, Integer> entry : defaultIdsMap.entrySet()) {
            reg.idCache.put(entry.getKey(), entry.getValue());
            defaultIds[entry.getKey().ordinal()] = entry.getValue();
        }
        return reg;
    }

    private static Material matchMaterial(StateType type) {
        if (type == null || type.getName() == null) {
            return null;
        }
        String raw = type.getName();
        int colon = raw.indexOf(':');
        String key = colon >= 0 ? raw.substring(colon + 1) : raw;
        return Material.matchMaterial(key.toUpperCase(Locale.ROOT));
    }

    private static boolean isOccludingState(WrappedBlockState state, StateType type, Material mat) {
        if (state == null || type == null || type.isAir() || state.isFluid()) {
            return false;
        }
        if (state.hasProperty(StateValue.WATERLOGGED) && state.isWaterlogged()) {
            return false;
        }
        if (mat != null) {
            return !isTransparentMaterial(mat);
        }
        return type.isSolid() && type.isBlocking() && !type.exceedsCube();
    }

    /**
     * Computes preclassified property bitflags for a {@link Material}.
     */
    public static int computeFlags(Material material) {
        if (material == null) {
            return FLAG_TRANSPARENT;
        }
        int flags = 0;
        if (isTransparentMaterial(material)) {
            flags |= FLAG_TRANSPARENT;
        }
        switch (material) {
            case STONE, ANDESITE, DIORITE, GRANITE -> flags |= FLAG_OVERWORLD_STONE;
            case DEEPSLATE -> flags |= FLAG_DEEPSLATE_HOST;
            case TUFF -> flags |= FLAG_TUFF_HOST;
            case NETHERRACK, BASALT, BLACKSTONE -> flags |= FLAG_NETHER_HOST;
            case END_STONE -> flags |= FLAG_END_HOST;
            default -> {
                // Keep transparent/non-host bit only.
            }
        }
        return flags;
    }

    /**
     * Checks whether {@code material} is an air variant without triggering
     * Paper {@code Registry} lookups.
     */
    public static boolean isAirMaterial(Material material) {
        return material == null
                || material == Material.AIR
                || material == Material.CAVE_AIR
                || material == Material.VOID_AIR;
    }

    /**
     * Checks whether {@code material} represents a placeable block. Uses
     * Paper's {@link Material#isBlock()} on a live server and falls back safely
     * when running headless unit tests without {@code RegistryAccess}.
     */
    public static boolean isBlockMaterial(Material material) {
        if (material == null) {
            return false;
        }
        if (org.bukkit.Bukkit.getServer() != null) {
            return material.isBlock();
        }
        String name = material.name();
        return !name.startsWith("LEGACY_")
                && !name.endsWith("_INGOT")
                && !name.endsWith("_NUGGET")
                && !name.endsWith("_PICKAXE")
                && !name.endsWith("_AXE")
                && !name.endsWith("_SHOVEL")
                && !name.endsWith("_HOE")
                && !name.endsWith("_SWORD")
                && !name.endsWith("_HELMET")
                && !name.endsWith("_CHESTPLATE")
                && !name.endsWith("_LEGGINGS")
                && !name.endsWith("_BOOTS")
                && !name.endsWith("_SPAWN_EGG")
                && !name.endsWith("_BUCKET")
                && !name.endsWith("_BOAT")
                && !name.endsWith("_MINECART");
    }

    /**
     * Strictly checks whether {@code material} does NOT form an opaque full
     * occluding cube and therefore exposes adjacent ores/blocks.
     *
     * <p>Returns {@code true} for air, liquids, glass/tinted glass, slabs,
     * stairs, doors, trapdoors, fences, walls, leaves, sculk veins, glow
     * lichen, copper grates, spawners, trial spawners, vaults, chests,
     * shulker boxes, slime/honey blocks, barriers, ice, frosted ice, powder
     * snow, mangrove roots, and any non-occluding block.</p>
     */
    public static boolean isTransparentMaterial(Material material) {
        if (isAirMaterial(material) || material == Material.WATER || material == Material.LAVA) {
            return true;
        }
        if (org.bukkit.Bukkit.getServer() != null && !material.isOccluding()) {
            return true;
        }
        String name = material.name();
        return "SPAWNER".equals(name)
                || "TRIAL_SPAWNER".equals(name)
                || "VAULT".equals(name)
                || "MANGROVE_ROOTS".equals(name)
                || "SLIME_BLOCK".equals(name)
                || "HONEY_BLOCK".equals(name)
                || "BARRIER".equals(name)
                || "FROSTED_ICE".equals(name)
                || "POWDER_SNOW".equals(name)
                || "TINTED_GLASS".equals(name)
                || "GLASS".equals(name)
                || "ICE".equals(name)
                || "CHEST".equals(name)
                || "TRAPPED_CHEST".equals(name)
                || "ENDER_CHEST".equals(name)
                || "SHULKER_BOX".equals(name)
                || "GLOW_LICHEN".equals(name)
                || "SCULK_VEIN".equals(name)
                || "BEACON".equals(name)
                || "HOPPER".equals(name)
                || "CAULDRON".equals(name)
                || "LIGHT".equals(name)
                || "POINTED_DRIPSTONE".equals(name)
                || "AMETHYST_CLUSTER".equals(name)
                || name.endsWith("_GRATE")
                || name.endsWith("_GLASS")
                || name.endsWith("_GLASS_PANE")
                || name.endsWith("_SHULKER_BOX")
                || name.endsWith("_STAIRS")
                || name.endsWith("_SLAB")
                || name.endsWith("_WALL")
                || name.endsWith("_FENCE")
                || name.endsWith("_FENCE_GATE")
                || name.endsWith("_DOOR")
                || name.endsWith("_TRAPDOOR")
                || name.endsWith("_LEAVES")
                || name.endsWith("_TORCH")
                || name.endsWith("_LANTERN")
                || name.endsWith("_SIGN")
                || name.endsWith("_CARPET")
                || name.endsWith("_BUTTON")
                || name.endsWith("_PRESSURE_PLATE")
                || name.endsWith("_RAIL")
                || name.endsWith("_BUD");
    }

    /**
     * Returns the immutable dense {@code boolean[]} array where {@code true}
     * indicates a strictly opaque full-cube occluding solid block state.
     */
    public boolean[] occludingSolidTable() {
        return occludingSolidTable;
    }

    /**
     * Returns {@code true} iff the given global block state ID is a strictly
     * opaque full-cube occluding solid in O(1) with zero heap allocations.
     */
    public boolean isOccludingSolidId(int id) {
        return id >= 0 && id < occludingSolidTable.length && occludingSolidTable[id];
    }

    /**
     * Returns whether a global block state ID exposes adjacent blocks in O(1)
     * with zero heap allocations.
     */
    public boolean isTransparentId(int id) {
        if (id < 0) {
            return true;
        }
        if (id < occludingSolidTable.length) {
            return !occludingSolidTable[id];
        }
        return isTransparentMaterial(materialOf(id));
    }

    /**
     * Returns precomputed property bitflags for a global block state ID in O(1).
     */
    public int flagsOfId(int id) {
        if (id < 0) {
            return FLAG_TRANSPARENT;
        }
        byte[] table = this.flagTable;
        if (id < table.length) {
            return table[id] & 0xFF;
        }
        return computeFlags(materialOf(id));
    }

    /**
     * Returns whether the block state ID can act as a natural host rock for
     * decoy ores.
     */
    public boolean isHostId(int id) {
        return (flagsOfId(id) & ANY_HOST_MASK) != 0;
    }

    /**
     * Builds a compact bitset covering every block state ID belonging to any
     * material in {@code hiddenMaterials}.
     */
    public long[] buildHiddenStateMask(Set<Material> hiddenMaterials) {
        if (hiddenMaterials == null || hiddenMaterials.isEmpty()) {
            return new long[0];
        }
        int len = Math.max(materialTable.length, registrySize);
        if (len <= 0) {
            return new long[0];
        }
        long[] mask = new long[(len + 63) >>> 6];
        for (int id = 0; id < materialTable.length; id++) {
            Material mat = materialTable[id];
            if (mat != null && hiddenMaterials.contains(mat)) {
                mask[id >>> 6] |= (1L << (id & 63));
            }
        }
        for (Material mat : hiddenMaterials) {
            int defaultId = idOf(mat);
            if (defaultId >= 0 && (defaultId >>> 6) < mask.length) {
                mask[defaultId >>> 6] |= (1L << (defaultId & 63));
            }
        }
        return mask;
    }

    public static boolean matchesMask(long[] mask, int id) {
        if (mask == null || id < 0) {
            return false;
        }
        int word = id >>> 6;
        return word < mask.length && (mask[word] & (1L << (id & 63))) != 0L;
    }

    /**
     * Returns the global block state ID of the default state of a material in O(1).
     */
    public int idOf(Material material) {
        if (material == null) {
            return -1;
        }
        int ord = material.ordinal();
        if (ord >= 0 && ord < defaultIdByMaterial.length) {
            int fast = defaultIdByMaterial[ord];
            if (fast >= 0) {
                return fast;
            }
        }
        Integer cached = idCache.get(material);
        if (cached != null) {
            return cached;
        }
        if (inMemoryOnly) {
            return -1;
        }
        StateType st = StateTypes.getByName(material.name().toLowerCase(Locale.ROOT));
        if (st == null) {
            return -1;
        }
        WrappedBlockState state = WrappedBlockState.getDefaultState(clientVersion, st, false);
        if (state == null) {
            return -1;
        }
        int id = state.getGlobalId();
        idCache.put(material, id);
        if (ord >= 0 && ord < defaultIdByMaterial.length) {
            defaultIdByMaterial[ord] = id;
        }
        return id;
    }

    /**
     * Resolves the exact global block state ID for a live Bukkit {@link BlockData}
     * (preserving facing, waterlogged, lit, slab half, etc.). Main-thread safe.
     */
    public int idOf(BlockData blockData) {
        if (blockData == null) {
            return -1;
        }
        if (!inMemoryOnly && PacketEvents.getAPI() != null && PacketEvents.getAPI().isInitialized()) {
            try {
                WrappedBlockState wrapped = SpigotConversionUtil.fromBukkitBlockData(blockData);
                if (wrapped != null) {
                    return wrapped.getGlobalId();
                }
            } catch (Throwable ignored) {
                // Fall back to default state ID for the material.
            }
        }
        return idOf(blockData.getMaterial());
    }

    /**
     * Returns the material that belongs to a global block state ID in O(1).
     */
    public Material materialOf(int id) {
        if (id < 0) {
            return null;
        }
        Material[] table = this.materialTable;
        if (id < table.length) {
            Material entry = table[id];
            if (entry != null) {
                return entry;
            }
        }
        return materialCache.get(id);
    }

    public Material[] materialTable() {
        return materialTable;
    }

    public int registrySize() {
        return registrySize;
    }

    public ClientVersion clientVersion() {
        return clientVersion;
    }

    /**
     * Returns the number of bits required to address a single entry of the
     * global block state registry (minimum 15 for modern MC).
     */
    public int globalBits() {
        if (registrySize <= 0) {
            return 15;
        }
        return ceilLog2(registrySize);
    }

    public static int ceilLog2(int value) {
        if (value <= 1) {
            return 1;
        }
        return 32 - Integer.numberOfLeadingZeros(value - 1);
    }
}
