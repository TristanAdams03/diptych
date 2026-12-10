#pragma once
// Live A/B switches for the plugin's runtime patches (spike.setTweak): the portable, unit-tested
// core. tweaks_win.cpp drives the real patches (game/fastclock_win.h for the clock hooks).
//
//   fastQpc        ntdll!NtQueryPerformanceCounter from RDTSC ([Clock] FastQpc)
//   fastTgt        winmm!timeGetTime from the same clock ([Clock] FastTimeGetTime); needs fastQpc,
//                  so switching fastQpc off switches it off first
//   dinputPollNop  FNV's per-frame IDirectInputDevice8::Poll on keyboard and mouse ([Input]
//                  NopDinputPoll): 2 x 6 bytes in FalloutNV.exe
//   d3d9TebTid     DXVK's call [GetCurrentThreadId] sites (its device and other locks) read the
//                  TEB instead ([D3D] TebThreadId): 6 bytes each, found by scanning d3d9.dll
//                  (15 in Sarek 1.11.1, 20 in 1.14.1)
//   dinputNoPump   Wine dinput8's check_dinput_events (an X-queue MsgWait per keyboard/mouse poll)
//                  returns at once ([Input] NoDinputPump): 1 byte; armed only after the first
//                  PostLoadGame (startup movies poll input before the message loop runs)
// (bytes and reasoning: claude-2, mainthread_costs sections A, B and the 2026-12-10 addendum)
//
// The INI decides what is on at load; spike.setTweak changes it for the session (each change
// closes the perf window first, so every 30 s window measures one configuration). d3d9TebTid and
// dinputNoPump rewrite code other threads may be running, which only a JIT host (FEX / Box64 on
// ARM64: no thread resumes in the middle of a translated block) makes safe: elsewhere they stay
// unavailable.
#include <cstddef>
#include <cstdint>
#include <string>
#include <string_view>
#include <vector>

#include <nlohmann/json.hpp>

#include "proto/game_iface.h"

