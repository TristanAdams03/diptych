#pragma once
// Windows glue of the sampling slow-frame profiler (game/profiler.h has the portable core).
// Everything here runs on the game main thread except the sampler thread inside profiler_win.cpp.
#include <cstdint>
#include <memory>
#include <optional>

#include "game/profiler.h"

namespace ttwds::game {

class Logger;

class SamplingProfiler final : public IProfilerControl {
public:
    explicit SamplingProfiler(Logger& log);
    ~SamplingProfiler() override;  // never runs: nvse_main.cpp leaks the instance (no join at exit)

    // [Profiler] settings (already validated), before the first main-loop call; qpcFreq from
    // QueryPerformanceFrequency.
    void init(double thresholdMs, double armMs, uint32_t sampleMs, bool continuous, int64_t qpcFreq);
    // spike.profile / [Profiler] Mode. Turning on captures the main thread (call it there), the
    // module map and starts the sampler; turning off stops and joins it. Settings change live.
    const char* configure(const ProfilerChange& c) override;
    ProfilerStatus status() const override;
    bool on() const;

    // The frame pacer marks its own wait, so those samples never count as game work.
    void setPaceWait(bool waiting);
    // Top of each main-loop call, after the pacer: publishes the new frame's start (hitch mode arms
    // on it) and attributes the previous frame's samples. paceUs: the pacer's wait just now;
    // pluginUs: the plugin's own work in that frame; location: called only when a frame line is
    // written, for the location it names (nullptr = none).
    void onFrame(int64_t nowNs, uint64_t paceUs, uint64_t pluginUs, const char* (*location)());
    // Logs the window's normal-frame baseline and slow-frame summary (when on), then resets it.
    void flushWindow(const char* reason);
    // Exit game: stops the sampler thread.
    void shutdown();

    struct Impl;

private:
    std::unique_ptr<Impl> impl_;
};

}  // namespace ttwds::game
