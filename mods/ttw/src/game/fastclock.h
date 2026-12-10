#pragma once
// Fast QueryPerformanceCounter for Wine WoW64 ([Clock] FastQpc): the portable, unit-tested core.
// fastclock_win.cpp hooks ntdll!NtQueryPerformanceCounter and answers from RDTSC with this math.
//
// Why: Wine's 32-bit ntdll has no user-mode QPC. RtlQueryPerformanceCounter always makes the
// NtQueryPerformanceCounter syscall, which under GameNative's FEX WoW64 is a full JIT exit, wow64
// dispatch and unix call (~134 ns on the Thor, against ~40 ns for RDTSC, which FEX maps to the
// ARM generic timer CNTVCT_EL0: global, monotonic, constant-rate). DXVK's frame limiter, our
// pacer and the engine's timers made 1-3.5 million such calls a second in a fight.
//
// The fast clock is QPC = q0 + ((tsc - t0) * mul) >> 32, calibrated against the real syscall
// and steered every kSteerPeriodMs so it never drifts away from it. It never steps backwards:
// a reader re-checks the params pointer after reading the TSC (so every value comes from the
// params in force at its TSC instant), each re-anchor starts at the publish instant where the
// previous curve is, plus a 2-tick bias for fixed-point rounding, and a large error ahead is
// slewed out, never jumped back.
#include <cstddef>
#include <cstdint>
#include <string>
#include <string_view>

#include "game/auto_mode.h"

namespace ttwds::game {

// [Clock] FastQpc: auto = only under Wine (native Windows already answers QPC in user mode).
inline bool fast_qpc_wanted(AutoMode m, bool underWine) {
    return m == AutoMode::On || (m == AutoMode::Auto && underWine);
}

constexpr int64_t kQpcHz = 10000000;          // Wine's QPC unit (TICKSPERSEC, 100 ns)
constexpr uint32_t kCalibrateMs = 1500;       // first calibration: two readings this far apart
constexpr uint32_t kSteerPeriodMs = 2000;     // then one steering step this often
constexpr double kSteerHorizonS = 4.0;        // a normal error is steered out over this long
constexpr double kMaxSteerPpm = 200.0;        // ... at most this fast
constexpr int64_t kResyncTicks = 10000;       // |error| above 1 ms: not drift any more
constexpr double kCatchUpRate = 0.05;         // fast ahead by > 1 ms: run 5% slow until it is not
constexpr int64_t kRebaseBiasTicks = 2;       // added at each re-anchor (see the header comment)
// Live unhook (spike.setTweak): run kGlideRate slow until the fast clock is kGlideMarginTicks
// behind the real one (at most kGlideMaxMs), then unhook: callers step forward onto the real
// clock, never back (timeGetTime callers do unsigned ms deltas). Re-hook: anchor
// kRehookLeadTicks ahead of a fresh real reading, again a step forward.
constexpr double kGlideRate = 0.05;
constexpr int64_t kGlideMarginTicks = 200;    // 20 us
constexpr uint32_t kGlideMaxMs = 30;          // fast is never > 1 ms ahead: 20 ms at 5% covers it
constexpr int64_t kRehookLeadTicks = 5;

// QPC = q0 + ((tsc - t0) * mul) >> 32. mul is QPC ticks per TSC tick in 32.32 fixed point,
// always < 2^32 (a TSC faster than 10 MHz), so the hot path needs no division or floating point.
struct ClockParams {
    uint64_t t0 = 0;
    int64_t q0 = 0;
    uint64_t mul = 0;
};

// Exact (floor) for any |tsc - t0| < 2^63; tsc before t0 counts backwards.
inline int64_t clock_eval(const ClockParams& p, uint64_t tsc) {
    const int64_t d = static_cast<int64_t>(tsc - p.t0);
    const uint64_t a = d < 0 ? 0 - static_cast<uint64_t>(d) : static_cast<uint64_t>(d);
    const uint64_t v = (a >> 32) * p.mul + (((a & 0xffffffffu) * p.mul) >> 32);
    return d < 0 ? p.q0 - static_cast<int64_t>(v) : p.q0 + static_cast<int64_t>(v);
}

// QPC ticks per TSC tick that the fixed point can hold and a real TSC can have: a TSC between
// 10 MHz and 10 THz. Out-of-range slopes mean a broken calibration.
bool clock_slope_ok(double slope);
uint64_t clock_mul(double slope);  // slope * 2^32, rounded; 0 when !clock_slope_ok(slope)

// One real QPC reading bracketed by two TSC reads: the reading is placed mid-bracket, and the
// bracket width says how much to trust it (a preempted read has a wide one).
struct ClockSample {
    uint64_t tsc = 0;
    int64_t qpc = 0;
    uint64_t width = UINT64_MAX;  // TSC ticks between the two reads; UINT64_MAX = no sample
};
inline ClockSample clock_bracket(uint64_t before, int64_t qpc, uint64_t after) {
    if (after < before) return ClockSample{};
    return ClockSample{before + (after - before) / 2, qpc, after - before};
}
// The tightest of n tries: read() returns one bracket per call.
template <typename Read>
ClockSample clock_best_sample(int n, Read read) {
    ClockSample best;
    for (int i = 0; i < n; ++i) {
        const ClockSample s = read();
        if (s.width < best.width) best = s;
    }
    return best;
}

enum class SteerAction : uint8_t { Steer, Resync, CatchUp };

// Calibration and steering, on the clock's worker thread. Pure: the caller publishes the params.
class ClockSteer {
public:
    // a and b: real readings about kCalibrateMs apart. nullptr on success (out = the first params,
    // anchored at b), else why the TSC is unusable (nothing to hook then).
    const char* calibrate(const ClockSample& a, const ClockSample& b, ClockParams& out);

