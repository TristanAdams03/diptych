#pragma once
// Windows glue of the fast QueryPerformanceCounter (game/fastclock.h has the math and the why).
//
// start() runs at the very end of a successful NVSEPlugin_Load (xNVSE FreeLibrary()s a plugin
// whose Load fails, and the hook jumps into this DLL, so the DLL also pins itself). A worker thread
// then calibrates for kCalibrateMs, measures the real and the fast call, swaps a jmp over the
// first 8 bytes of ntdll!NtQueryPerformanceCounter with one atomic compare-and-swap, checks that
// the hook answers, hooks winmm!timeGetTime the same way ([Clock] FastTimeGetTime, checked the
// same way), and steers the clock every kSteerPeriodMs for the rest of the session. The real
// syscall stays reachable through a copy of the original stub (the calibration reads use it).
// Nothing in this class blocks the game.
#include <cstdint>
#include <string>

#include "game/fastclock.h"
#include "game/tweaks.h"

namespace ttwds::game {

class Logger;

// The process runs on an ARM64 host (IsWow64Process2: native machine ARM64): x86 code runs under a
// JIT (FEX / Box64), where patching code other threads run is safe (game/tweaks.h).
bool host_is_arm64();

class FastClock {
public:
    explicit FastClock(Logger& log) : log_(log) {}

    // Once, from NVSEPlugin_Load. Does nothing unless fast_qpc_wanted(mode, underWine), the stub
    // has the exact Wine shape and QPC runs at 10 MHz. Auto also wants a trustworthy TSC (an ARM64
    // host, where FEX/Box64 read the global generic timer, or an invariant TSC); on skips that check.
    // timeGetTimeMode: [Clock] FastTimeGetTime, applied once the QPC hook is verified
    // (fast_tgt_wanted: auto = on an ARM64 host).
    void start(AutoMode mode, AutoMode timeGetTimeMode, bool underWine);
    bool hooked() const;

    // spike.setTweak (main thread). fastQpc off glides the fast clock behind the real one first,
    // so callers step forward (never back) onto the real syscall, and takes fastTgt off first;
    // on anchors a few ticks ahead and re-checks the hook. nullptr on success, else the error.
    const char* setQpc(bool on);
    const char* setTgt(bool on);
    TweakState qpcState() const;
    TweakState tgtState() const;

    // " | qpc fast 1234k/s tgt 245k/s err avg 0.12us max 0.31us" for the perf line ("" when not hooked);
    // windowMs is the window's length. Main thread. resetWindow() starts the next window.
    std::string windowSummary(uint64_t windowMs) const;
    void resetWindow();

private:
    Logger& log_;
};

}  // namespace ttwds::game
