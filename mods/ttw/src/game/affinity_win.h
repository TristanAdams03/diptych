#pragma once
// Windows glue of main-thread core control (game/affinity.h has the portable core). Everything
// here runs on the game main thread: SetThreadAffinityMask / SetThreadPriority act on
// GetCurrentThread(), so configure() and onFrame() must be called from there.
#include <cstdint>
#include <string>

#include "game/affinity.h"

namespace ttwds::game {

class Logger;

class MainThreadAffinity final : public IAffinityControl {
public:
    explicit MainThreadAffinity(Logger& log) : log_(log) {}

    // [Affinity] settings (already validated), before the first main-loop call. Nothing is applied
    // until onFrame() runs on the main thread.
    void init(uint32_t mask, uint32_t reapplyMs, ThreadPriority priority);
    // spike.setAffinity (main thread). mask 0 stops managing and restores the original mask.
    const char* configure(const AffinityChange& c) override;
    AffinityStatus status() const override;
    bool managing() const { return mask_ != 0; }

    // Each main-loop call, after the pacer: re-applies the mask when due (the vendor service
    // overwrites it) and records which CPU the main thread is on.
    void onFrame(uint64_t nowMs);
    // " | cpu 3:31% ..." for the perf line (empty with no frames); resetWindow() starts a new one.
    std::string windowSummary() const { return hist_.summary(); }
    void resetWindow() { hist_.reset(); }

private:
    // Sets mask_ on the main thread. expected: the mask we set last time, so a different previous
    // mask means someone else rewrote it.
    void apply(uint64_t nowMs, uint32_t expected);
    void applyPriority();
    void restore();

    Logger& log_;
    uint32_t mask_ = 0, iniMask_ = 0, reapplyMs_ = 1000;
    ThreadPriority priority_ = ThreadPriority::Normal;
    bool priorityPending_ = false;  // an INI priority waits for the first main-loop call
    bool attempted_ = false;    // apply() ran since we started managing (paces re-applies)
    bool everApplied_ = false;  // ... and succeeded at least once (originalMask_ is valid)
    uint32_t originalMask_ = 0;
    uint64_t lastApplyMs_ = 0;
    uint64_t applies_ = 0, failures_ = 0, rewrites_ = 0;
    bool failureLogged_ = false;
    uint32_t lastCpu_ = 0;
    CpuHistogram hist_;
};

}  // namespace ttwds::game
