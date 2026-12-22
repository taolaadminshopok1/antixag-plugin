<div align="center">

# AntiXag

### 🛡️ Anti X-Ray Protection for Paper / Spigot Servers — Edition 2026.2.0

**Made by Madoez Vn · in collaboration with BakiCode and Alexander Vn**

[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)
[![Java](https://img.shields.io/badge/Java-17%2B-orange.svg)](https://adoptium.net/)
[![Minecraft](https://img.shields.io/badge/Minecraft-1.20.2%20--%2026.x-green.svg)](https://papermc.io/)
[![ProtocolLib](https://img.shields.io/badge/ProtocolLib-5.3.0-blue.svg)](https://github.com/dmulloy2/ProtocolLib)

[English](#english) · [Tiếng Việt](#tiếng-việt)

</div>

---

<a name="english"></a>

## ✨ Features (English)

| | Feature | Description |
|---|---|---|
| 🧬 | **Async Zero-GC Obfuscation** | Processes `MAP_CHUNK` asynchronously on ProtocolLib worker threads (`PacketSendingQueue`-ordered with `CHUNK_BATCH_FINISHED` on 1.20.2+), using O(1) primitive BlockState lookup tables and ThreadLocal section buffers for near-zero heap churn during Elytra bursts. |
| 🌍 | **Multi-version wire support** | Automatically adapts to Minecraft **1.20.2–1.21.4**, **1.21.5–1.21.11** (fixed-size long arrays), and **26.1+** (`fluidCount`), plus full **Direct / Global palette** support and non-default state bitmasks (`redstone_ore[lit=true]`, rotated chests). |
| 🎭 | **Depth- & Rock-Matched Mode 2** | Optional `fake-ores` mode pairs decoys strictly with host rock (`STONE` vs `DEEPSLATE` vs `NETHERRACK`, never inside Soul Sand) and vanilla Y-ranges, auto-restoring the mined block & neighbours on tick 0 to eliminate Ghost Blocks. |
| 🧠 | **Smart occlusion & seam safety** | Evaluates `Material.isOccluding()` + non-occluding overrides (`GLASS`, `WATER`, `LAVA`, `GLOW_LICHEN`, `SCULK_VEIN`, `*_STAIRS`, `*_SLAB`, `SPAWNER`, `MANGROVE_ROOTS`) and `ChunkBorderCache` for seam-accurate cross-chunk exposure off main thread. |
| 📦 | **Block-entity & Dig-Spam Shield** | Strips `BlockEntityInfo` inside `MAP_CHUNK`, cancels `TILE_ENTITY_DATA`/`BLOCK_ACTION` for concealed storage/spawners, and rate-limits out-of-reach or buried `BLOCK_DIG` Start/Abort probes without affecting Efficiency V + Haste II mining. |
| 🪨 | **Deterministic dimension camouflage** | Position-hashed camouflage matches both Y depth and ore rock variant (`DEEPSLATE_*` ores at `y = 0..8` hide as deepslate) consistently across reloads. |
| ⛏️ | **Zero-tick reveal & blast sync** | Reveals newly exposed ores synchronously on tick 0 when mining and syncs craters/debris on `EntityExplodeEvent` / `BlockExplodeEvent`, pistons, fire, and gravity. |
| 🖥️ | **In-game Admin GUI & Live CLI** | Interactive `/antixag gui` chest menu + live commands to switch modes, toggle worlds, edit hidden blocks, change language (`en`/`vi`), and refresh nearby chunks without restarting. |

---

## 📋 Requirements

| Requirement | Version |
|---|---|
| Java | 17 or newer |
| Server | Paper / Spigot / Purpur 1.20.2 – 26.x |
| ProtocolLib | 5.1.0+ (5.3.0+ recommended) |

---

## 📦 Installation

1. Build or download `AntiXag-2026.2.0.jar`.
2. Drop `AntiXag-2026.2.0.jar` and [ProtocolLib](https://github.com/dmulloy2/ProtocolLib/releases) into your server's `plugins` folder.
3. Start the server. `config.yml` and `messages/{en,vi}.yml` are generated automatically.

---

## ⚙️ Configuration Overview

```yaml
settings:
  debug: false
  language: en                 # en or vi
  autosave-seconds: 60         # Periodic expired-reveal cleanup interval
  async-chunk-threads: 2       # Async ProtocolLib chunk workers (0 = inline)
  anti-dig-spam: true          # Blocks Start/Abort dig probing & buried target reveals
  max-dig-probes-per-second: 16
  restore-on-unload: true      # O(1) chunk-indexed cache cleanup on unload/quit/world switch
  hide-placed-blocks: true     # Set false to keep player-placed ores visible
  protect-from-explosions: true
  hide-only-in-survival: false
  refresh-on-gamemode-change: true
  reveal-duration-seconds: 300 # 0 = keep until chunk reload / quit
  excluded-worlds: []

defaults:
  enabled: true
  min-y: -64
  max-y: 320
  hide-mode: GRADUALLY         # GRADUALLY | FULL_VEIN | ALL
  reveal-mode: SINGLE          # SINGLE | VEIN
  fake-ores:
    enabled: false             # Engine Mode 2 decoy ores
    density: 0.05
    ores: []
  camouflage:
    randomize: true
    overworld: [STONE, ANDESITE, DIORITE, GRANITE, TUFF]
    deepslate: [DEEPSLATE, TUFF]
    nether: [NETHERRACK, BASALT, BLACKSTONE, SOUL_SOIL]
    end: [END_STONE]
```

### Hide Modes

| Mode | Behaviour |
|---|---|
| `GRADUALLY` | Only conceals completely buried ores. Exposed cave ores remain visible. |
| `FULL_VEIN` | Conceals the entire vein whenever at least one ore block in it is buried. |
| `ALL` | Conceals every configured ore, even naturally exposed ones, until mined. |

### Reveal Modes

| Mode | Behaviour |
|---|---|
| `SINGLE` | Reveals only the newly exposed ore(s). |
| `VEIN` | Reveals the entire connected vein as soon as one ore becomes exposed. |

---

## 🎮 Commands & Permissions

| Command | Permission | Description |
|---|---|---|
| `/antixag gui` | `antixag.admin` | Opens the interactive bilingual management GUI. |
| `/antixag status` | `antixag.admin` | Shows version, wire format, async pipeline, counters, avg chunk time, and warnings. |
| `/antixag mode <mode> [world]` | `antixag.admin` | Sets `GRADUALLY`, `FULL_VEIN`, or `ALL`. |
| `/antixag reveal <mode> [world]` | `antixag.admin` | Sets `SINGLE` or `VEIN`. |
| `/antixag fakeores <on\|off> [world]` | `antixag.admin` | Toggles Engine Mode 2 fake decoy ores. |
| `/antixag ores <list\|add\|remove> [block] [world]` | `antixag.admin` | Lists, adds, or removes hidden blocks live. |
| `/antixag toggle [world]` | `antixag.admin` | Enables or disables protection for a world. |
| `/antixag lang <en\|vi>` | `antixag.admin` | Switches plugin language live. |
| `/antixag refresh [radius\|world]` | `antixag.admin` | Refreshes chunks around you or in a world. |
| `/antixag worlds` | `antixag.admin` | Lists every world and its active settings. |
| `/antixag debug` | `antixag.admin` | Toggles debug console logging. |
| `/antixag reload` | `antixag.admin` | Reloads `config.yml` and language files cleanly. |

Aliases: `/antixray`, `/axag`. Bypass permission: `antixag.bypass` (default `false`).

---

<a name="tiếng-việt"></a>

## ✨ Tính năng (Tiếng Việt)

| | Tính năng | Mô tả |
|---|---|---|
| 🧬 | **Ẩn quặng Async & Zero-GC** | Xử lý `MAP_CHUNK` bất đồng bộ qua worker thread của ProtocolLib (giữ thứ tự `CHUNK_BATCH_FINISHED` 1.20.2+), dùng bảng tra nguyên thủy theo Block State ID giúp không tụt TPS hay rác GC khi bay Elytra. |
| 🌍 | **Tương thích đa phiên bản 1.20.2 – 26.x** | Tự nhận diện **1.20.2–1.21.4**, **1.21.5–1.21.11** (fixed-size longs), **26.1+** (`fluidCount`), hỗ trợ **Direct/Global palette** và bắt đủ biến thể trạng thái (`redstone_ore[lit=true]`, rương xoay hướng). |
| 🎭 | **Quặng Giả theo tầng Y & Đá nền** | `fake-ores` rải quặng giả đúng loại đá nền (`STONE` / `DEEPSLATE` / `NETHERRACK`, loại trừ `SOUL_SAND`) và đúng dải Y vanilla; tự xóa trên chính khối đang đào & 6 cạnh ở tick 0. |
| 🧠 | **Nhận diện khối che khuất & viền chunk** | Kiểm tra chính xác kính, nước, lava, cầu thang, phiến đá, `SCULK_VEIN`, `GLOW_LICHEN`, `SPAWNER`, `MANGROVE_ROOTS` và dùng `ChunkBorderCache` không đụng Main Thread ở mép chunk. |
| 📦 | **Chống ESP Rương & Dig-Spam Exploit** | Lọc `BlockEntityInfo` + chặn `TILE_ENTITY_DATA` / `BLOCK_ACTION` của rương/spawner ẩn, đồng thời chặn packet `BLOCK_DIG` Start/Abort spam từ xa hoặc xuyên tường mà không ảnh hưởng Eff V + Haste II. |
| ⛏️ | **Hiện quặng Tick 0 & Đồng bộ Nổ/Piston** | Hiện quặng ngay tick 0 khi đào để tránh Ghost Block; đồng bộ hiện mạch quặng và Ancient Debris khi nổ TNT/giường Nether, đẩy piston, cháy hoặc cát/sỏi sập. |
| 🖥️ | **Menu GUI trực quan & Lệnh tiện lợi** | Gõ `/antixag gui` để mở menu chỉnh nhanh mọi thiết lập bằng tiếng Việt/Anh, thêm/xóa quặng bằng một cú click, đổi chế độ và làm mới chunk tức thì. |

---

## 🎮 Lệnh quản trị nhanh

- `/antixag gui` — Mở giao diện menu quản lý trực quan
- `/antixag status` — Xem thông số hoạt động, định dạng gói tin, thời gian xử lý chunk
- `/antixag mode <GRADUALLY|FULL_VEIN|ALL> [world]` — Đổi chế độ ẩn quặng
- `/antixag reveal <SINGLE|VEIN> [world]` — Đổi chế độ hiện quặng khi đào
- `/antixag fakeores <on|off> [world]` — Bật/tắt chế độ quặng giả (Engine Mode 2)
- `/antixag ores <list|add|remove> [khối] [world]` — Xem, thêm hoặc xóa khối bị ẩn
- `/antixag toggle [world]` — Bật/tắt bảo vệ thế giới
- `/antixag lang <en|vi>` — Chuyển nhanh ngôn ngữ Tiếng Anh / Tiếng Việt
- `/antixag refresh [bán_kính|world]` — Làm mới chunk xung quanh để áp dụng ngay
- `/antixag worlds` — Liệt kê trạng thái chi tiết từng thế giới
- `/antixag debug` · `/antixag reload` · `/antixag help`

---

## 🏗️ Building from source / Build từ mã nguồn

```bash
git clone https://github.com/taolaadminshopok1/antixag-plugin.git
cd antixag-plugin
mvn clean package
```

Output jar: `target/AntiXag-2026.2.0.jar`.

---

## 📄 License

Licensed under **GNU General Public License v3.0** — see [LICENSE](LICENSE).
