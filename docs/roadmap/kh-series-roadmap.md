# Kingdom Hearts Series Compatibility Roadmap (Top 8 Standalone Entries)

This roadmap charts how Diptych expands from **Kingdom Hearts Final Mix (`kh1`)** to support the top 8 standalone Kingdom Hearts entries (ranked by Metacritic consensus and standalone sales), reusing Diptych's WebSocket envelope, performance architecture, and dual-screen UX patterns.

## Target Compatibility Matrix

| Rank | Title (Release) | Diptych ID | Platform / Runtime Family | Transport Bridge | Key Bottom-Screen Capabilities |
|---|---|---|---|---|---|
| 1 | Kingdom Hearts II (`2005` / FM HD) | `kh2` | PC Steam (`1.5+2.5 ReMIX`) | Native x64 `dinput8.dll` proxy (shares `mods/kh1` `WsServer`) | World/room map, chests + Puzzle Pieces, Absent Silhouette / Data Org tracker, Drive & Limit gauge/shortcuts, Synthesis recipe & material checklist |
| 2 | Kingdom Hearts (`2002` / FM HD) | `kh1` | PC Steam (`1.5+2.5 ReMIX`) | Native x64 `dinput8.dll` proxy (`mods/kh1`) | **Active baseline:** world/room map + tap-to-peek chests/Trinities, Journal room inspector (`<` / `>` / `YOU`), Quick Magic `[Y]`/`[X]`/`[A]`, Items + HP bars, Story hints & Field Notes |
| 3 | Kingdom Hearts III (`2019` + Re Mind) | `kh3` | PC Steam (Unreal Engine 4) | Native C++ proxy / UE4 plugin emitting `<game>.spike` | World area map, 90 Lucky Emblems + Treasure Spheres + Battlegates checklist, Keyblade Forge / Cuisine buff timers, Re Mind Data Boss notes |
| 4 | Birth by Sleep (`2010` / FM HD) | `bbs` | PC Steam (`1.5+2.5 ReMIX`) | Native x64 `dinput8.dll` proxy (shared ReMIX engine) | Terra / Ventus / Aqua per-route Chests + Stickers + Unversed Missions, live Command Melding lookup (shows valid melds from held commands + crystal ability) |
| 5 | 358/2 Days (`2009`) | `days` | Nintendo DS (MelonDS / RetroArch) | Host Emulator Bridge -> Diptych WS JSON | Per-mission Challenge Sigils + Unity Badges + Crown/Chest checklist, Panel Grid solver (link/level-multiplier layout suggestions), Boss weakness quick-card |
| 6 | Chain of Memories (`2004`) | `com` | GBA (`mGBA` / RetroArch) *(+ optional Steam Re:CoM)* | Host Emulator Bridge -> Diptych WS JSON | Live Sleight reference from current deck values, Floor Map-Card inventory & Door-Synthesis Planner (calm/bounty/key-to-rewards requirements), Enemy Card index |
| 7 | 3D: Dream Drop Distance (`2012` / HD) | `ddd` | PC Steam (`2.8 Final Chapter`) | Native x64 `dinput8.dll` proxy | Sora / Riku Drop Gauge countdown & Drop Bonuses planner, World Treasures + Link Portals + Special Portals map, Dream Eater Ability Link matrix |
| 8 | Melody of Memory (`2020`) | `mom` | PC Steam (Unity) | BepInEx C# plugin hosting Diptych WS JSON | World Tour 3-Star clear conditions visible mid-track without pausing, song mastery / Proud score checklist, Synthesis/Collector progress |

---

## Shared Diptych Architecture

Rather than building 8 unrelated companion apps, every Kingdom Hearts title plugs into three shared layers:

