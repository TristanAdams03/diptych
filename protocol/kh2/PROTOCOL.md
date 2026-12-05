# Diptych KH2 protocol v0

JSON text frames over WebSocket, one object per frame. Every message has a `"type"`.
The envelope is shared with `protocol/kh1/PROTOCOL.md` and `mods/kh1`; the ReMIX `dinput8.dll`
proxy selects KH2 automatically inside `KINGDOM HEARTS II FINAL MIX.exe` and listens on
**127.0.0.1:7971** only.

| Dir | Type | Fields | Fixture |
|-----|------|--------|---------|
| C->S | `hello` | `client:string`, `protocol:0` | hello.json |
| S->C | `welcome` | `plugin:"0.2.0"`, `protocol:0`, `gameId:"kh2"`, `gameBuild:"steam-1.0.0.10"\|"egs-1.0.0.10"\|"unknown"`, `supported:bool`, `features:["spike","watch"]` | welcome_steam.json, welcome_unsupported.json |
| C->S | `subscribe` | `topics:["kh2.spike"]`, `rateHz:int 1..10` | subscribe.json |
| S->C | `state` | `topic:"kh2.spike"`, `data:{...}` (below) | state_spike.json, state_unsupported.json, state_watch.json |
| C->S | `command` | `id:string`, `name:"kh2.probe"\|"kh2.watch"\|"kh2.log"`, `args:{}` | command_probe.json, command_watch.json, command_log.json |
| S->C | `result` | `id:string`, `ok:bool`, `error:string\|null`, `data:object\|null` | result_probe.json, result_watch.json, result_log.json |
| C->S | `ping` | `t:int` | ping.json |
| S->C | `pong` | `t:int` | pong.json |
| S->C | `error` | `message:string` | error.json |

## Build gate

Addresses are offsets from `GetModuleHandleW(nullptr)` (sources: `KH2-Lua-Library`, `SteamShared-1_0_0_10.lua`, `GoA ROM.lua`, `kh2memaddresses.json`):

- byte at `0x660EF4` == `0x6A` OR byte at `0x660E74` == `0x6A` -> `steam-1.0.0.10`, `supported:true`
- byte at `0x660E44` == `0x6A` -> `egs-1.0.0.10`, `supported:true`
- anything else -> `unknown`, `supported:false`

When `supported` is false, `state` carries `null` for every data field except `seq` and `ms` (`state_unsupported.json`),
and every command except `kh2.log` fails with `unsupported build`. **`kh2.log` works on any build**, so a failed
attach can still be diagnosed from the app.

## Base addresses (Steam 1.0.0.10 / EGS 1.0.0.10)

| Symbol | Steam `1.0.0.10` | EGS `1.0.0.10` | Notes |
|--------|------------------|----------------|-------|
| `Now` | `0x0717008` | `0x0716DF8` | `u8 worldId`, `u8 roomId`, `u16 doorId` |
| `Save` | `0x09A98B0` | `0x09A9330` | Starts with ASCII `"KH2J"` |
| `Slot1` | `0x2A23598` | `0x2A23018` | Sora (`Slot2 = Slot1 - 0x278`, `Slot3 = Slot1 - 2 * 0x278`) |
| `CutNow` | `0x0B64F98` | `0x0B64A18` | `u8` cutscene flag |
| `BtlTyp` | `0x2A11404` | `0x2A10E84` | `u8` battle state (`0` calm, `1` normal, `2` boss/event) |
| `Pause` | `0x0ABB878` | `0x0ABB2F8` | `u8` pause state |
| `CurrentOpenMenu` | `0x07435D0` | `0x0743350` | `u8` active menu id (`0xFF` closed) |
| `LoadingIndicator` | `0x08EC5B0` | `0` (n/a -> `false`) | `u8` loading flag |

## state `kh2.spike` data

| Field | Type | Meaning |
|-------|------|---------|
| `seq` | int | state frame counter |
| `ms` | int | milliseconds since the mod started |
| `worldId` | int\|null | `Now + 0x00` (`u8`) |
| `roomId` | int\|null | `Now + 0x01` (`u8`) |
| `doorId` | int\|null | `Now + 0x02` (`u16` LE) |
| `saveReady` | bool\|null | `Save + 0x00..0x03 == "KH2J"` |
| `inCutscene` | bool\|null | `CutNow != 0` |
| `battleType` | int\|null | `BtlTyp` (`u8`) |
| `pauseMenu` | int\|null | `Pause` (`u8`) |
| `openMenu` | int\|null | `CurrentOpenMenu` (`u8`) |
| `loading` | bool\|null | `LoadingIndicator != 0` (`false` on EGS) |
| `munny` | int\|null | `Save + 0x2440` (`u32` LE) |
| `tornPages` | int\|null | `Save + 0x3598` (`u8`) |
| `sora` | object\|null | `{hp, maxHp, mp, maxMp, driveCharge, drive, maxDrive, level, weaponId}` (`weaponId` = `u16` at `Save + 0x24F0`) |
| `allies` | array\|null | `[{hp, maxHp, mp, maxMp, charId}, {hp, maxHp, mp, maxMp, charId}]` (`Slot2`, `Slot3`, `charId` from `Save + 0x3534 + worldId * 4`) |
| `forms` | object\|null | `{valor, wisdom, limit, master, final}`, each `{unlocked:bool\|null, level:int\|null}` |
| `magic` | object\|null | `{fire, blizzard, thunder, cure, magnet, reflect}` (`u8` `0..3` at `Save + 0x3594..0x3597, 0x35CF, 0x35D0`) |
| `summons` | object\|null | `{stitch, chickenLittle, genie, peterPan}` (`bool\|null` from `Save + 0x36C0` & `0x36C4`) |
| `reportsMask` | int\|null | 13-bit mask of Secret Ansem Reports 1..13 across `Save + 0x36C4..0x36C6` (`bits 0..12`) |
| `proofs` | object\|null | `{connection:int\|null, nonexistence:int\|null, peace:int\|null}` (`Save + 0x36B2..0x36B4`) |
| `regions` | array (only with a watch) | `[{offset:int, hex:string\|null}]`: this client's `kh2.watch` regions, in watch order |

## Commands

- `kh2.probe` `args:{offset:int, length:1..256}` -> ok `data:{offset:int, hex:string}`.
- `kh2.watch` `args:{regions:[{offset:int, length:1..256}]}` -> ok `data:{count:int}` (max 16 regions, 2048 total bytes).
- `kh2.log` `args:{}` -> ok `data:{lines:[string]}` (up to 200 recent log lines plus pinned startup lines).
