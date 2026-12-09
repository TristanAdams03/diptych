#pragma once
// Sampling slow-frame profiler: the portable, unit-tested core. Measurement only, off by default.
//
// A sampler thread (profiler_win.cpp) suspends the main thread, reads its EIP and the top of its
// stack, resumes it, and pushes one ProfSample into a SpscRing. While the main thread is suspended
// the sampler must not allocate, log or take any lock (the main thread may hold the heap or loader
// lock), so the ring is preallocated and lock-free, and nothing here is called then.
//
// Two modes. Under Wine+FEX one suspend + GetThreadContext costs ~0.4-0.65 ms (max 16-28 ms), so
// sampling every frame perturbs the frames being measured:
// - hitch (the default for Mode=on): the main thread publishes each frame's start; the sampler only
//   reads that every 2 ms and starts suspending once the current frame has already run >= ArmMs,
//   every SampleMs until the frame ends. Normal frames cost nothing.
// - continuous: a sample every 1 ms whatever the frame; also gives a normal-frame baseline.
//
// At the top of each main-loop call (after the frame pacer) the main thread drains the previous
// frame's samples. A frame of >= thresholdMs with samples gets its own log line (rate-limited per
// 30 s window): per-module share, the top EIPs as module+RVA (FalloutNV.exe as an absolute VA), the
// first stack dword inside FalloutNV.exe's .text for samples outside the exe ("exe-caller"), and,
// for samples parked in the WoW64/FEX host-call trampoline (EIP below 0x10100 or in no module), the
// first return address in any module plus the first in the exe ("host-call").
#include <array>
#include <atomic>
#include <cstdint>
#include <optional>
#include <string>
#include <string_view>
#include <unordered_map>
#include <vector>

#include <nlohmann/json.hpp>

#include "proto/game_iface.h"

namespace ttwds::game {

constexpr uint32_t kProfStackDwords = 16;

struct ProfSample {
    static constexpr uint8_t kPaceWait = 1;  // the main thread was in the frame pacer's own wait

