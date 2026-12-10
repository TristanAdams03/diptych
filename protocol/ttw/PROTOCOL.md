# TTW DualScreen protocol v0

JSON text frames over WebSocket, one object per frame. Every message has a `"type"`.
Example frames for each message are in `fixtures/`.

| Dir | Type | Fields | Fixture |
|-----|------|--------|---------|
| C->S | `hello` | `client:string`, `protocol:0` | hello.json |
| S->C | `welcome` | `plugin:"0.0.1-spike"`, `protocol:0`, `game:string`, `xnvse:string`, `ttw:bool`, `features:["spike"]` | welcome.json |
| C->S | `subscribe` | `topics:["spike"]`, `rateHz:int 1..10` | subscribe.json |
| S->C | `state` | `topic:"spike"`, `data:{...}` (below) | state_spike.json |
| C->S | `command` | `id:string`, `name:"spike.equipFirstWeapon"\|"spike.dumpWorld"\|"spike.inventory"\|"spike.equipItem"\|"spike.character"\|"spike.quests"\|"spike.action"\|"spike.setFrameCap"\|"spike.profile"\|"spike.setAffinity"\|"spike.setTweak"`, `args:{...}` | command_equip.json |
| S->C | `result` | `id:string`, `ok:bool`, `error:string\|null`, `data:object\|null` | result_ok.json, result_no_save.json |
| C->S | `ping` | `t:int` | ping.json |
| S->C | `pong` | `t:int` | pong.json |
| S->C | `error` | `message:string` | error.json |

## state `spike` data

`frame:int`, `ms:int`, `snapUs:int|null`, `saveLoaded:bool`, `hp:float|null`, `hpMax:float|null`, `ap:float|null`, `apMax:float|null`,
`rads:float|null`, `weight:float|null`, `carryMax:float|null`, `level:int|null`, `hardcore:bool|null`,
`h2o:float|null`, `fod:float|null`, `slp:float|null`, `dt:float|null`, `dr:float|null`, `karma:int|null`,
`xp:int|null`, `caps:int|null`, `equippedWeapon:string|null`, `equippedWeaponCondition:float|null`,
`equippedWeaponAmmo:string|null`, `equippedWeaponAmmoCount:int|null`, `equippedWeaponClip:int|null`,
`activeQuest:string|null`, `gameTime:string|null`,
`limbs:{head,torso,lArm,rArm,lLeg,rLeg}|null` (each int 0..100),
`bInDCWasteland:int|null`, `bInNVWasteland:int|null`,
`worldspace:string|null`, `cell:string|null`, `interior:bool|null`,
`pos:[x,y,z]|null`, `rotZ:float|null`, `radioStation:string|null`, `radioPower:int|null`,
`colors:{hudMain,hudAlt,terminal,pipboy,menu}|null`
where each color is `[r,g,b]`. (`h2o`, `fod`, `slp` are non-null only when `hardcore` is `true`.)

## command results

