#pragma once
#include <array>
#include <cstdint>
#include <optional>
#include <string>
#include <nlohmann/json.hpp>

namespace ttwds::proto {

struct LimbState {
    int head = 100, torso = 100, lArm = 100, rArm = 100, lLeg = 100, rLeg = 100;
};

struct SpikeSnapshot {
    int64_t frame = 0;
    int64_t ms = 0;
    bool saveLoaded = false;
    std::optional<float> hp, hpMax;
    std::optional<float> ap, apMax, rads, weight, carryMax;
    std::optional<int> level;
    std::optional<bool> hardcore, interior;
    std::optional<float> h2o, fod, slp;
    std::optional<float> dt, dr;
    std::optional<int> karma, xp, caps;
    std::optional<std::string> equippedWeapon, activeQuest, gameTime;
    std::optional<float> equippedWeaponCondition;
    std::optional<std::string> equippedWeaponAmmo;
    std::optional<int> equippedWeaponAmmoCount, equippedWeaponClip;
    std::optional<LimbState> limbs;
    std::optional<int> inDC, inNV;
    std::optional<std::string> worldspace, cell;
    std::optional<std::array<float, 3>> pos;
    std::optional<float> rotZ;
    std::optional<std::string> radioStation;
    std::optional<int> radioPower;
    std::optional<int64_t> snapUs;
    std::optional<std::array<std::array<int, 3>, 5>> colors;  // hudMain,hudAlt,terminal,pipboy,menu
};

struct CommandResult {
    bool ok = false;
    std::string error;
    nlohmann::json data;  // null when absent
};

// spike.profile's args as sent; absent or null fields are nullopt (keep). The game layer validates
// the values (game/profiler.h profile_command).
struct ProfileArgs {
    std::optional<bool> on;
    std::optional<std::string> mode;  // "hitch" | "continuous"
    std::optional<double> thresholdMs, armMs, sampleMs;
};

// spike.setAffinity's args as sent; absent or null fields are nullopt (keep). mask arrives as text
// (a JSON integer in decimal, or a string such as "0x80"); the game layer validates everything
// (game/affinity.h affinity_command).
struct AffinityArgs {
    std::optional<std::string> mask;
    std::optional<double> reapplyMs;
    std::optional<std::string> priority;  // "normal" | "highest"
};

// spike.setTweak's args as sent: no name = status only; a name comes with on (both or neither,
// checked by the dispatcher). The game layer checks the name (game/tweaks.h tweak_command).
struct TweakArgs {
    std::optional<std::string> name;  // "fastQpc" | "fastTgt" | "dinputPollNop"
    std::optional<bool> on;
};

class IGame {
public:
    virtual ~IGame() = default;
    virtual bool saveLoaded() = 0;
    // Why actions must not run right now ("in menu", "loading"), or nullptr when clear.
    // Read-only commands (dumpWorld, getInventory, getCharacter, getQuests) ignore it.
    virtual const char* blockedReason() = 0;
    virtual SpikeSnapshot snapshot(int64_t frame, int64_t ms) = 0;
    virtual CommandResult equipFirstWeapon() = 0;
    virtual CommandResult dumpWorld() = 0;
    virtual CommandResult getInventory() { return {false, "unknown command", nullptr}; }
    virtual CommandResult equipItem(const std::string&) { return {false, "unknown command", nullptr}; }
    virtual CommandResult getCharacter() { return {false, "unknown command", nullptr}; }
    virtual CommandResult getQuests() { return {false, "unknown command", nullptr}; }
    virtual CommandResult runAction(const std::string&) { return {false, "unknown command", nullptr}; }
    // Make a running, not completed quest the active one. formIdHex: 1..8 hex digits.
    virtual CommandResult setActiveQuest(const std::string&) { return {false, "unknown command", nullptr}; }
    // Main-loop frame cap (spike.setFrameCap): a value sets it (0 = off), nullopt only reports.
    // Needs no save and is never blocked: it touches the plugin's pacer, not the game.
    virtual CommandResult setFrameCap(std::optional<double>) { return {false, "unknown command", nullptr}; }
    // Sampling slow-frame profiler (spike.profile): the fields present change, none only reports.
    // Needs no save and is never blocked, like setFrameCap.
    virtual CommandResult profile(const ProfileArgs&) { return {false, "unknown command", nullptr}; }
    // Main-thread core control (spike.setAffinity): the fields present change, none only reports.
    // Needs no save and is never blocked, like setFrameCap.
    virtual CommandResult setAffinity(const AffinityArgs&) { return {false, "unknown command", nullptr}; }
    // Live A/B switches of the runtime patches (spike.setTweak). Needs no save, never blocked.
    virtual CommandResult setTweak(const TweakArgs&) { return {false, "unknown command", nullptr}; }
};

}  // namespace ttwds::proto