    // One steering step. cur: the params in force; s: a fresh real reading; nowTsc: the TSC
    // right before the result is published (>= s.tsc). Returns the next params, anchored at
    // nowTsc where cur is (plus kRebaseBiasTicks), so no reader ever sees time go back:
    // - |error| <= 1 ms: slope from a fit over the last kFitSamples real readings (~30 s, so a
    //   change of rate, e.g. NTP slewing the host clock, is followed within half a minute),
    //   nudged to remove the error over kSteerHorizonS (at most kMaxSteerPpm);
    // - fast behind by > 1 ms (e.g. the device slept): jump forward to the real clock;
    // - fast ahead by > 1 ms: run kCatchUpRate slow until the real clock catches up.
    // A large error also restarts the fit from s. A missing reading changes nothing.
    ClockParams steer(const ClockParams& cur, const ClockSample& s, uint64_t nowTsc);

    // Live unhook, step 1: params continuous with cur at nowTsc that run kGlideRate slow.
    ClockParams glide(const ClockParams& cur, uint64_t nowTsc) const;
    // Live re-hook: params anchored kRehookLeadTicks ahead of the real clock at nowTsc
    // (extrapolated from the fresh reading s). cur when s is unusable.
    ClockParams rehook(const ClockParams& cur, const ClockSample& s, uint64_t nowTsc) const;

    double slope() const { return slope_; }
    double tscMhz() const { return slope_ > 0 ? static_cast<double>(kQpcHz) / slope_ / 1e6 : 0.0; }
    int64_t lastErrTicks() const { return lastErr_; }  // fast - real at the last step (+ = ahead)
    SteerAction lastAction() const { return lastAction_; }

    static constexpr int kFitSamples = 16;

private:
    void fitReset(const ClockSample& s);
    void fitPush(const ClockSample& s);

