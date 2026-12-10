#pragma once
// Live A/B switches for the plugin's runtime patches (spike.setTweak): the portable, unit-tested
// core. tweaks_win.cpp drives the real patches (game/fastclock_win.h for the clock hooks).
//
//   fastQpc        ntdll!NtQueryPerformanceCounter from RDTSC ([Clock] FastQpc)
//   fastTgt        winmm!timeGetTime from the same clock ([Clock] FastTimeGetTime); needs fastQpc,
//                  so switching fastQpc off switches it off first
//   dinputPollNop  FNV's per-frame IDirectInputDevice8::Poll on keyboard and mouse ([Input]
//                  NopDinputPoll): 2 x 6 bytes in FalloutNV.exe
//   d3d9TebTid     DXVK's 15 call [GetCurrentThreadId] (its device and other locks) read the TEB
//                  instead ([D3D] TebThreadId): 15 x 6 bytes in d3d9.dll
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

// d3d9TebTid. DXVK-Sarek 1.11.1 (GameNative "1.11.1-sarek", d3d9.dll md5 57ebedb8...): 15 sites of
// call [__imp_GetCurrentThreadId] (FF 15 <base + 0x3324F8>, relocated at load) become
// mov eax, fs:[0x24] (TEB->ClientId.UniqueThread, what Wine's GetCurrentThreadId returns):
// same length, writes only eax (the call also clobbered ecx/edx, which the callers reload).
constexpr uint32_t kD3d9TidSlotRva = 0x3324F8;
constexpr size_t kD3d9TidSites = 15;
constexpr uint32_t kD3d9TidSiteRvas[kD3d9TidSites] = {0x02E05E, 0x0DFF37, 0x0E9657, 0x0E9681, 0x0E96D3,
                                                      0x11ABCC, 0x11AC59, 0x11ADAC, 0x11AE41, 0x11B05C,
                                                      0x11B0D9, 0x11B118, 0x11BD95, 0x11C37C, 0x11C4DD};
constexpr size_t kD3d9TidSiteBytes = 6;
constexpr uint8_t kTebTidLoad[kD3d9TidSiteBytes] = {0x64, 0xA1, 0x24, 0x00, 0x00, 0x00};
// The original bytes at a loaded base: FF 15 <base + slot RVA, little endian>.
void call_indirect_bytes(uint32_t moduleBase, uint32_t slotRva, uint8_t out[6]);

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
