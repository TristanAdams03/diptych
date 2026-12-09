#pragma once
// Main-thread core control and CPU telemetry: the portable, unit-tested core ([Affinity],
// spike.setAffinity). affinity_win.cpp applies it on the game main thread.
//
// Why: on the AYN Thor a vendor service rewrites the affinity of every game thread every few
// seconds (rotating masks that leave out one or two of cores 5/6/7), and EAS keeps [FNV] Main on
// cores 3/4/6, almost never on the 3.19 GHz prime core 7. The plugin can pin the main thread to a
// mask of its own (e.g. 0x80 = core 7) and re-apply it every ReapplyMs, because the service keeps
// overwriting it. Off (MainMask=0) by default. Which CPU the main thread actually ran on is sampled
// once per frame either way, for the 30 s perf line.
#include <cstdint>
#include <optional>
#include <string>
#include <string_view>

#include <nlohmann/json.hpp>

#include "proto/game_iface.h"

namespace ttwds::game {

// "0x80", "0X80", "128", "0": a Windows CPU mask (a 32-bit process sees at most 32 CPUs).
bool parse_cpu_mask(std::string_view text, uint32_t& out);
// 0x80 -> "0x80", 0 -> "0x0".
std::string cpu_mask_hex(uint32_t mask);
inline bool cpu_in_mask(uint32_t cpu, uint32_t mask) { return cpu < 32 && ((mask >> cpu) & 1u) != 0; }

// ReapplyMs: whole ms, 100..10000.
constexpr uint32_t kReapplyMinMs = 100;
constexpr uint32_t kReapplyMaxMs = 10000;
bool valid_reapply_ms(double ms);

// Apply the mask now? Straight away on the first try, then every reapplyMs (a failed try waits too,
// so a refused mask is retried once a period, not every frame).
inline bool reapply_due(uint64_t nowMs, uint64_t lastApplyMs, uint32_t reapplyMs, bool attempted) {
    return !attempted || nowMs < lastApplyMs || nowMs - lastApplyMs >= reapplyMs;
}

enum class ThreadPriority : uint8_t { Normal, Highest };
const char* thread_priority_name(ThreadPriority p);  // "normal" / "highest"
bool parse_thread_priority(std::string_view s, ThreadPriority& out);  // case-insensitive

// Which CPU the main thread was on, once per frame, over one perf window.
struct CpuHistogram {
    static constexpr uint32_t kMaxCpus = 8;  // the Thor's 8 cores; anything above lands in "8+"

    uint64_t frames = 0;
    uint64_t counts[kMaxCpus] = {};
    uint64_t beyond = 0;         // CPU >= kMaxCpus
    uint64_t managedFrames = 0;  // frames while the plugin managed the mask
    uint64_t stolen = 0;         // ... spent on a CPU outside that mask (the vendor service won)
    uint64_t rewrites = 0;       // re-applies that found the mask changed behind our back

    // One frame's CPU; mask != 0 while the plugin manages the thread.
    void add(uint32_t cpu, uint32_t mask);
    // " | cpu 3:31% 4:22% 6:45% 7:2%", plus " stolen=N rewritten=M" when managed this window;
    // "" with no frames.
    std::string summary() const;
    void reset() { *this = CpuHistogram{}; }
};

// What spike.setAffinity reports.
struct AffinityStatus {
    uint32_t mask = 0;  // 0 = not managing
    uint32_t reapplyMs = 1000;
    ThreadPriority priority = ThreadPriority::Normal;
    uint32_t originalMask = 0;  // the main thread's mask before our first apply (0 = never applied)
    uint32_t iniMask = 0;
    uint64_t applies = 0, failures = 0, rewrites = 0;
    uint32_t cpu = 0;  // the CPU the main thread was on last frame
};
nlohmann::json affinity_status_json(const AffinityStatus& s);

// A validated spike.setAffinity request: only the fields present change.
struct AffinityChange {
    std::optional<uint32_t> mask;  // 0 = stop managing and restore the original mask
    std::optional<uint32_t> reapplyMs;
    std::optional<ThreadPriority> priority;
};

class IAffinityControl {
public:
    virtual ~IAffinityControl() = default;
    // Main thread only. nullptr on success, else the client-facing error (nothing changed then).
    virtual const char* configure(const AffinityChange& c) = 0;
    virtual AffinityStatus status() const = 0;
};

// spike.setAffinity: every field is validated first ("bad mask", "bad reapply", "bad priority";
// nothing is applied then), then configure() runs; replies with the status. Shared by NvseGame
// and the test FakeGame.
proto::CommandResult affinity_command(IAffinityControl* a, const proto::AffinityArgs& args);

}  // namespace ttwds::game