    int64_t tNs = 0;          // when the main thread was suspended (QPC ns)
    uint32_t suspendNs = 0;   // how long it stayed suspended for this sample
    uint32_t eip = 0;
    uint8_t flags = 0;
    uint8_t nStack = 0;       // valid dwords in stack[], from [Esp] upwards
    uint32_t stack[kProfStackDwords] = {};
};

// Single-producer (sampler thread) / single-consumer (main thread) ring. push() never allocates,
// blocks or takes a lock: when full it drops the new sample and counts it.
template <typename T, uint32_t N>
class SpscRing {
    static_assert(N > 0 && (N & (N - 1)) == 0, "N must be a power of two");

public:
    bool push(const T& v) {
        const uint32_t h = head_.load(std::memory_order_relaxed);
        if (h - tail_.load(std::memory_order_acquire) >= N) {
            dropped_.fetch_add(1, std::memory_order_relaxed);
            return false;
        }
        buf_[h & (N - 1)] = v;
        head_.store(h + 1, std::memory_order_release);
        return true;
    }
    // Consumer: the oldest sample, or nullptr when empty. Valid until pop().
    const T* front() const {
        const uint32_t t = tail_.load(std::memory_order_relaxed);
        if (t == head_.load(std::memory_order_acquire)) return nullptr;
        return &buf_[t & (N - 1)];
    }
    void pop() { tail_.store(tail_.load(std::memory_order_relaxed) + 1, std::memory_order_release); }
    // Consumer: drops everything queued.
    void clear() { tail_.store(head_.load(std::memory_order_acquire), std::memory_order_release); }
    uint32_t dropped() const { return dropped_.load(std::memory_order_relaxed); }
    void resetDropped() { dropped_.store(0, std::memory_order_relaxed); }

private:
    std::array<T, N> buf_{};
    std::atomic<uint32_t> head_{0};
    std::atomic<uint32_t> tail_{0};
    std::atomic<uint32_t> dropped_{0};
};

// ---- modes and the sampler's schedule (pure, shared by profiler_win.cpp and the tests) ----

enum class ProfMode : uint8_t { Hitch, Continuous };
const char* prof_mode_name(ProfMode m);  // "hitch" / "continuous"
// The command's "mode": "hitch" or "continuous" only.
bool parse_prof_mode(std::string_view s, ProfMode& out);

constexpr uint32_t kProfHitchTickMs = 2;            // hitch mode: how often an idle sampler looks
constexpr uint32_t kProfContinuousMs = 1;
constexpr uint32_t kProfBackoffMs = 4;              // after a suspend over 2 ms
constexpr int64_t kProfBackoffSuspendNs = 2000000;
constexpr int64_t kProfMaxArmedNs = 2000000000;     // a "frame" this long is a load screen: leave it alone

// Hitch mode: sample now? Only while the frame that started at frameStartNs (0 = none published
// yet) has run at least armNs, and not yet kProfMaxArmedNs.
inline bool hitch_should_sample(int64_t frameStartNs, int64_t nowNs, int64_t armNs) {
    if (frameStartNs <= 0 || nowNs < frameStartNs) return false;
    const int64_t ran = nowNs - frameStartNs;
    return ran >= armNs && ran < kProfMaxArmedNs;
}

// How long the sampler sleeps before its next look: continuous 1 ms; hitch SampleMs while armed,
// else the 2 ms tick; never under 4 ms once a suspend has taken over 2 ms.
inline uint32_t prof_sleep_ms(ProfMode mode, bool armed, uint32_t sampleMs, bool backoff) {
    uint32_t ms = mode == ProfMode::Continuous ? kProfContinuousMs : (armed ? sampleMs : kProfHitchTickMs);
    if (backoff && ms < kProfBackoffMs) ms = kProfBackoffMs;
    return ms;
}

// ---- modules ----

// "FalloutNV.exe" -> "FalloutNV", "d3d9.dll" -> "d3d9" (only a trailing .exe / .dll is cut).
std::string module_display_name(std::string_view fileName);

struct ModuleRange {
    uint32_t base = 0;
    uint32_t size = 0;
    std::string name;  // display name
    // Executable sections, [codeBegin, codeEnd); both 0 = unknown, the whole image counts as code.
    uint32_t codeBegin = 0, codeEnd = 0;
};

// EIPs below this are the WoW64/FEX host-call trampoline (0x00010000 / 0x00010002 under FEX).
constexpr uint32_t kHostCallEipEnd = 0x00010100;
// ProfAggregate module key of the trampoline bucket ("host-call"); no module is based at 1.
constexpr uint32_t kHostCallKey = 1;

// Address -> loaded module, by binary search over the ranges captured at enable.
class ModuleMap {
public:
    // exeBase: FalloutNV.exe's base; [textBegin, textEnd) its .text (the whole image if unknown).
    void set(std::vector<ModuleRange> modules, uint32_t exeBase, uint32_t textBegin, uint32_t textEnd);
    // Index into the sorted ranges, -1 outside every module.
    int find(uint32_t addr) const;
    // Base of the module holding addr, 0 if none (the "?" bucket).
    uint32_t baseOf(uint32_t addr) const;
    // Display name for a module base; "?" for 0 or an unknown base, "host-call" for kHostCallKey.
    const std::string& nameOfBase(uint32_t base) const;
    bool inExe(uint32_t addr) const;
    bool inExeText(uint32_t addr) const { return addr >= textBegin_ && addr < textEnd_; }
    // In an executable section of any module: a plausible return address.
    bool inCode(uint32_t addr) const;
    uint32_t textBegin() const { return textBegin_; }
    uint32_t textEnd() const { return textEnd_; }
    // "FalloutNV:0x00C3A1F0" (absolute VA), "d3d9+0x1A2B0" (RVA), "?:0x7BC41234".
    std::string label(uint32_t addr) const;
    size_t size() const { return mods_.size(); }

private:
    std::vector<ModuleRange> mods_;  // sorted by base
    uint32_t exeBase_ = 0, textBegin_ = 0, textEnd_ = 0;
};

// A sample parked outside real code: in the WoW64/FEX host-call trampoline or in no known module.
bool is_host_call(uint32_t eip, const ModuleMap& m);

// ---- aggregation and lines ----

// Sample counts for one frame or one window. Main thread only (allocates).
class ProfAggregate {
public:
    // detail=false: module shares only (normal-frame baseline); true adds EIPs and callers.
    void add(const ProfSample& s, const ModuleMap& m, bool detail);
    void merge(const ProfAggregate& o);
    void reset() { *this = ProfAggregate{}; }

    uint64_t samples() const { return samples_; }
    uint64_t unknown() const { return unknown_; }  // in no module and not the trampoline
    uint64_t avgSuspendUs() const { return samples_ ? suspendSumNs_ / samples_ / 1000 : 0; }
    uint64_t maxSuspendUs() const { return suspendMaxNs_ / 1000; }

