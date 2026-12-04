#pragma once
#include "proto/game_iface.h"

struct FakeGame : ttwds::proto::IGame {
    bool loaded = true;
    bool ttw = false;  // TTW absent by default: the TTW globals read as null
    const char* blocked = nullptr;  // "in menu" / "loading" to simulate a blocked game
    int equipCalls = 0, dumpCalls = 0, invCalls = 0, equipItemCalls = 0, snapshotCalls = 0;
    std::string lastEquipFormId;
    bool saveLoaded() override { return loaded; }
    const char* blockedReason() override { return blocked; }
    ttwds::proto::SpikeSnapshot snapshot(int64_t frame, int64_t ms) override {
        ++snapshotCalls;
        ttwds::proto::SpikeSnapshot s;
        s.frame = frame; s.ms = ms; s.saveLoaded = loaded;
        if (loaded) {
            s.hp = 245.0f; s.hpMax = 280.0f; s.hardcore = false; s.interior = false;
            s.dt = 14.0f; s.dr = 0.0f; s.karma = 150; s.xp = 12450; s.caps = 482;
            s.equippedWeapon = "Lincoln's Repeater";
            s.gameTime = "14:30 \xC2\xB7 08.17.2277";
            s.limbs = ttwds::proto::LimbState{100, 92, 100, 100, 88, 100};
            s.worldspace = "WastelandNV"; s.cell = "Goodsprings";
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
            {"aid", nlohmann::json::array({{{"formId", "00015169"}, {"name", "Stimpak"}, {"count", 6}}})},
            {"caps", 482}}};
    }
    ttwds::proto::CommandResult equipItem(const std::string& formIdHex) override {
        ++equipItemCalls;
        lastEquipFormId = formIdHex;
        return {true, "", nlohmann::json{{"formId", formIdHex}, {"name", "Stimpak"}, {"kind", "aid"}}};
    }
};
