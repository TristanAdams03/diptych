#pragma once
// Exact-rate frame pacer for the main loop (portable, header-only, unit-tested). nvse_main.cpp
// owns the clock (QueryPerformanceCounter) and the wait; this only decides when a frame may start.
//
// Why: the AYN Thor's top panel refreshes at 59.748 Hz, but GameNative's FPS limiter paces at an
// integer 60.000 with catch-up, so one game frame is dropped every ~4 s and the catch-up shows as
// 20-25 ms / ~10 ms frame pairs. DXVK's d3d9.maxFrameRate is integer-only, so a fractional cap has
// to come from the plugin. With a cap set here, GameNative's FPS limiter must be OFF (two limiters
// beat against each other).
//
// Algorithm, period P: each frame's ideal start is the previous ideal start + P. A frame waits
// until max(ideal start, previous actual start + 0.75 P): a late frame repays its debt over the
// next frames at most 0.25 P at a time, so no frame interval is shorter than 0.75 P (no bursts)
// and the mean interval converges to exactly P. A frame more than one period behind its ideal
// start, or one following a frame of >= 50 ms (load, hitch), re-anchors the grid instead
// (no catch-up at all).
#include <algorithm>
#include <cctype>
#include <charconv>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <string>
#include <string_view>
#include <system_error>

#include <nlohmann/json.hpp>

namespace ttwds::game {

constexpr double kFrameCapMinHz = 20.0;
constexpr double kFrameCapMaxHz = 240.0;

// 0 (off) or kFrameCapMinHz..kFrameCapMaxHz.
inline bool valid_frame_cap(double hz) {
    return hz == 0.0 || (std::isfinite(hz) && hz >= kFrameCapMinHz && hz <= kFrameCapMaxHz);
}

// A whole-string decimal number ("59.748", "60", "0"), locale-independent. False otherwise.
inline bool parse_frame_cap(std::string_view text, double& out) {
    if (text.empty()) return false;
    double v = 0.0;
    const auto [end, ec] = std::from_chars(text.data(), text.data() + text.size(), v, std::chars_format::fixed);
    if (ec != std::errc() || end != text.data() + text.size() || !std::isfinite(v)) return false;
    out = v;
    return true;
}

// QueryPerformanceCounter ticks -> nanoseconds without overflowing for any realistic uptime.
inline int64_t ticks_to_ns(int64_t ticks, int64_t freq) {
    if (freq <= 0) return 0;
    return (ticks / freq) * 1000000000LL + (ticks % freq) * 1000000000LL / freq;
}

// The pacer's wait (nvse_main.cpp wait_until_ns), [Pacing] Wait:
// - spin (default): Sleep whole ms to 1.5-2.5 ms before the deadline, then spin on QPC with
//   SwitchToThread / YieldProcessor. Keeping the main thread busy for the last ms keeps the AYN
//   Thor's governor from dropping the X3 core's clock or migrating the thread: in a fight A/B
//   'sleep' had 2-3x the late frames and half the headroom. With [Clock] FastQpc the spin's QPC
//   reads are cheap (37 ns).
// - sleep (experiments): NtDelayExecution until marginNs before the deadline, then spin with
//   YieldProcessor only. Under Wine a relative NtDelayExecution is a select() with microsecond
//   precision, so 250 us is margin enough; native Windows sleeps in timer ticks and keeps 2 ms.
enum class PaceWait : uint8_t { Spin, Sleep };
inline const char* pace_wait_name(PaceWait w) { return w == PaceWait::Sleep ? "sleep" : "spin"; }
inline bool parse_pace_wait(std::string_view s, PaceWait& out) {
    std::string v(s);
    for (auto& c : v) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
    if (v == "spin") out = PaceWait::Spin;
    else if (v == "sleep") out = PaceWait::Sleep;
    else return false;
    return true;
}
// Wait=spin: whole ms to Sleep() before spinning, floor(remaining ms - 1.5), only when more
// than 2 ms remain (0 = spin only).
inline int64_t pace_spin_sleep_ms(int64_t remainingNs) {
    if (!(remainingNs > 2000000 && remainingNs <= 250000000)) return 0;
    return (remainingNs - 1500000) / 1000000;
}
constexpr int64_t kPaceSpinMarginWineNs = 250000;
constexpr int64_t kPaceSpinMarginNativeNs = 2000000;
constexpr int64_t kPaceMinSleepNs = 50000;     // a shorter sleep costs more than it saves: spin
constexpr int64_t kPaceMaxWaitNs = 250000000;  // a deadline further out is ignored (never asked for)
inline bool pace_should_wait(int64_t remainingNs) { return remainingNs > 0 && remainingNs <= kPaceMaxWaitNs; }
// How long to sleep before spinning for a deadline remainingNs away (0 = spin only).
inline int64_t pace_sleep_ns(int64_t remainingNs, int64_t marginNs) {
    if (!pace_should_wait(remainingNs)) return 0;
    const int64_t sleepNs = remainingNs - marginNs;
    return sleepNs >= kPaceMinSleepNs ? sleepNs : 0;
}
// NtDelayExecution's interval: negative = relative, in 100 ns units (at least one).
inline int64_t nt_relative_interval(int64_t ns) {
    const int64_t units = ns / 100;
    return -(units > 0 ? units : 1);
}

// Counters for one perf window (~30 s), reset with it.
struct PaceStats {
    uint64_t frames = 0;     // frames that went through the pacer
    uint64_t waitedNs = 0;   // total time held back
    uint64_t maxWaitNs = 0;
    uint64_t late = 0;       // frames that arrived after their ideal start (repaying debt)
    uint64_t reanchors = 0;  // grid restarts: > 1 period behind, or after a >= 50 ms frame
};

class FramePacer {
public:
    static constexpr int64_t kReanchorFrameNs = 50000000;  // a frame this long is a load or a hitch