### 1. Unified WebSocket Envelope & Capability Negotiation
All bridges speak the existing line/frame JSON protocol in [`Protocol.kt`](../../app/app/src/main/java/com/diptych/app/net/Protocol.kt):
- **`welcome`**: declares `game` (`"kh1"`, `"kh2"`, `"kh3"`, `"bbs"`, `"days"`, `"com"`, `"ddd"`, `"mom"`), `version`, `supported`, and negotiated `features` (`["spike", "watch", "sequence", ...]`).
- **`state` (`<game>.spike`)**: carries cheap scalar state + coalesced `watch` byte regions + busy guards (`inCutscene`, `inMenu`, `inGummi`/equivalent).
- **`watch` & `press_sequence`**: lets Android ship static JSON/asset memory-layout tables (`app/src/main/assets/<game>/`) while the host mod simply serves requested safe address spans—making minor Steam patch updates data-only where possible.

### 2. Zero-Idle-Churn Performance Pipeline
Every companion screen should inherit the optimizations built for `TTW` and `KH1`:
- **Host side (C++ `WsServer`):** Lock-free `std::atomic` fast checks (`hasCmd_`, `anySub_`, `spikeRateHz_`) keep game-thread polling overhead near zero when no command or client is attached.
- **Client side (`SpikeData.steady()` / `Kh1Session`):** Normalize frame counters/timestamps (`seq = 0L, ms = 0L`), quantize jittery telemetry (`seqRate` to `0.1`), and guard session decode + `ConnectionState` snapshots with structural equality so steady 5 Hz keepalives cause **0 idle Compose recompositions** on the second screen.
- **Compose UI (`@Immutable` models):** Memorize static room lookups (`remember(view.rooms)`), avoid per-frame allocations inside `Canvas`, and keep the map/journal/actions surfaces flat and responsive on handheld dual-screen displays.

### 3. Shared Companion Shell & Persistent Data
- **`SeenStore` & `FieldNotesStore`:** Keyed by `gameId`, so player boss/chest/missable notes persist across sessions automatically for every added KH entry.
- **`Catalog.kt` policy:** New game tiles are promoted into `CATALOG` only once their asset tables, mock server (`tools/mockserver/`), unit tests, and Paparazzi visual baselines exist, keeping the Shelf clean and tests green (`StatusTest.catalogOrderAndValues`).

---

## Implementation Phases

1. **Phase 1 — KH1 Polish & Reference Pattern (Current):**
   - `worldChests` map peeking, `Journal` room inspector (`<` / `>` / `YOU`), one-tap `+NOTE` from unopened chests/Trinities, map `CENTER` recenter, `[Y]`/`[X]`/`[A]` shortcut badges, `TargetPickerOverlay` HP bar, lock-free `WsServer` + steady-state Compose elimination.
2. **Phase 2 — KH2 (`mods/kh2` + `app/.../kh2/`):**
   - Reuses the Steam `1.5+2.5 ReMIX` C++ `dinput8.dll` proxy codebase (`mods/common/` extracted from `mods/kh1/src/server/` + `src/win/`).
   - Populates the reserved `"kh2"` shelf slot with `RoomMap`, Drive/Limit/Magic bottom-screen triggers, and Synthesis/Puzzle trackers.
3. **Phase 3 — Steam ReMIX Siblings (`bbs`, `ddd`):**
   - Extract shared ReMIX hook/scanner utilities (`mods/common/`) to power **Birth by Sleep** (`1.5+2.5`) and **Dream Drop Distance** (`2.8`), adding Command Melding and Dream Eater Link planners in Android assets.
4. **Phase 4 — Emulator Bridge (`days`, `com`):**
   - Build a lightweight host bridge (`tools/emu_bridge/`) attaching to RetroArch (`UDP`/`memory read`) or mGBA/MelonDS scripting and serving the identical Diptych WebSocket contract for **358/2 Days** (Panel Solver + Mission sigils) and **Chain of Memories** (Sleight & Map-Card planner).
5. **Phase 5 — Modern Engines (`kh3`, `mom`):**
   - **KH3 (`mods/kh3`):** UE4 native bridge targeting Lucky Emblems, Treasure Spheres, Battlegates, and Re Mind notes.
   - **Melody of Memory (`mods/mom`):** Unity BepInEx plugin surfacing real-time 3-star track mission conditions and mastery checklist.