namespace ttwds::game {

enum class Tweak : uint8_t { FastQpc, FastTgt, DinputPollNop, D3d9TebTid, DinputNoPump };
constexpr Tweak kTweaks[] = {Tweak::FastQpc, Tweak::FastTgt, Tweak::DinputPollNop, Tweak::D3d9TebTid,
                             Tweak::DinputNoPump};
constexpr size_t kTweakCount = sizeof kTweaks / sizeof kTweaks[0];
const char* tweak_name(Tweak t);                   // "fastQpc", "fastTgt", "dinputPollNop", ...
bool parse_tweak(std::string_view s, Tweak& out);  // exact names, case-insensitive

struct TweakState {
    bool available = false;  // can be switched now
    bool on = false;
    std::string note;        // why not available, or what is pending ("" = nothing to say)
};
struct TweakStatus {
    TweakState states[kTweakCount];
    TweakState& operator[](Tweak t) { return states[static_cast<size_t>(t)]; }
    const TweakState& operator[](Tweak t) const { return states[static_cast<size_t>(t)]; }
};
// {"fastQpc":{"on":true,"available":true}, "fastTgt":{..., "note":"..."}, ...}
nlohmann::json tweak_status_json(const TweakStatus& s);

class ITweakControl {
public:
    virtual ~ITweakControl() = default;
    // Main thread. nullptr on success (also when it already was in that state), else the error.
    virtual const char* set(Tweak t, bool on) = 0;
    virtual TweakStatus status() const = 0;
};

// spike.setTweak: no name = status only; {"name", "on"} switches one tweak ("bad tweak" for an
// unknown name), then replies with every tweak's state. Shared by NvseGame and the test FakeGame.
proto::CommandResult tweak_command(ITweakControl* c, const proto::TweakArgs& args);

// ---- byte patches: every site checked, then all written or none ----
enum class PatchSite : uint8_t { Original, Patched, Unknown };
PatchSite classify_site(const uint8_t* cur, const uint8_t* original, const uint8_t* patched, size_t n);
// All sites together: write, nothing to do (already so), or refuse (unexpected bytes anywhere,
// or a mix: another plugin or a different build; never half-patch).
enum class PatchPlan : uint8_t { Write, Nothing, Refuse };
PatchPlan patch_plan(const PatchSite* sites, size_t n, bool wantOn);
// Offsets of every occurrence of needle in hay, up to maxHits (returns the total count found).
size_t find_all(const uint8_t* hay, size_t n, const uint8_t* needle, size_t m, size_t* hits, size_t maxHits);
// "ff 15 f8 24 77 62" for logs.
std::string hex_string(const uint8_t* b, size_t n);

// dinputPollNop. InputPoller::Controls_UpdateValues (0x00A23010, once a frame) calls Poll() on the
// keyboard and the mouse before GetDeviceState: push eax ; mov edx,[ecx+0x64] ; call edx. Poll is
// stdcall and its result unused, so six NOPs keep the stack balanced. Keyboard and mouse are not
// polled devices (Poll returns DI_NOEFFECT on Windows); Wine's dinput8 still polls inside
// GetDeviceState. The joystick Poll (0x00A23103) stays: polled HID joysticks need it. Only the
// main thread runs this code, and the patch is written from the main thread: safe on any host.
constexpr uint32_t kPollSiteKeyboard = 0x00A231BB;
constexpr uint32_t kPollSiteMouse = 0x00A2326F;
constexpr size_t kPollSiteBytes = 6;
constexpr uint8_t kPollCall[kPollSiteBytes] = {0x50, 0x8B, 0x51, 0x64, 0xFF, 0xD2};
constexpr uint8_t kPollNops[kPollSiteBytes] = {0x90, 0x90, 0x90, 0x90, 0x90, 0x90};

// d3d9TebTid. DXVK's call [__imp_GetCurrentThreadId] sites (its device RecursiveSpinlock, the
// other recursive and ticket locks, the thread wrapper) become mov eax, fs:[0x24]
// (TEB->ClientId.UniqueThread, what Wine's GetCurrentThreadId returns): same length, writes only
// eax (the call also clobbered ecx/edx, which the callers reload). No per-build table: the import
// slot is the IAT entry that holds kernel32's (or kernelbase's) GetCurrentThreadId, resolved live,
// and the sites are every FF 15 <absolute slot address> in d3d9.dll's code (relocated at load).
// DXVK-Sarek 1.11.1 (GameNative "1.11.1-sarek", md5 57ebedb8...) has 15, 1.14.1 (md5 6ca682e4...)
// 20, and nothing else in either file encodes that address (claude-2, sarek114 notes).
constexpr size_t kTebTidSiteBytes = 6;
constexpr uint8_t kTebTidLoad[kTebTidSiteBytes] = {0x64, 0xA1, 0x24, 0x00, 0x00, 0x00};
constexpr size_t kTebTidMinSites = 8, kTebTidMaxSites = 40;
// The original bytes at a loaded image: FF 15 <slot VA, little endian>.
void call_indirect_bytes(uint32_t slotVa, uint8_t out[kTebTidSiteBytes]);
// The opcode right after a site plausibly consumes the thread id in eax: mov r/m,eax (89),
// mov r,r/m (8B), cmp (39/3B), test (85), lea (8D), mov r/m,imm (C7, the callers' next store),
// mov moffs,eax (A3), push eax (50), cmp eax,imm32 (3D). Every site in both Sarek builds is one of
// 89/8B/39/8D/C7. Anything else means the bytes are data or another build's code: patch nothing.
bool teb_tid_follow_ok(uint8_t opcode);
struct TebTidScan {
    std::vector<uint32_t> sites;  // offsets into code, ascending (only when ok)
    size_t found = 0;             // FF 15 <slot> occurrences
    size_t badFollow = 0;         // of those, followed by an implausible opcode
    const char* error = nullptr;  // nullptr: ok, patch all of sites
};
// Scans code[0, n) for FF 15 <slotVa> (one or more slots: a build may import it twice). ok only
// with kTebTidMinSites..kTebTidMaxSites sites, every one followed (inside code) by a plausible
// opcode and none overlapping another. All or nothing: any doubt patches no site.
TebTidScan scan_teb_tid(const uint8_t* code, size_t n, const uint32_t* slotVas, size_t slotCount);

// Live clock-hook self-checks (fastclock_win.cpp, spike.setTweak fastQpc / fastTgt on): the real
// clock is read right before and right after one call through the hook, and the hooked answer
// must lie in [before - slack, after + slack]. A bracket instead of one real read after the call:
// a main thread preempted between the two reads (Thor, emulated and oversubscribed) failed the old
// point check by the length of the preemption, and refused "fastTgt on" right after "fastQpc on".
// A failed check is tried again (kHookCheckTries in all) before the hook is undone.
constexpr int kHookCheckTries = 3;
bool hook_ticks_ok(int64_t before, int64_t via, int64_t after, int64_t slack);
// The same in timeGetTime's wrapping DWORD milliseconds.
bool hook_ms_ok(uint32_t before, uint32_t via, uint32_t after, int32_t slack);

// dinputNoPump. Proton 10 i386 dinput8.dll (md5 4ce657ea...): check_dinput_events at RVA 0xD420
// is MsgWaitForMultipleObjectsEx(0, NULL, 0, QS_ALLINPUT, 0) behind the hot-patch nop; it is
// void(void) cdecl, so 66 -> C3 (ret) at its first byte is exact. Guards: the Wine builtin marker,
// the 8-byte prologue at 0xD420, and the unique tail C7 44 24 10 00 00 00 00 FF 15 <base +
// 0x2D590> 5D C3 at 0xD433 (exactly one match in .text; the slot holds MsgWaitForMultipleObjectsEx).
constexpr uint32_t kNoPumpFuncRva = 0xD420;
constexpr uint32_t kNoPumpTailRva = 0xD433;
constexpr uint32_t kNoPumpSlotRva = 0x2D590;
constexpr uint8_t kNoPumpPrologue[8] = {0x66, 0x90, 0x55, 0x89, 0xE5, 0x83, 0xEC, 0x14};
constexpr size_t kNoPumpTailBytes = 16;
// C7 44 24 10 00 00 00 00 FF 15 <base + 0x2D590> 5D C3
void no_pump_tail_bytes(uint32_t moduleBase, uint8_t out[kNoPumpTailBytes]);
constexpr char kWineBuiltinMarker[] = "Wine builtin DLL";  // at offset 0x40 of Wine's PE builtins

}  // namespace ttwds::game
