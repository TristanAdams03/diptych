#pragma once
#include <map>
#include <string>
#include <vector>

#include "game/format.h"
#include "game/affinity.h"
#include "game/pacer.h"
#include "game/profiler.h"
#include "game/tweaks.h"
#include "proto/game_iface.h"

// Stands in for profiler_win.cpp's SamplingProfiler: records what spike.profile asked for.
struct FakeProfiler : ttwds::game::IProfilerControl {
    ttwds::game::ProfilerStatus st;
    const char* startError = nullptr;  // e.g. "profiler failed to start"
    int configureCalls = 0;
    const char* configure(const ttwds::game::ProfilerChange& c) override {
        ++configureCalls;
        if (c.mode) st.mode = *c.mode;
        if (c.thresholdMs) st.thresholdMs = *c.thresholdMs;
        if (c.armMs) st.armMs = *c.armMs;
        if (c.sampleMs) st.sampleMs = *c.sampleMs;
        if (c.on) {
            if (*c.on && !st.on && startError) return startError;
            st.on = *c.on;
        }
        return nullptr;
    }
    ttwds::game::ProfilerStatus status() const override { return st; }
};

// Stands in for affinity_win.cpp's MainThreadAffinity: records what spike.setAffinity asked for.
struct FakeAffinity : ttwds::game::IAffinityControl {
    ttwds::game::AffinityStatus st;
    const char* error = nullptr;  // e.g. "mask outside the process cpus"
    int configureCalls = 0;
    const char* configure(const ttwds::game::AffinityChange& c) override {
        ++configureCalls;
        if (error) return error;
        if (c.reapplyMs) st.reapplyMs = *c.reapplyMs;
        if (c.priority) st.priority = *c.priority;
        if (c.mask) {
            if (*c.mask != 0 && st.mask == 0) st.originalMask = 0xFF;  // what the thread had
            st.mask = *c.mask;
            if (*c.mask == 0) st.originalMask = 0;
        }
        return nullptr;
    }
    ttwds::game::AffinityStatus status() const override { return st; }
};

// Stands in for tweaks_win.cpp's TweakControl: in-memory switches with the real dependency
// (fastTgt needs fastQpc; fastQpc off takes fastTgt off) and one tweak unavailable.
struct FakeTweaks : ttwds::game::ITweakControl {
    ttwds::game::TweakStatus st;
    int setCalls = 0;
    FakeTweaks() {
        using ttwds::game::Tweak;
        for (Tweak t : ttwds::game::kTweaks) st[t].available = true;
        st[Tweak::D3d9TebTid].available = false;
        st[Tweak::D3d9TebTid].note = "needs an ARM64 host";
    }
    const char* set(ttwds::game::Tweak t, bool on) override {
        using ttwds::game::Tweak;
        ++setCalls;
        if (!st[t].available) return "not available (see status)";
        if (t == Tweak::FastTgt && on && !st[Tweak::FastQpc].on) return "fastTgt needs fastQpc on";
        if (t == Tweak::FastQpc && !on) st[Tweak::FastTgt].on = false;
        st[t].on = on;
        return nullptr;
    }
    ttwds::game::TweakStatus status() const override { return st; }
};

