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

    // [Profiler] ThresholdMs, before the first main-loop call; qpcFreq from QueryPerformanceFrequency.
    void init(double thresholdMs, int64_t qpcFreq);
    // spike.profile / [Profiler] Mode=on. Turning on captures the main thread (call it there), the
    // module map and starts the sampler; turning off stops and joins it.
    const char* configure(std::optional<bool> turnOn, std::optional<double> newThresholdMs) override;
    ProfilerStatus status() const override;
    bool on() const;

    // The frame pacer marks its own wait, so those samples never count as game work.
    void setPaceWait(bool waiting);
    // Top of each main-loop call, after the pacer: attributes the previous frame's samples.
    void onFrame(int64_t nowNs);
    // Logs the window's normal-frame baseline and slow-frame summary (when on), then resets it.
    void flushWindow(const char* reason);
    // Exit game: stops the sampler thread.
    void shutdown();

    struct Impl;

private:
    std::unique_ptr<Impl> impl_;
};

}  // namespace ttwds::game