- `spike.equipFirstWeapon` ok -> `data:{formId:"XXXXXXXX", name:string}`
- `spike.dumpWorld` ok -> `data:{worldspace:string|null, parentWorldspace:string|null, cell:string|null, interior:bool, pos:[x,y,z], rotZ:float, markers:[{name,type,x,y,canTravel}]}`
- `spike.inventory` ok -> `data:{weapons:[{formId,name,equipped,count,condition?,hotkey?}], armor:[{formId,name,equipped,count,dt,condition?,hotkey?}], aid:[{formId,name,count,hotkey?}], ammo:[{formId,name,count}], misc:[{formId,name,count}], caps:int}`
- `spike.equipItem` (`args:{formId:"XXXXXXXX"}`) ok -> `data:{formId:"XXXXXXXX", name:string, kind:"weapon"|"armor"|"aid", equipped?:bool}` (worn armor toggles unequip)
- `spike.character` ok -> `data:{special:[{name,val,base}], skills:[{name,val,base}], perks:[{name,rank,trait}], reputations:[{name,famePct,infamyPct,standing}]}`
- `spike.quests` ok -> `data:{activeQuestId:string|null, quests:[{formId,name,active,completed,stage,objectives:[{id,text,completed}]}]}`
- `spike.action` (`args:{action:"quicksave"}`) ok -> `data:{action:string}`
- `spike.setFrameCap` (`args:{hz:number}`; `0` = off, else 20..240, fractional allowed; `{}`/no `hz` = query only; works with no save loaded) ok -> `data:{hz:number, enabled:bool, periodUs:number, iniHz:number, frames:int, avgWaitUs:int, maxWaitUs:int, late:int, reanchors:int}` (counters cover the current 30 s perf window). Errors: `bad frame cap` (out of range), `bad command` (`hz` not a number).
- `spike.profile` (`args:{on?:bool, mode?:"hitch"|"continuous", thresholdMs?:number, armMs?:number, sampleMs?:number}`; `thresholdMs`/`armMs` 1..1000, `sampleMs` whole ms 1..50; absent/`null` keys keep their value, `{}`/no args = query only; works with no save loaded) ok -> `data:{on:bool, mode:"hitch"|"continuous", thresholdMs:number, armMs:number, sampleMs:int, samples:int, avgSuspendUs:int, maxSuspendUs:int, failures:int, intervalMs:int, dropped:int}`. `hitch` (the default; INI `Mode=on|hitch`) suspends the main thread only once the running frame is `armMs` old, every `sampleMs` until it ends (normal frames cost nothing); `continuous` samples every 1 ms. `samples`/suspend/`failures` count since the profiler was last turned on; `intervalMs` is the sampling interval in force (4+ after a suspend over 2 ms); `dropped` = samples lost to a full ring. Measurement only: lines go to `ttw_dualscreen.log` (`prof: ...`). Errors: `bad mode`, `bad threshold`, `bad arm`, `bad sample interval` (nothing is applied), `bad command` (a field of the wrong type), `profiler failed to start`.
- `spike.setAffinity` (`args:{mask?:int|"0x80", reapplyMs?:number, priority?:"normal"|"highest"}`; `mask` a Windows CPU mask, decimal integer or hex string, `0` = stop managing and restore the mask the main thread had before our first apply; `reapplyMs` whole ms 100..10000; absent/`null` keys keep their value, `{}`/no args = query only; works with no save loaded) ok -> `data:{mask:int, maskHex:string, managing:bool, reapplyMs:int, priority:"normal"|"highest", originalMask:int, iniMask:int, applies:int, failures:int, rewrites:int, cpu:int}`. A new mask is applied at once on the main thread, then every `reapplyMs` (a vendor service overwrites it; `rewrites` counts re-applies that found it changed). `cpu` = the CPU the main thread was on last frame; the 30 s perf line carries the per-window CPU histogram (`| cpu 3:31% 4:22% 6:45% 7:2% stolen=N rewritten=M`). Errors: `bad mask`, `bad reapply`, `bad priority` (nothing is applied), `mask outside the process cpus`, `bad command` (a field of the wrong type, or a non-integer number as `mask`).
- `spike.setTweak` (`args:{name?:"fastQpc"|"fastTgt"|"dinputPollNop"|"d3d9TebTid"|"dinputNoPump", on?:bool}`; `name` and `on` together switch one tweak for the session, `{}`/no args (or both `null`) = status only; the name is case-insensitive; works with no save loaded) ok -> `data:{fastQpc:{on:bool, available:bool, note?:string}, fastTgt:{...}, dinputPollNop:{...}, d3d9TebTid:{...}, dinputNoPump:{...}}` (every tweak, after the change). The INI (`[Clock] FastQpc/FastTimeGetTime`, `[Input] NopDinputPoll/NoDinputPump`, `[D3D] TebThreadId`) decides what is on at load. A real change closes the 30 s perf window first (so each window measures one setup) and is logged. `fastQpc` off glides the fast clock behind the real one before unhooking (callers step forward, never back) and takes `fastTgt` off first; `fastTgt` on needs `fastQpc` on. `d3d9TebTid` and `dinputNoPump` are ARM64-host only; `dinputNoPump` switched on before the first save load is armed for it (`note` says so). `available:false` comes with a `note` (not identified byte for byte, ARM64 host only, still calibrating, ...). Errors: `bad command` (a name without `on` or the reverse, or wrong types), `bad tweak` (unknown name), `fastTgt needs fastQpc on`, `not available (see status)`, `needs an ARM64 host`, `bytes changed since load`, hook check failures.
- Every failed `result` has `ok:false`, `error:<string below>`, `data:null`.

## Error strings

`error` frames (`message`), sent by the network thread; the connection stays open:

| message | When |
|---------|------|
| `invalid json` | the frame is not parseable JSON |
| `unknown type` | not an object, `type` missing/not a string, or an unknown `type` |
| `bad command` | `command` without a string `id` and string `name` |

`result` frames (`error`) for a `command`:

| error | When |
|-------|------|
| `busy` | 64 commands already queued for the main thread (sent at once by the network thread) |
| `unknown command` | `name` is not one of the two spike commands |
| `no save loaded` | main menu / no game loaded |
| `not on main thread` | internal guard; the command ran off the game main thread |
| `menu state unreadable` | equip: reading the menu state faulted; that reader stays off until the game restarts |
| `loading` | equip: a load screen is up |
| `in menu` | equip: a menu (Pip-Boy, pause, container, ...) or dialogue is open |
| `console interface unavailable` | equip: xNVSE gave no console interface |
| `inventory read failed` | equip: reading the inventory faulted (that reader is then off for the session) |
| `no unequipped weapon` | equip: the player carries no weapon that is not already equipped |
| `console disabled after fault` | equip: an earlier console call faulted; console is off for the session |
| `console command faulted` | equip: the `EquipItem` console line faulted (console then off for the session) |
| `console command failed` | equip: the console line ran but reported failure |
| `world read failed` | dumpWorld: reading the player's cell/worldspace failed or faulted |
| `internal error` | a C++ exception escaped the command |
| `failed` | fallback when a command failed without a reason (should not happen) |

## Rules

- `pong` is answered by the network thread, so it proves the socket works even if the game's main loop stalls.
- `error` is sent for unparseable or unknown messages; the connection stays open.
- `welcome` is the reply to `hello`, and is also pushed unsolicited when the server info changes
  (at DeferredInit, once `ttw` is known). Clients replace any earlier `welcome` with the newest.
- Commands queue for the game main thread; a command sent while the loop is stalled runs when it resumes.
