#pragma once
// Sampling slow-frame profiler: the portable, unit-tested core. Measurement only, off by default.
//
// A sampler thread (profiler_win.cpp) suspends the main thread about every 1 ms, reads its EIP and
// the top of its stack, resumes it, and pushes one ProfSample into a SpscRing. While the main thread
// is suspended the sampler must not allocate, log or take any lock (the main thread may hold the
// heap or loader lock), so the ring is preallocated and lock-free, and nothing here is called then.
//
// At the top of each main-loop call (after the frame pacer) the main thread drains the previous
// frame's samples. A frame of >= thresholdMs gets its own log line (rate-limited per 30 s window):
// per-module share, the top EIPs as module+RVA (FalloutNV.exe as an absolute VA), and, for samples
// outside FalloutNV.exe, the first stack dword inside FalloutNV.exe's .text ("exe-caller": who in
// the game called into d3d9 / ntdll / a plugin). Normal frames only feed a per-window module-share
// baseline to compare against.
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

// "FalloutNV.exe" -> "FalloutNV", "d3d9.dll" -> "d3d9" (only a trailing .exe / .dll is cut).
std::string module_display_name(std::string_view fileName);

struct ModuleRange {
    uint32_t base = 0;
    uint32_t size = 0;
    std::string name;  // display name
};

// Address -> loaded module, by binary search over the ranges captured at enable.
class ModuleMap {
public:
    // exeBase: FalloutNV.exe's base; [textBegin, textEnd) its .text (the whole image if unknown).
    void set(std::vector<ModuleRange> modules, uint32_t exeBase, uint32_t textBegin, uint32_t textEnd);
    // Index into the sorted ranges, -1 outside every module.
    int find(uint32_t addr) const;
    // Base of the module holding addr, 0 if none (the "?" bucket).
    uint32_t baseOf(uint32_t addr) const;
    // Display name for a module base; "?" for 0 or an unknown base.
    const std::string& nameOfBase(uint32_t base) const;
    bool inExe(uint32_t addr) const;
    bool inExeText(uint32_t addr) const { return addr >= textBegin_ && addr < textEnd_; }
    uint32_t textBegin() const { return textBegin_; }
    uint32_t textEnd() const { return textEnd_; }
    // "FalloutNV:0x00C3A1F0" (absolute VA), "d3d9+0x1A2B0" (RVA), "?:0x7BC41234".
    std::string label(uint32_t addr) const;
    size_t size() const { return mods_.size(); }

private:
    std::vector<ModuleRange> mods_;  // sorted by base
    uint32_t exeBase_ = 0, textBegin_ = 0, textEnd_ = 0;
};

// Sample counts for one frame or one window. Main thread only (allocates).
class ProfAggregate {
public:
    // detail=false: module shares only (normal-frame baseline); true adds EIPs and exe-callers.
    void add(const ProfSample& s, const ModuleMap& m, bool detail);
    void merge(const ProfAggregate& o);
    void reset() { *this = ProfAggregate{}; }

    uint64_t samples() const { return samples_; }
    uint64_t unknown() const { return unknown_; }
    uint64_t avgSuspendUs() const { return samples_ ? suspendSumNs_ / samples_ / 1000 : 0; }
    uint64_t maxSuspendUs() const { return suspendMaxNs_ / 1000; }

    // "FalloutNV 58% d3d9 21% ntdll 9% ? 2%": the top maxModules, then "other N%" for the rest.
    std::string moduleShares(const ModuleMap& m, size_t maxModules = 6) const;
    // "FalloutNV:0x00C3A1F0(14) d3d9+0x1A2B0(9)": most frequent EIPs, ties by address.
    std::string topEips(const ModuleMap& m, size_t n = 8) const;
    // "0x0086E2D0(12) 0x0086E1A4(5)": most frequent first exe .text stack dword of non-exe samples.
    std::string topExeCallers(size_t n = 8) const;

private:
    uint64_t samples_ = 0, unknown_ = 0, suspendSumNs_ = 0, suspendMaxNs_ = 0;
    std::unordered_map<uint32_t, uint64_t> modules_;  // module base (0 = "?") -> samples
    std::unordered_map<uint32_t, uint64_t> eips_;
    std::unordered_map<uint32_t, uint64_t> callers_;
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

// "prof: frame 87.3ms n=81 susp=42us | FalloutNV 58% d3d9 21% | eip ... | exe-caller ..."
std::string prof_frame_line(uint64_t frameUs, const ProfAggregate& a, const ModuleMap& m);
// "prof (30s): normal frames=1752 n=26310 susp=38us | FalloutNV 71% d3d9 12% ..."
std::string prof_normal_line(const char* reason, uint64_t frames, const ProfAggregate& a, const ModuleMap& m);
// "prof (30s): slow frames=45 (>=20ms) n=1012 susp=40us lines=10 dropped=35 | shares | eip | exe-caller"
std::string prof_slow_line(const char* reason, uint64_t frames, double thresholdMs, const ProfLineBudget& b,
                           const ProfAggregate& a, const ModuleMap& m);

// ThresholdMs: 1..1000.
constexpr double kProfThresholdMinMs = 1.0;
constexpr double kProfThresholdMaxMs = 1000.0;
bool valid_profile_threshold(double ms);

// What spike.profile reports.
struct ProfilerStatus {
    bool on = false;
    double thresholdMs = 20.0;
    uint64_t samples = 0;  // since the profiler was last turned on
    uint64_t avgSuspendUs = 0, maxSuspendUs = 0;
    uint64_t failures = 0;  // SuspendThread / GetThreadContext failures
    uint32_t intervalMs = 1;
    uint64_t dropped = 0;  // samples lost to a full ring
};
nlohmann::json profiler_status_json(const ProfilerStatus& s);

// The profiler as spike.profile sees it (profiler_win.cpp on Windows, a fake in tests).
class IProfilerControl {
public:
    virtual ~IProfilerControl() = default;
    // Applies whatever is set (threshold first, then on/off). nullptr on success, else the error
    // ("profiler failed to start"). Main thread only.
    virtual const char* configure(std::optional<bool> on, std::optional<double> thresholdMs) = 0;
    virtual ProfilerStatus status() const = 0;
};

// spike.profile: the threshold is checked first ("bad threshold"), then configure() runs; replies
// with the status. Shared by NvseGame and the test FakeGame.
proto::CommandResult profile_command(IProfilerControl* p, std::optional<bool> on, std::optional<double> thresholdMs);

}  // namespace ttwds::game