    ClockSample fit_[kFitSamples];  // ring of recent real readings; the oldest starts the fit
    int fitCount_ = 0, fitNext_ = 0;
    double slope_ = 0.0;
    int64_t lastErr_ = 0;
    SteerAction lastAction_ = SteerAction::Steer;
};

// Per perf window: steering errors and big corrections (written by the worker, read by the
// main thread through fastclock_win's atomics; plain data here).
struct ClockWindow {
    uint64_t calls = 0;      // fast-path answers in the window (approximate: an unlocked counter)
    bool tgtHooked = false;  // winmm!timeGetTime answers from the fast clock too
    uint64_t tgtCalls = 0;   // ... this many times in the window (approximate)
    uint64_t windowMs = 0;
    uint64_t steps = 0;      // steering steps in the window
    uint64_t errAbsSumNs = 0;
    uint64_t errMaxNs = 0;
    uint64_t resyncs = 0;    // jumps forward + catch-ups
};
// " | qpc fast 1234k/s tgt 245k/s err avg 0.12us max 0.31us" ("tgt" only with the timeGetTime
// hook; + " resyncs=N" when any); "" if not hooked.
std::string clock_window_summary(bool hooked, const ClockWindow& w);

// The NtQueryPerformanceCounter stub the hook replaces, exactly as Wine's i386 ntdll builds it:
// mov eax, <syscall id> ; mov edx, <dispatcher> ; call edx ; ret 8, at an 8-byte aligned address
// (so one 8-byte compare-and-swap rewrites its first instruction for every thread at once).
// Anything else (native Windows, another hook already there, a new Wine) is left alone.
constexpr size_t kQpcStubBytes = 15;
bool qpc_stub_shape_ok(const uint8_t* b, uintptr_t address);
// The 8 bytes to swap in over a function's start: jmp rel32 to target, then the original bytes
// 5..7 (a thread already past an instruction boundary at 5 runs identical bytes).
uint64_t jmp_patch_bytes(uint64_t original8, uintptr_t functionAddress, uintptr_t target);

// winmm!timeGetTime ([Clock] FastTimeGetTime). NVTF's bGTCFix reroutes the game's GetTickCount
// to timeGetTime (~4000 calls a frame), and Wine's i386 timeGetTime is QPC + QPF + a 64-bit
// multiply + __aulldiv (slow under FEX): (DWORD)(qpc * 1000 / 10^7). The hook returns the same
// floor(qpc / 10000) from the fast clock, so switching to it is seamless.
//
// Shape gate: 8-byte aligned, the exact first 8 bytes of Wine's build (66 90 | 55 | 89 e5 |
// 83 e4 f8) and the call [IAT QPC] (ff 15) at +0x10. The 8-byte swap covers instruction
// boundaries at +2 and +3, which only a JIT host makes safe (FEX/Box64 never resume a thread in
// the middle of a translated block): auto also wants an ARM64 host; on forces it.
constexpr uint8_t kTgtPrologue[8] = {0x66, 0x90, 0x55, 0x89, 0xe5, 0x83, 0xe4, 0xf8};
constexpr size_t kTgtShapeBytes = 0x12;
bool tgt_stub_shape_ok(const uint8_t* b, uintptr_t address);
inline bool fast_tgt_wanted(AutoMode m, bool qpcHooked, bool jitHost) {
    return qpcHooked && (m == AutoMode::On || (m == AutoMode::Auto && jitHost));
}
// High 64 bits of a 64 x 64-bit product, in 32-bit pieces (no compiler helper on x86).
inline uint64_t mulhi64(uint64_t a, uint64_t b) {
    const uint64_t m = 0xffffffffu;
    const uint64_t p0 = (a & m) * (b & m), p1 = (a & m) * (b >> 32), p2 = (a >> 32) * (b & m);
    const uint64_t mid = (p0 >> 32) + (p1 & m) + (p2 & m);
    return (a >> 32) * (b >> 32) + (p1 >> 32) + (p2 >> 32) + (mid >> 32);
}
// timeGetTime's value for a QPC reading: (DWORD) floor(qpc / 10000), exactly Wine's
// qpc * 1000 / 10^7, without a 64-bit division (MSVC calls __aulldiv for one on x86):
// floor(q / 10000) = mulhi64(q >> 4, ceil(2^73 / 625)) >> 9, exact for 0 <= q < 2^63.
inline uint32_t qpc_to_tgt_ms(int64_t qpc) {
    if (qpc < 0) return static_cast<uint32_t>(qpc / 10000);  // never for a real QPC
    return static_cast<uint32_t>(mulhi64(static_cast<uint64_t>(qpc) >> 4, 0xD1B71758E219652Cull) >> 9);
}

// [Pacing] DisableDxvkLimiter: with the plugin's own pacer on at load and DXVK_FRAME_RATE unset,
// the plugin sets DXVK_FRAME_RATE=0 before the swapchain exists. DXVK's FpsLimiter busy-waits on
// QPC at the end of every frame (util_fps_limiter.cpp), which was 1-3.5 million QPC calls a
// second; two limiters also beat against each other. An explicit DXVK_FRAME_RATE always wins.
inline bool should_disable_dxvk_limiter(bool option, double frameCapHz, std::string_view dxvkFrameRateEnv) {
    return option && frameCapHz > 0.0 && dxvkFrameRateEnv.empty();
}

}  // namespace ttwds::game
