#pragma once
// Frame pacing counters for the main-loop handler (portable, unit-tested). One window covers
// ~30 s; nvse_main.cpp logs a summary line when the window had trouble, plus one line per
// hitch (a frame of >= kHitchUs), at most kMaxHitchLogs per window so a stuttering fight
// does not turn into a stream of writes to /sdcard.
#include <cstddef>
#include <cstdint>
#include <string>

namespace ttwds::game {

struct PerfWindow {
    // Thresholds sit clear of the 16.67 ms cap: timer jitter around a 60 FPS limiter (worse
    // under FEX) puts hundreds of frames at 17.0x ms, which is noise, not a missed frame.
    static constexpr uint64_t kSlow20Us = 20000;   // clearly missed a 60 Hz frame
    static constexpr uint64_t kSlow25Us = 25000;   // below 40 FPS
    static constexpr uint64_t kSlow33Us = 33000;   // below 30 FPS
    static constexpr uint64_t kSlow100Us = 100000; // visible freeze
    static constexpr uint64_t kHitchUs = 50000;    // logged one by one (rate-limited)
    static constexpr uint32_t kMaxHitchLogs = 8;

    uint64_t frames = 0, totalFrameUs = 0, maxFrameUs = 0;
    uint64_t slow20 = 0, slow25 = 0, slow33 = 0, slow100 = 0;
    uint64_t ticks = 0, totalTickUs = 0, maxTickUs = 0;
    uint32_t hitches = 0, hitchesLogged = 0;

    // One frame interval (main loop to main loop). True when it is a hitch to log now.
    bool addFrame(uint64_t frameUs);
    // The plugin's own time inside one main-loop call.
    void addTick(uint64_t tickUs);
    // Worth a log line: >= 1% of frames over 20 ms, any frame below 30 FPS, or a slow tick.
    bool troubled() const;
    // "perf (30s): frames=1790 avgFrameMs=16.8 slow20=12 slow25=3 slow33=1 slow100=0 maxFrameMs=41
    //  hitches=0 (0 logged) | plugin avgTick=85us maxTick=900us"
    std::string summary(const char* reason) const;
    void reset() { *this = PerfWindow{}; }
};

// "hitch: frameMs=73.4 pluginUs=120 cell=Megaton [ext WastelandNV 1,-3]"
std::string hitch_line(uint64_t frameUs, uint64_t pluginUs, const char* cell);

// The location named on hitch and prof frame lines: "Megaton [ext WastelandNV 1,-3]" (exterior:
// worldspace EditorID and grid cell = floor(pos / 4096), FNV cells being 4096 units square; the
// grid is left out when the position is unusable), "Vault 101 [int]". A nameless exterior cell
// gives just the tag; "" when nothing is known. The cell name is cut first so the tag survives.
void location_label(char* out, size_t n, const char* cell, bool interior, const char* worldspace, float x,
                    float y);
// Read the location again for a log line? Not when it was read under kLocationFreshMs ago, so a prof
// frame line and a hitch line for the same frame share one read (a hitch is a >= 50 ms frame).
constexpr uint64_t kLocationFreshMs = 50;
inline bool location_refresh_due(uint64_t nowMs, uint64_t lastReadMs, bool everRead) {
    return !everRead || nowMs < lastReadMs || nowMs - lastReadMs >= kLocationFreshMs;
}

}  // namespace ttwds::game
