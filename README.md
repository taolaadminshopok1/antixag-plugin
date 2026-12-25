<div align="center">

# AntiXag

### Zero-GC PacketEvents 2.x Anti-Xray & Storage-ESP Protection for Paper / Purpur 1.21.11

**By Madoez Vn · BakiCode · Alexander Vn**

[![Paper 1.21.11](https://img.shields.io/badge/Paper%20%2F%20Purpur-1.21.11-0EA5E9?style=for-the-badge&labelColor=0F172A)](https://papermc.io/)
[![Java 21](https://img.shields.io/badge/Java-21-F97316?style=for-the-badge&labelColor=0F172A)](https://adoptium.net/)
[![PacketEvents 2.x](https://img.shields.io/badge/PacketEvents-2.15.1-22C55E?style=for-the-badge&labelColor=0F172A)](https://github.com/retrooper/packetevents)
[![Release](https://img.shields.io/github/v/release/taolaadminshopok1/antixag-plugin?style=for-the-badge&labelColor=0F172A&color=EF4444)](https://github.com/taolaadminshopok1/antixag-plugin/releases)
[![Build](https://img.shields.io/github/actions/workflow/status/taolaadminshopok1/antixag-plugin/release.yml?branch=main&style=for-the-badge&labelColor=0F172A)](https://github.com/taolaadminshopok1/antixag-plugin/actions)
[![License GPLv3](https://img.shields.io/badge/License-GPL--3.0-6366F1?style=for-the-badge&labelColor=0F172A)](LICENSE)

[English](#english) | [Tiếng Việt](#tiếng-việt)

</div>

---

<a id="english"></a>

## Overview (English)

AntiXag is a lightweight, zero-GC Anti-Xray and Storage-ESP protection plugin built natively on **PacketEvents 2.x** for **Paper and Purpur 1.21.11** (compatible across `1.21.x`, Java 21). It runs cleanly alongside `VNIAC` with zero ProtocolLib or NMS reflection dependencies and strictly respects external PacketEvents lifecycle management.

### Key Capabilities

| Area | Implementation Details |
|---|---|
| **PacketEvents 2.x Native Pipeline** | Intercepts `CHUNK_DATA`, `BLOCK_CHANGE`, `MULTI_BLOCK_CHANGE`, `BLOCK_ENTITY_DATA`, `BLOCK_ACTION`, and `PLAYER_DIGGING` directly via PacketEvents 2.x without touching `ProtocolLib` or NMS reflection. Strictly uses external lifecycle guards (`PacketEvents.getAPI() != null && isInitialized()`). |
| **Zero-GC Precomputed Lookup Tables** | Builds immutable per-world primitive arrays (`boolean[] isHiddenTarget`, `boolean[] isOccludingSolid`, `int[] replacementStateId`) at startup from PacketEvents `StateTypes` / global block-state IDs. Netty I/O threads use `PlayerContextCache` and `ChunkBorderCache` with zero Bukkit `World`/`Block`/`Player` calls. |
| **Dual Per-World Engine Modes** | **HIDE (Mode 1):** Hides strictly 6-face occluded ores into dimension-accurate stone (`STONE` at `Y >= 0`, `DEEPSLATE` at `Y < 0`, `NETHERRACK`, `END_STONE`), never hiding blocks touching air, water, lava, glass, slabs, stairs, grates, or light-passing blocks. **DECOY (Mode 2):** Hides real occluded ores and injects deterministic hash-seeded vein clusters (`VeinGrouper`-compatible 6-face geometry) within configured Y-ranges (Overworld `-64..64`, Nether `8..119`) without corrupting skylight or blocklight. **OFF:** Disables protection for a world. |
| **Opt-In Proximity Storage / Base Hiding** | Conceals `CHEST`, `TRAPPED_CHEST`, `BARREL`, all 17 `*SHULKER_BOX` colors, `SPAWNER`, `TRIAL_SPAWNER`, `VAULT`, and `ENDER_CHEST` when occluded or beyond `reveal-radius`, strips concealed `TileEntity` entries from `CHUNK_DATA`, suppresses `BLOCK_ENTITY_DATA`/`BLOCK_ACTION`, and seamlessly reveals with line-of-sight via Paper `Player#sendBlockUpdate`. |
| **Zero-Ghost-Block Reveal Engine** | Dispatches batched `MULTI_BLOCK_CHANGE` / `BLOCK_CHANGE` updates within configurable `update-radius` (`1..2`) on block break (tick-0), explosions (TNT, Creeper, Bed, Wind Charge), pistons, block burn/fade, and right-click block face interaction. |
| **Adaptive MSPT Throttle & Dig-Spam Guard** | Monitors Paper average tick time and automatically steps `DECOY -> HIDE` above `42.0ms`, restoring `DECOY` once stable at or below `36.0ms`. Rate-limits extreme-reach and Start/Abort `PLAYER_DIGGING` probes without affecting Efficiency V + Haste II mining. |

### Requirements

| Requirement | Supported Version |
|---|---|
| Java | Java 21+ |
| Server | Paper / Purpur 1.21.11 (compatible across `1.21.x`) |
| Required Dependency | [PacketEvents](https://github.com/retrooper/packetevents/releases) 2.x (2.15.1+) |
| Soft Dependency | `VNIAC` (optional coexistence) |

### Installation

1. Download `AntiXag-2026.2.1.jar` from [GitHub Releases](https://github.com/taolaadminshopok1/antixag-plugin/releases).
2. Place `AntiXag-2026.2.1.jar` and the standalone `packetevents-spigot` plugin JAR into `plugins/`.
3. Start the server. `plugins/AntiXag/config.yml` and `plugins/AntiXag/messages/{en,vi}.yml` are generated automatically with Overworld (`world`) and Nether (`world_nether`) preconfigured.

### Configuration Summary

```yaml
settings:
  debug: false
  language: en                 # en | vi
  update-radius: 1             # 1 (default) to 2 (strictest anti-ghost)
  bypass-creative: true
  bypass-spectator: true
  anti-dig-spam: true
  max-dig-probes-per-second: 16
  mspt-throttle:
    enabled: true
    threshold-ms: 42.0         # Auto step-down DECOY -> HIDE
    recover-ms: 36.0           # Hysteresis recovery threshold
    recovery-samples: 3

worlds:
  world:
    enabled: true
    mode: DECOY                # HIDE | DECOY | OFF
    min-y: -64
    max-y: 64
    decoy:
      min-y: -64
      max-y: 64
      density: 0.04
      max-cluster-size: 4
    storage-hiding:
      enabled: false           # Opt-in per world
      reveal-radius: 16
      require-line-of-sight: true

  world_nether:
    enabled: true
    mode: DECOY
    min-y: 8
    max-y: 119
    hidden-blocks: [ANCIENT_DEBRIS, NETHER_GOLD_ORE, NETHER_QUARTZ_ORE]
    decoy:
      min-y: 8
      max-y: 119
      density: 0.03
      max-cluster-size: 3
```

### Commands & Permissions

Command aliases: `/antixag`, `/antixray`, `/axag`.

| Command | Permission | Description |
|---|---|---|
| `/antixag status` | `antixag.admin` | Shows runtime, PacketEvents status, active mode, MSPT throttle state, chunks/sec, and avg microseconds (`us`). |
| `/antixag doctor` | `antixag.admin` | Runs live health checks across PacketEvents, lookup tables, MSPT throttle, VNIAC coexistence, and per-world settings. |
| `/antixag stats` | `antixag.admin` | Displays detailed telemetry: chunks/sec, avg obfuscation time (`us`), hidden ores, decoys, and tracked storage blocks. |
| `/antixag mode <world\|defaults> <hide\|decoy\|off>` | `antixag.admin` | Switches a world's engine mode live and saves `config.yml`. |
| `/antixag reload` | `antixag.admin` | Reloads `config.yml`, precomputed lookup tables, and `en`/`vi` messages cleanly. |
| `/antixag worlds` | `antixag.admin` | Lists all loaded worlds with effective modes, Y-ranges, and storage-hiding status. |
| `/antixag ores <list\|add\|remove> [block] [world]` | `antixag.admin` | Inspects or edits hidden blocks live. |
| `/antixag gui` | `antixag.admin` | Opens the in-game management chest menu. |
| `/antixag lang <en\|vi>` | `antixag.admin` | Switches message language live (`en` or `vi`). |
| `/antixag refresh [radius\|world]` | `antixag.admin` | Refreshes loaded chunks around the player or world. |
| `/antixag debug` | `antixag.admin` | Toggles verbose console debug diagnostics. |

Permissions:
- `antixag.admin` (default: `op`) — Full administrative access to `/antixag`.
- `antixag.bypass` (default: `false`) — Bypasses all AntiXag obfuscation and storage hiding.

---

<a id="tiếng-việt"></a>

## Tổng Quan (Tiếng Việt)

AntiXag là plugin chống X-Ray và Storage-ESP hiệu năng cao, không phát sinh rác GC, viết hoàn toàn trên **PacketEvents 2.x** cho **Paper / Purpur 1.21.11** (tương thích `1.21.x`, Java 21). Plugin loại bỏ hoàn toàn `ProtocolLib` và NMS reflection, chạy ổn định cùng `VNIAC` và tuân thủ tuyệt đối vòng đời ngoài của PacketEvents.

### Tính Năng Chính

| Hạng Mục | Chi Tiết Kỹ Thuật |
|---|---|
| **PacketEvents 2.x Thuần Túy** | Can thiệp trực tiếp các gói `CHUNK_DATA`, `BLOCK_CHANGE`, `MULTI_BLOCK_CHANGE`, `BLOCK_ENTITY_DATA`, `BLOCK_ACTION` và `PLAYER_DIGGING` qua PacketEvents 2.x. Không gọi `PacketEvents.setAPI()`, `load()`, `init()`, hay `terminate()`. |
| **Bảng Tra Nguyên Thủy Zero-GC** | Tính trước các mảng bất biến (`boolean[] isHiddenTarget`, `boolean[] isOccludingSolid`, `int[] replacementStateId`) từ `StateTypes` khi khởi động. Các luồng Netty chỉ đọc `PlayerContextCache` và `ChunkBorderCache`, tuyệt đối không gọi Bukkit `World`/`Block`/`Player`. |
| **Hai Chế Độ Engine Theo Thế Giới** | **HIDE (Mode 1):** Ẩn quặng bị che kín cả 6 mặt thành đá đúng chiều không gian và độ cao (`STONE` ở `Y >= 0`, `DEEPSLATE` ở `Y < 0`, `NETHERRACK`, `END_STONE`), không ẩn khối chạm không khí, nước, lava, kính, slab, cầu thang, grate. **DECOY (Mode 2):** Ẩn quặng thật và rải mạch quặng giả theo hash cố định (hình cụm `VeinGrouper`) trong dải Y cấu hình (Overworld `-64..64`, Nether `8..119`) mà không làm hỏng ánh sáng. **OFF:** Tắt bảo vệ cho thế giới đó. |
| **Ẩn Kho Chứa / Căn Cứ (Bật Theo Thế Giới)** | Ẩn `CHEST`, `TRAPPED_CHEST`, `BARREL`, đủ 17 màu `*SHULKER_BOX`, `SPAWNER`, `TRIAL_SPAWNER`, `VAULT`, `ENDER_CHEST` khi bị che hoặc nằm ngoài `reveal-radius`, lọc `TileEntity` trong `CHUNK_DATA`, chặn `BLOCK_ENTITY_DATA`/`BLOCK_ACTION`, và tự hiện mượt khi người chơi lại gần có tầm nhìn (line-of-sight). |
| **Hiện Khối Không Ghost Block** | Gửi gói `MULTI_BLOCK_CHANGE` / `BLOCK_CHANGE` trong `update-radius` (`1..2`) khi đập khối (tick 0), nổ (TNT, Creeper, Giường, Wind Charge), piston, cháy/tan, hoặc chuột phải vào mặt khối. |
| **Tự Giảm Tải Theo MSPT & Chống Dig-Spam** | Theo dõi MSPT của Paper và tự động hạ `DECOY -> HIDE` khi vượt `42.0ms`, tự khôi phục `DECOY` khi ổn định `<= 36.0ms`. Chặn spam gói `PLAYER_DIGGING` tầm xa mà không ảnh hưởng người đào Eff V + Haste II. |

### Lệnh Quản Trị Nhanh

- `/antixag status` — Xem trạng thái Paper, PacketEvents, chế độ đang chạy, MSPT throttle, tốc độ chunk/giây và thời gian xử lý trung bình (`us`).
- `/antixag doctor` — Kiểm tra toàn diện sức khỏe PacketEvents, bảng tra state, MSPT, tương thích VNIAC và từng thế giới.
- `/antixag stats` — Xem thống kê chi tiết chunk/giây, thời gian trung bình (`us`), số quặng ẩn, quặng giả và kho đang theo dõi.
- `/antixag mode <world|defaults> <hide|decoy|off>` — Đổi chế độ engine cho từng thế giới ngay lập tức.
- `/antixag reload` — Tải lại `config.yml`, bảng tra và thông điệp `en`/`vi`.
- `/antixag worlds` · `/antixag ores <list|add|remove>` · `/antixag gui` · `/antixag lang <en|vi>` · `/antixag refresh` · `/antixag debug`.

---

## Building From Source

```bash
git clone https://github.com/taolaadminshopok1/antixag-plugin.git
cd antixag-plugin
mvn -B clean test package
```

Packaged output: `target/AntiXag-2026.2.1.jar` (Java 21, `provided` Paper API + PacketEvents 2.x).

## License

Licensed under **GNU General Public License v3.0** — see [LICENSE](LICENSE).