struct FakeGame : ttwds::proto::IGame {
    bool loaded = true;
    bool ttw = false;  // TTW absent by default: the TTW globals read as null
    const char* blocked = nullptr;  // "in menu" / "loading" to simulate a blocked game
    int equipCalls = 0, dumpCalls = 0, invCalls = 0, equipItemCalls = 0, snapshotCalls = 0;
    int charCalls = 0, questsCalls = 0, actionCalls = 0, setQuestCalls = 0;
    std::string lastEquipFormId, lastAction;
    // setActiveQuest's world: FormID -> what LookupFormByID would find, plus the quest name.
    struct FakeQuest { ttwds::game::QuestTarget target; std::string name; };
    std::map<uint32_t, FakeQuest> forms{
        {0x00014E86, {{true, true, true, false}, "The Power of the Atom"}},
        {0x0001A2B3, {{true, true, true, false}, "Wasteland Survival Guide"}},
        {0x00015169, {{true, false, false, false}, "Stimpak"}},        // a form, not a quest
        {0x000AAAAA, {{true, true, false, false}, "Not Started Yet"}},  // not running
        {0x000BBBBB, {{true, true, true, true}, "Done And Dusted"}},    // completed
    };
    std::string activeQuestId = "00014E86";
    std::vector<uint32_t> switchedTo;  // quests made active, in order (engine write + target rebuild)
    bool saveLoaded() override { return loaded; }
    const char* blockedReason() override { return blocked; }
    ttwds::proto::SpikeSnapshot snapshot(int64_t frame, int64_t ms) override {
        ++snapshotCalls;
        ttwds::proto::SpikeSnapshot s;
        s.frame = frame; s.ms = ms; s.snapUs = 180; s.saveLoaded = loaded;
        if (loaded) {
            s.hp = 245.0f; s.hpMax = 280.0f; s.hardcore = false; s.interior = false;
            s.dt = 14.0f; s.dr = 0.0f; s.karma = 150; s.xp = 12450; s.caps = 482;
            s.equippedWeapon = "Lincoln's Repeater";
            s.equippedWeaponCondition = 92.5f;
            s.equippedWeaponAmmo = ".44 Magnum Round";
            s.equippedWeaponAmmoCount = 24;
            s.equippedWeaponClip = 15;
            s.activeQuest = "The Power of the Atom";
            s.gameTime = "14:30 \xC2\xB7 08.17.2277";
            s.limbs = ttwds::proto::LimbState{100, 92, 100, 100, 88, 100};
            s.worldspace = "WastelandNV"; s.cell = "Goodsprings";
            s.pos = std::array<float, 3>{-70160.0f, 2872.5f, 8640.0f};
            s.rotZ = 0.75f;
            s.radioStation = "Radio New Vegas";
            s.radioPower = 90;
            if (ttw) { s.inDC = 0; s.inNV = 1; }
        }
        return s;
    }
    ttwds::proto::CommandResult equipFirstWeapon() override {
        ++equipCalls;
        return {true, "", nlohmann::json{{"formId", "0001A6B9"}, {"name", "Lincoln's Repeater"}}};
    }
    ttwds::proto::CommandResult dumpWorld() override {
        ++dumpCalls;
        return {true, "", nlohmann::json{{"worldspace", "Wasteland"}}};
    }
    ttwds::proto::CommandResult getInventory() override {
        ++invCalls;
        return {true, "", nlohmann::json{
            {"weapons", nlohmann::json::array({{{"formId", "0001A6B9"}, {"name", "Lincoln's Repeater"}, {"equipped", true}, {"count", 1}}})},
            {"armor", nlohmann::json::array({{{"formId", "0001CB5D"}, {"name", "Leather Armor"}, {"equipped", true}, {"count", 1}, {"dt", 10.0}}})},
            {"aid", nlohmann::json::array({{{"formId", "00015169"}, {"name", "Stimpak"}, {"count", 6}}})},
            {"ammo", nlohmann::json::array({{{"formId", "00004241"}, {"name", "10mm Round"}, {"count", 48}}})},
            {"misc", nlohmann::json::array({{{"formId", "0000000A"}, {"name", "Bobby Pin"}, {"count", 8}}})},
            {"caps", 482}}};
    }
    ttwds::proto::CommandResult equipItem(const std::string& formIdHex) override {
        ++equipItemCalls;
        lastEquipFormId = formIdHex;
        return {true, "", nlohmann::json{{"formId", formIdHex}, {"name", "Stimpak"}, {"kind", "aid"}}};
    }
    ttwds::proto::CommandResult getCharacter() override {
        ++charCalls;
        return {true, "", nlohmann::json{
            {"special", nlohmann::json::array({{{"name", "Strength"}, {"val", 6}, {"base", 6}}})},
            {"skills", nlohmann::json::array({{{"name", "Guns"}, {"val", 82}, {"base", 80}}})},
            {"perks", nlohmann::json::array({{{"name", "Educated"}, {"rank", 1}, {"trait", false}}})},
            {"reputations", nlohmann::json::array({{{"name", "Megaton"}, {"famePct", 0.65}, {"infamyPct", 0.0}, {"standing", "Liked"}}})}}};
    }
    ttwds::proto::CommandResult getQuests() override {
        ++questsCalls;
        return {true, "", nlohmann::json{
            {"activeQuestId", "00014E86"},
            {"quests", nlohmann::json::array({
                {{"formId", "00014E86"}, {"name", "The Power of the Atom"}, {"active", true}, {"completed", false}, {"stage", 20},
                 {"objectives", nlohmann::json::array({{{"id", 20}, {"text", "Disarm the bomb"}, {"completed", false}}})}}})}}};
    }
    // Mirrors NvseGame::setActiveQuest: parse, validate with the shared rule, then switch.
    ttwds::proto::CommandResult setActiveQuest(const std::string& formIdHex) override {
        ++setQuestCalls;
        uint32_t id = 0;
        if (!ttwds::game::parse_form_id(formIdHex, id)) return {false, "bad command", nullptr};
        ttwds::game::QuestTarget t;
        std::string name;
        if (auto it = forms.find(id); it != forms.end()) { t = it->second.target; name = it->second.name; }
        if (const char* why = ttwds::game::set_active_quest_error(t)) return {false, why, nullptr};
        switchedTo.push_back(id);
        activeQuestId = ttwds::game::hex_form_id(id);
        return {true, "", nlohmann::json{{"formId", activeQuestId}, {"name", name}}};
    }
    // Mirrors NvseGame::setFrameCap: validate with the shared rule, set, and always report.
    ttwds::game::FramePacer pacer;
    double iniCapHz = 0.0;
    int frameCapCalls = 0;
    ttwds::proto::CommandResult setFrameCap(std::optional<double> hz) override {
        ++frameCapCalls;
        if (hz) {
            if (!ttwds::game::valid_frame_cap(*hz)) return {false, "bad frame cap", nullptr};
            pacer.setRateHz(*hz);
        }
        return {true, "", ttwds::game::frame_cap_json(pacer, iniCapHz)};
    }
    // Same shared command logic as NvseGame::profile.
    FakeProfiler profiler;
    int profileCalls = 0;
    ttwds::proto::CommandResult profile(const ttwds::proto::ProfileArgs& args) override {
        ++profileCalls;
        return ttwds::game::profile_command(&profiler, args);
    }
    // Same shared command logic as NvseGame::setAffinity.
    FakeAffinity affinity;
    int affinityCalls = 0;
    ttwds::proto::CommandResult setAffinity(const ttwds::proto::AffinityArgs& args) override {
        ++affinityCalls;
        return ttwds::game::affinity_command(&affinity, args);
    }
    FakeTweaks tweaks;
    int tweakCalls = 0;
    ttwds::proto::CommandResult setTweak(const ttwds::proto::TweakArgs& args) override {
        ++tweakCalls;
        return ttwds::game::tweak_command(&tweaks, args);
    }
    ttwds::proto::CommandResult runAction(const std::string& action) override {
        ++actionCalls;
        lastAction = action;
        return {true, "", nlohmann::json{{"action", action}}};
    }
};
