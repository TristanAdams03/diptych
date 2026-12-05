#pragma once
#include "proto/game_iface.h"

struct FakeGame : ttwds::proto::IGame {
    bool loaded = true;
    bool ttw = false;  // TTW absent by default: the TTW globals read as null
    const char* blocked = nullptr;  // "in menu" / "loading" to simulate a blocked game
    int equipCalls = 0, dumpCalls = 0, invCalls = 0, equipItemCalls = 0, snapshotCalls = 0;
    int charCalls = 0, questsCalls = 0, actionCalls = 0;
    std::string lastEquipFormId, lastAction;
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
    ttwds::proto::CommandResult runAction(const std::string& action) override {
        ++actionCalls;
        lastAction = action;
        return {true, "", nlohmann::json{{"action", action}}};
    }
};
