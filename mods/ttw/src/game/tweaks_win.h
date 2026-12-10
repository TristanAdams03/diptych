#pragma once
// Windows glue of the live tweaks (game/tweaks.h has the list, the bytes and the why). Main thread
// only: NVSEPlugin_Load, the PostLoadGame message and spike.setTweak all run there.
#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

#include "game/auto_mode.h"
#include "game/tweaks.h"

namespace ttwds::game {

class Logger;
class FastClock;

class TweakControl final : public ITweakControl {
public:
    TweakControl(Logger& log, FastClock& clock) : log_(log), clock_(clock) {}

    // Called before a tweak actually changes state (nvse_main closes the perf window there, so
    // each 30 s window measures one configuration).
    void setBeforeChange(void (*fn)(const char* reason)) { beforeChange_ = fn; }

    // NVSEPlugin_Load, after FastClock::start: identifies every patch site byte for byte (and logs
    // what it found), then applies the INI's choices. dinputNoPump only arms at the first
    // PostLoadGame.
    struct Init {
        AutoMode nopDinputPoll = AutoMode::Auto;
        bool noDinputPump = false;
        bool d3d9TebThreadId = false;
        bool underWine = false;
    };
    void init(const Init& in);
    void onPostLoadGame();

    const char* set(Tweak t, bool on) override;
    TweakStatus status() const override;

private:
    struct Site {
        uint8_t* at = nullptr;
        uint8_t original[8] = {};
        uint8_t patched[8] = {};
        size_t n = 0;
    };
    struct CodePatch {
        const char* name = "";
        std::vector<Site> sites;
        bool ready = false;      // identified: every site holds the original or the patched bytes
        bool needsJit = false;   // other threads may run it: ARM64 hosts only
        std::string note;        // why not ready
        bool on() const;
    };
    void identifyPollNop();
    void identifyTebTid();
    void identifyNoPump();
    // Writes every site (or none): nullptr on success or when already so, else the error.
    const char* apply(CodePatch& p, bool on);
    const char* setCode(CodePatch& p, Tweak t, bool on);
    void changing(Tweak t, bool from, bool to, const char* source);

    Logger& log_;
    FastClock& clock_;
    void (*beforeChange_)(const char*) = nullptr;
    bool arm64_ = false;
    bool postLoadSeen_ = false;
    bool noPumpPending_ = false;  // on asked for before the first PostLoadGame
    CodePatch pollNop_, tebTid_, noPump_;
};

}  // namespace ttwds::game