    // 0 turns pacing off; anything outside valid_frame_cap() too. A new rate starts a fresh grid
    // and a fresh stats window.
    void setRateHz(double hz) {
        if (!valid_frame_cap(hz) || hz == 0.0) {
            hz_ = 0.0;
            periodNs_ = 0;
        } else {
            hz_ = hz;
            periodNs_ = static_cast<int64_t>(std::llround(1e9 / hz));
        }
        anchored_ = false;
        stats_ = PaceStats{};
    }
    double rateHz() const { return hz_; }
    bool enabled() const { return periodNs_ > 0; }
    int64_t periodNs() const { return periodNs_; }

    // Top of a frame at nowNs: the time the frame may start. <= nowNs means start now.
    int64_t plan(int64_t nowNs) {
        planNow_ = nowNs;
        if (!enabled()) {
            next_ = nowNs;
            return nowNs;
        }
        const bool longFrame = anchored_ && nowNs - prevStart_ >= kReanchorFrameNs;
        const bool farBehind = anchored_ && nowNs > target_ + 2 * periodNs_;  // > 1 period past its slot
        if (!anchored_ || longFrame || farBehind) {
            if (anchored_) ++stats_.reanchors;
            anchored_ = true;
            next_ = nowNs;
            return nowNs;
        }
        next_ = target_ + periodNs_;
        const int64_t floorNs = prevStart_ + periodNs_ * 3 / 4;
        return (std::max)(next_, floorNs);  // parenthesized: <windows.h> without NOMINMAX defines max
    }

    // After the wait: the frame really started at startNs (>= the nowNs given to plan()).
    void started(int64_t startNs) {
        if (!enabled()) return;
        if (planNow_ > next_) ++stats_.late;
        const uint64_t waited = startNs > planNow_ ? static_cast<uint64_t>(startNs - planNow_) : 0;
        stats_.waitedNs += waited;
        if (waited > stats_.maxWaitNs) stats_.maxWaitNs = waited;
        ++stats_.frames;
        target_ = next_;
        prevStart_ = startNs;
    }

    const PaceStats& stats() const { return stats_; }
    void resetStats() { stats_ = PaceStats{}; }

private:
    double hz_ = 0.0;
    int64_t periodNs_ = 0;
    bool anchored_ = false;
    int64_t target_ = 0;     // ideal start of the last frame
    int64_t prevStart_ = 0;  // actual start of the last frame
    int64_t next_ = 0;       // ideal start of the frame being planned
    int64_t planNow_ = 0;
    PaceStats stats_;
};

// " | pace cap=59.748 avgWaitUs=2310 maxWaitUs=9120 late=3 reanchors=0", appended to the perf line
// while the cap is on.
inline std::string pace_summary(const FramePacer& p) {
    const PaceStats& s = p.stats();
    char b[160];
    std::snprintf(b, sizeof b, " | pace cap=%.3f avgWaitUs=%llu maxWaitUs=%llu late=%llu reanchors=%llu", p.rateHz(),
                  static_cast<unsigned long long>(s.frames ? s.waitedNs / s.frames / 1000 : 0),
                  static_cast<unsigned long long>(s.maxWaitNs / 1000), static_cast<unsigned long long>(s.late),
                  static_cast<unsigned long long>(s.reanchors));
    return b;
}

// spike.setFrameCap reply data: the cap now in effect (0 = off), the INI's value, and the current
// perf window's pacing counters.
inline nlohmann::json frame_cap_json(const FramePacer& p, double iniHz) {
    const PaceStats& s = p.stats();
    return nlohmann::json{{"hz", p.rateHz()},
                          {"enabled", p.enabled()},
                          {"periodUs", static_cast<double>(p.periodNs()) / 1000.0},
                          {"iniHz", iniHz},
                          {"frames", s.frames},
                          {"avgWaitUs", s.frames ? s.waitedNs / s.frames / 1000 : 0},
                          {"maxWaitUs", s.maxWaitNs / 1000},
                          {"late", s.late},
                          {"reanchors", s.reanchors}};
}

}  // namespace ttwds::game
