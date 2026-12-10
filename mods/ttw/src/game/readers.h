#pragma once
// Engine-backed IGame for FNV 1.4.0.525 under xNVSE (Windows/MSVC only).
//
// Rules (global constraints):
// - every method runs on the game main thread, inside the kMessage_MainGameLoop handler
//   (or another xNVSE message handler, which xNVSE also dispatches on the main thread);
// - no TESForm*/TESObjectREFR* survives a call: we keep FormIDs and re-resolve each read;
// - every engine read runs under a hardware-exception guard and yields null on failure;
// - no writes to game memory, no hooks. The only "action" path is the xNVSE console.
#include <cstdint>
#include <optional>
#include <string>
#include "proto/game_iface.h"

struct NVSEConsoleInterface;

namespace ttwds::game::engine {
struct WorldRead;
}

namespace ttwds::game {

class Logger;
class FramePacer;
class IProfilerControl;
class IAffinityControl;
class ITweakControl;

class NvseGame : public proto::IGame {
public:
    explicit NvseGame(Logger& log) : log_(log) {}

    void setConsole(NVSEConsoleInterface* console) { console_ = console; }
    void setMainThread(uint32_t tid) { mainTid_ = tid; }

    // Lifecycle, from the xNVSE message handler (main thread).
    void onPostLoadGame(bool ok);
    void onNewGame();
    void onPreLoadGame();
    void onExitToMainMenu();
    // Load-order index of TaleOfTwoWastelands.esm, -1 if absent or unreadable.
    int ttwModIndex();
    // Location label for hitch and prof frame lines (perf.h location_label; "" when unknown or
    // no save is loaded). Called only when such a line is about to be written, so other frames pay
    // nothing: one guarded world read (own fault bit kLocation, a few us; the first read's cost is
    // logged, and any read over 50 us once), skipped when the snapshot or an earlier line read the
    // location under kLocationFreshMs ago. No app subscriber needed. Main thread only.
    const char* location(uint64_t nowMs);
    // spike.setFrameCap reads [pacer] (the main loop's) and changes its rate through [apply], which
    // nvse_main.cpp uses to close the perf window first so no window mixes two caps. [iniHz] is the
    // [Pacing] FrameCapHz the plugin started with.
    void setPacer(const FramePacer* pacer, void (*apply)(double hz), double iniHz) {
        pacer_ = pacer;
        applyFrameCap_ = apply;
        iniFrameCapHz_ = iniHz;
    }
    // spike.profile drives the sampling profiler (profiler_win.h) through this.
    void setProfiler(IProfilerControl* profiler) { profiler_ = profiler; }
    // spike.setAffinity drives main-thread core control (affinity_win.h) through this.
    void setAffinityControl(IAffinityControl* affinity) { affinity_ = affinity; }
    // spike.setTweak switches the runtime patches (tweaks_win.h) through this.
    void setTweakControl(ITweakControl* tweaks) { tweaks_ = tweaks; }

    bool saveLoaded() override { return loaded_; }
    const char* blockedReason() override;
    proto::SpikeSnapshot snapshot(int64_t frame, int64_t ms) override;
    proto::CommandResult equipFirstWeapon() override;
    proto::CommandResult dumpWorld() override;
    proto::CommandResult getInventory() override;
    proto::CommandResult equipItem(const std::string& formIdHex) override;
    proto::CommandResult getCharacter() override;
    proto::CommandResult getQuests() override;
    proto::CommandResult runAction(const std::string& action) override;
    proto::CommandResult setActiveQuest(const std::string& formIdHex) override;
    proto::CommandResult setFrameCap(std::optional<double> hz) override;
    proto::CommandResult profile(const proto::ProfileArgs& args) override;
    proto::CommandResult setAffinity(const proto::AffinityArgs& args) override;
    proto::CommandResult setTweak(const proto::TweakArgs& args) override;

    // Readers that faulted once are switched off for the rest of the session.
    static constexpr uint32_t kHealth = 1u << 0, kHardcore = 1u << 1, kGlobals = 1u << 2,
                              kWorld = 1u << 3, kColors = 1u << 4, kInventory = 1u << 5,
                              kScan = 1u << 6, kModIndex = 1u << 7,
                              kDoorWs = 1u << 8, kConsole = 1u << 9, kMenu = 1u << 10,
                              kAp = 1u << 11, kRads = 1u << 12, kWeight = 1u << 13,
                              kLevel = 1u << 14, kNeeds = 1u << 15,
                              kLimbs = 1u << 16, kStats = 1u << 17, kSnapInv = 1u << 18,
                              kChar = 1u << 19, kQuests = 1u << 20, kRadio = 1u << 21,
                              kMarkers = 1u << 22, kRep = 1u << 23,
                              kSetQuest = 1u << 24, kLocation = 1u << 25;

private:
    bool onMainThread() const;
    bool guarded(uint32_t bit, const char* what, void (*fn)(void*), void* ctx);
    proto::CommandResult runEquipConsole(uint32_t formId, const char* name, const char* kind,
                                         bool includeKind, bool unequip, bool includeEquipped);
    void dropState(const char* why);
    void scanGlobals();
    // Interior only: worldspace via the last exterior door (low confidence, own fault bit).
    void resolveInteriorWorldspace(engine::WorldRead& w);

    Logger& log_;
    NVSEConsoleInterface* console_ = nullptr;
    const FramePacer* pacer_ = nullptr;
    void (*applyFrameCap_)(double) = nullptr;
    double iniFrameCapHz_ = 0.0;
    IProfilerControl* profiler_ = nullptr;
    IAffinityControl* affinity_ = nullptr;
    ITweakControl* tweaks_ = nullptr;
    uint32_t mainTid_ = 0;
    bool loaded_ = false;
    // FormIDs (never pointers) of the TTW and calendar globals; 0 = not present.
    uint32_t dcId_ = 0, nvId_ = 0, hourId_ = 0, dayId_ = 0, monthId_ = 0, yearId_ = 0;
    uint32_t disabled_ = 0;
    uint32_t lastColorsRaw_[5] = {};
    bool colorsLogged_ = false;
    bool firstSnapshotLogged_ = false;
    // Last location label: refreshed by snapshot() (with a subscriber) and location() (log lines).
    void setLocation(const engine::WorldRead& w, uint64_t nowMs);
    char location_[128] = {};
    uint64_t locationMs_ = 0;  // GetTickCount64 of the last read
    bool locationRead_ = false;  // read since the save loaded (locationMs_ is valid)
    bool locationCostLogged_ = false, locationSlowLogged_ = false;
};

}  // namespace ttwds::game