    // "FalloutNV 58% host-call 21% d3d9 9% ? 2%": the top maxModules, then "other N%" for the rest.
    std::string moduleShares(const ModuleMap& m, size_t maxModules = 6) const;
    // "FalloutNV:0x00C3A1F0(14) d3d9+0x1A2B0(9)": most frequent EIPs, ties by address.
    std::string topEips(const ModuleMap& m, size_t n = 8) const;
    // "0x0086E2D0(12) 0x0086E1A4(5)": most frequent first exe .text stack dword of non-exe samples.
    std::string topExeCallers(size_t n = 8) const;
    // Host-call samples by (first return address in any module, first in the exe):
    // "d3d9+0x1A2B0/exe:0x0086E2D0(9) exe:0x00C3A1F0(4) ?/exe:0x00401234(1)".
    std::string topHostCallers(const ModuleMap& m, size_t n = 8) const;

private:
    uint64_t samples_ = 0, unknown_ = 0, suspendSumNs_ = 0, suspendMaxNs_ = 0;
    std::unordered_map<uint32_t, uint64_t> modules_;  // module base (0 = "?", 1 = host-call) -> samples
    std::unordered_map<uint32_t, uint64_t> eips_;
    std::unordered_map<uint32_t, uint64_t> callers_;
    std::unordered_map<uint64_t, uint64_t> hostCallers_;  // (anyCaller << 32) | exeCaller, 0 = none
};

// Per-window cap on slow-frame lines: at most kMaxLines, of which at most kMaxMinorLines for
// frames under kMajorUs, so a stream of 20-25 ms frames can never crowd out the hitches.
struct ProfLineBudget {
    static constexpr uint32_t kMaxLines = 12;
    static constexpr uint32_t kMaxMinorLines = 4;
    static constexpr uint64_t kMajorUs = 50000;

    uint32_t lines = 0, minorLines = 0, dropped = 0;
    bool take(uint64_t frameUs);
    void reset() { *this = ProfLineBudget{}; }
};

// What the main thread knows about the frame besides its samples.
struct ProfFrameInfo {
    uint64_t frameUs = 0;
    uint64_t paceUs = 0;    // the frame pacer's wait at the end of the frame
    uint64_t pluginUs = 0;  // the plugin's own main-loop work inside the frame
    const char* cell = nullptr;  // location label, perf.h location_label ("" or null = unknown)
};

// "prof: frame 87.3ms n=81 susp=42us pace=0us plugin=85us cell=Megaton | FalloutNV 58% d3d9 21% |
//  eip ... | exe-caller ... | host-call ..."
std::string prof_frame_line(const ProfFrameInfo& f, const ProfAggregate& a, const ModuleMap& m);
// Continuous mode: "prof (30s): normal frames=1752 n=26310 susp=38us | FalloutNV 71% d3d9 12% ..."
std::string prof_normal_line(const char* reason, uint64_t frames, const ProfAggregate& a, const ModuleMap& m);
// Hitch mode: "prof (30s): hitch arm=25ms every 2ms frames=1790 slow=45 (>=20ms) sampled=12"
std::string prof_hitch_line(const char* reason, double armMs, uint32_t sampleMs, uint64_t frames, uint64_t slowFrames,
                            double thresholdMs, uint64_t sampledSlowFrames);
// "prof (30s): slow frames=45 (>=20ms) n=1012 susp=40us lines=10 dropped=35 | shares | eip | ..."
std::string prof_slow_line(const char* reason, uint64_t frames, double thresholdMs, const ProfLineBudget& b,
                           const ProfAggregate& a, const ModuleMap& m);

// ---- control ----

// ThresholdMs and ArmMs: 1..1000; SampleMs: whole ms, 1..50.
constexpr double kProfThresholdMinMs = 1.0;
constexpr double kProfThresholdMaxMs = 1000.0;
constexpr uint32_t kProfSampleMaxMs = 50;
bool valid_profile_threshold(double ms);
bool valid_profile_arm(double ms);
bool valid_profile_sample(double ms);

// What spike.profile reports.
struct ProfilerStatus {
    bool on = false;
    ProfMode mode = ProfMode::Hitch;
    double thresholdMs = 20.0;
    double armMs = 25.0;
    uint32_t sampleMs = 2;
    uint64_t samples = 0;  // since the profiler was last turned on
    uint64_t avgSuspendUs = 0, maxSuspendUs = 0;
    uint64_t failures = 0;  // SuspendThread / GetThreadContext failures
    uint32_t intervalMs = 2;  // the sampling interval now in force (back-off included)
    uint64_t dropped = 0;  // samples lost to a full ring
};
nlohmann::json profiler_status_json(const ProfilerStatus& s);

// A validated spike.profile request: only the fields present change.
struct ProfilerChange {
    std::optional<bool> on;
    std::optional<ProfMode> mode;
    std::optional<double> thresholdMs, armMs;
    std::optional<uint32_t> sampleMs;
};

// The profiler as spike.profile sees it (profiler_win.cpp on Windows, a fake in tests).
class IProfilerControl {
public:
    virtual ~IProfilerControl() = default;
    // Applies the settings first, then on/off. nullptr on success, else the error ("profiler
    // failed to start"). Main thread only.
    virtual const char* configure(const ProfilerChange& c) = 0;
    virtual ProfilerStatus status() const = 0;
};

// spike.profile: every field is validated first ("bad mode", "bad threshold", "bad arm",
// "bad sample interval"; nothing is applied then), then configure() runs; replies with the
// status. Shared by NvseGame and the test FakeGame.
proto::CommandResult profile_command(IProfilerControl* p, const proto::ProfileArgs& args);

}  // namespace ttwds::game
