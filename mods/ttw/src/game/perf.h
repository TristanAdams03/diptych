#pragma once
// Frame pacing counters for the main-loop handler (portable, unit-tested). One window covers
// ~30 s; nvse_main.cpp logs a summary line when the window had trouble, plus one line per
// hitch (a frame of >= kHitchUs), at most kMaxHitchLogs per window so a stuttering fight
// does not turn into a stream of writes to /sdcard.
#include <cstdint>
#include <string>

namespace ttwds::game {

struct PerfWindow {
    static constexpr uint64_t kSlow17Us = 17000;   // missed a 60 Hz frame
    static constexpr uint64_t kSlow33Us = 33000;   // below 30 FPS
    static constexpr uint64_t kSlow100Us = 100000; // visible freeze
    static constexpr uint64_t kHitchUs = 50000;    // logged one by one (rate-limited)
    static constexpr uint32_t kMaxHitchLogs = 8;

    uint64_t frames = 0, totalFrameUs = 0, maxFrameUs = 0;
    uint64_t slow17 = 0, slow33 = 0, slow100 = 0;
    uint64_t ticks = 0, totalTickUs = 0, maxTickUs = 0;
    uint32_t hitches = 0, hitchesLogged = 0;

    // One frame interval (main loop to main loop). True when it is a hitch to log now.
    bool addFrame(uint64_t frameUs);
    // The plugin's own time inside one main-loop call.
    void addTick(uint64_t tickUs);
    // Worth a log line: >= 1% of frames missed 60 Hz, any frame below 30 FPS, or a slow tick.
    bool troubled() const;
    // "perf (30s): frames=1790 avgFrameMs=16.8 slow17=12 slow33=1 slow100=0 maxFrameMs=41
    //  hitches=0 (0 logged) | plugin avgTick=85us maxTick=900us"
    std::string summary(const char* reason) const;
    void reset() { *this = PerfWindow{}; }
};

// "hitch: frameMs=73.4 pluginUs=120 cell=Megaton"
std::string hitch_line(uint64_t frameUs, uint64_t pluginUs, const char* cell);

}  // namespace ttwds::game
