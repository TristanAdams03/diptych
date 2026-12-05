#include <doctest/doctest.h>

#include <cstdint>
#include <map>
#include <optional>
#include <string>

#include <nlohmann/json.hpp>

#include "core/kh2_fields.h"
#include "core/process_gate.h"
#include "core/version_gate.h"
#include "fake_memory.h"
#include "proto/envelope.h"

using namespace diptych;
using namespace diptych::core;
using nlohmann::json;

namespace {
ByteReader reader_from(const std::map<uintptr_t, uint8_t>& m) {
    return [&m](uintptr_t off) -> std::optional<uint8_t> {
        auto it = m.find(off);
        return it == m.end() ? std::optional<uint8_t>(0) : it->second;
    };
}

void populate_kh2_memory(FakeMemory& m, const Kh2Offsets& o) {
    m.set(o.now + 0x00, 0x04);  // Hollow Bastion / Radiant Garden
    m.set(o.now + 0x01, 0x1A);  // Cavern of Remembrance
    m.set(o.now + 0x02, 0x34);
    m.set(o.now + 0x03, 0x12);  // doorId = 0x1234

    m.set(o.save + 0, 'K');
    m.set(o.save + 1, 'H');
    m.set(o.save + 2, '2');
    m.set(o.save + 3, 'J');
    m.set32(o.save + 0x2440, 12450);
    m.set(o.save + 0x24F0, static_cast<uint8_t>(499 & 0xFF));
    m.set(o.save + 0x24F1, static_cast<uint8_t>((499 >> 8) & 0xFF));
    m.set(o.save + 0x24FF, 55);

    m.set32(o.slot1 + 0x000, 90);
    m.set32(o.slot1 + 0x004, 120);
    m.set32(o.slot1 + 0x180, 100);
    m.set32(o.slot1 + 0x184, 140);
    m.set(o.slot1 + 0x1B0, 65);
    m.set(o.slot1 + 0x1B1, 4);
    m.set(o.slot1 + 0x1B2, 7);

    const uintptr_t s2 = o.slot1 - kKh2NextSlot;
    m.set32(s2 + 0x000, 80);
    m.set32(s2 + 0x004, 95);
    m.set32(s2 + 0x180, 50);
    m.set32(s2 + 0x184, 110);

    const uintptr_t s3 = o.slot1 - 2 * kKh2NextSlot;
    m.set32(s3 + 0x000, 110);
    m.set32(s3 + 0x004, 130);
    m.set32(s3 + 0x180, 70);
    m.set32(s3 + 0x184, 90);

    m.set(o.save + 0x3534 + 4 * 4 + 0, 0);
    m.set(o.save + 0x3534 + 4 * 4 + 1, 1);  // Donald
    m.set(o.save + 0x3534 + 4 * 4 + 2, 2);  // Goofy
    m.set(o.save + 0x3534 + 4 * 4 + 3, 18);

    m.set(o.save + 0x3594, 3);  // Fire -> Firaga
    m.set(o.save + 0x3595, 2);  // Blizzard -> Blizzara
    m.set(o.save + 0x3596, 3);  // Thunder -> Thundaga
    m.set(o.save + 0x3597, 3);  // Cure -> Curaga
    m.set(o.save + 0x3598, 3);  // Torn Pages
    m.set(o.save + 0x35CF, 2);  // Magnet -> Magnera
    m.set(o.save + 0x35D0, 3);  // Reflect -> Reflega

    m.set(o.save + 0x36C0, 0x01 | 0x02 | 0x04 | 0x40);  // Stitch + Valor + Wisdom + Master
    m.set(o.save + 0x36C4, 0x10 | 0x40 | 0x80);         // Genie + Reports 1, 2
    m.set(o.save + 0x36C5, 0x29);                       // Reports 3, 6, 8
    m.set(o.save + 0x36C6, 0x00);
    m.set(o.save + 0x36CA, 0x08);                // Limit
    m.set(o.save + 0x32F6, 5);                   // Valor lvl
    m.set(o.save + 0x332E, 4);                   // Wisdom lvl
    m.set(o.save + 0x3366, 6);                   // Limit lvl
    m.set(o.save + 0x339E, 7);                   // Master lvl
    m.set(o.save + 0x33D6, 2);                   // Final lvl (not yet unlocked)

    m.set(o.save + 0x36B2, 1);  // Connection
    m.set(o.save + 0x36B3, 1);  // Nonexistence
    m.set(o.save + 0x36B4, 0);  // Peace

    m.set(o.cutNow, 0);
    m.set(o.btlTyp, 2);
    m.set(o.pause, 0);
    m.set(o.currentOpenMenu, 0xFF);
    if (o.loadingIndicator != 0) m.set(o.loadingIndicator, 1);
}
}  // namespace

TEST_CASE("remix process gate distinguishes KH1, KH2, and unrelated executables") {
    CHECK(detect_remix_process(L"C:\\Games\\KH\\KINGDOM HEARTS FINAL MIX.exe") == RemixGame::Kh1);
    CHECK(detect_remix_process(L"C:\\Games\\KH\\KINGDOM HEARTS II FINAL MIX.exe") == RemixGame::Kh2);
    CHECK(detect_remix_process(L"kingdom hearts ii final mix.exe") == RemixGame::Kh2);
    CHECK(detect_remix_process(L"KINGDOM HEARTS Birth by Sleep FINAL MIX.exe") == RemixGame::None);
    CHECK(detect_remix_process(L"notepad.exe") == RemixGame::None);
    CHECK(is_kh1_process(L"KINGDOM HEARTS FINAL MIX.exe"));
    CHECK_FALSE(is_kh1_process(L"KINGDOM HEARTS II FINAL MIX.exe"));
}

TEST_CASE("kh2 version gate classifies Steam and EGS 1.0.0.10 builds") {
    CHECK(classify_kh2_build(reader_from({{0x660EF4, 0x6A}})) == Kh2Build::Steam10010);
    CHECK(classify_kh2_build(reader_from({{0x660E74, 0x6A}})) == Kh2Build::Steam10010);
    CHECK(classify_kh2_build(reader_from({{0x660E44, 0x6A}})) == Kh2Build::Egs10010);
    CHECK(classify_kh2_build(reader_from({{0x660EF4, 0x00}})) == Kh2Build::Unknown);
    CHECK(std::string(kh2_build_name(Kh2Build::Steam10010)) == "steam-1.0.0.10");
    CHECK(std::string(kh2_build_name(Kh2Build::Egs10010)) == "egs-1.0.0.10");
    CHECK(std::string(kh2_build_name(Kh2Build::Unknown)) == "unknown");
}

TEST_CASE("envelope accepts kh2.spike subscription on kh2 info") {
    const proto::Info info{"0.2.0", "kh2", "steam-1.0.0.10", true, "kh2.spike", {"spike", "watch"}};
    const json welcome = json::parse(proto::welcome_json(info));
    CHECK(welcome["gameId"] == "kh2");
    CHECK(welcome["gameBuild"] == "steam-1.0.0.10");
    CHECK(welcome["features"] == json::array({"spike", "watch"}));

    proto::Subscription sub;
    const auto bad = proto::classify(R"({"type":"subscribe","topics":["kh1.spike"],"rateHz":10})", info, sub);
    CHECK(bad.route == proto::Route::NetThread);
    CHECK(bad.reply.empty());
    CHECK_FALSE(sub.spike);

    const auto out = proto::classify(R"({"type":"subscribe","topics":["kh2.spike"],"rateHz":10})", info, sub);
    CHECK(out.route == proto::Route::NetThread);
    CHECK(out.reply.empty());
    CHECK(proto::subscribed(sub, "kh2.spike"));
    CHECK_FALSE(proto::subscribed(sub, "ttw.spike"));
}

TEST_CASE("kh2_spike_state reads Steam 1.0.0.10 and EGS 1.0.0.10 fields") {
    for (const Kh2Build build : {Kh2Build::Steam10010, Kh2Build::Egs10010}) {
        const auto off = kh2_offsets(build);
        REQUIRE(off.has_value());
        FakeMemory m;
        populate_kh2_memory(m, *off);

        const json d = kh2_spike_state(m, build, 12, 3456, true);
        CHECK(d["seq"] == 12);
        CHECK(d["ms"] == 3456);
        CHECK(d["worldId"] == 0x04);
        CHECK(d["roomId"] == 0x1A);
        CHECK(d["doorId"] == 0x1234);
        CHECK(d["saveReady"] == true);
        CHECK(d["inCutscene"] == false);
        CHECK(d["battleType"] == 2);
        CHECK(d["openMenu"] == 0xFF);
        CHECK(d["loading"] == (build == Kh2Build::Steam10010));
        CHECK(d["munny"] == 12450);
        CHECK(d["tornPages"] == 3);

        CHECK(d["sora"]["hp"] == 90);
        CHECK(d["sora"]["maxHp"] == 120);
        CHECK(d["sora"]["mp"] == 100);
        CHECK(d["sora"]["maxMp"] == 140);
        CHECK(d["sora"]["driveCharge"] == 65);
        CHECK(d["sora"]["drive"] == 4);
        CHECK(d["sora"]["maxDrive"] == 7);
        CHECK(d["sora"]["level"] == 55);
        CHECK(d["sora"]["weaponId"] == 499);

        REQUIRE(d["allies"].size() == 2);
        CHECK(d["allies"][0]["hp"] == 80);
        CHECK(d["allies"][0]["charId"] == 1);
        CHECK(d["allies"][1]["hp"] == 110);
        CHECK(d["allies"][1]["charId"] == 2);

        CHECK(d["forms"]["valor"] == json({{"unlocked", true}, {"level", 5}}));
        CHECK(d["forms"]["wisdom"] == json({{"unlocked", true}, {"level", 4}}));
        CHECK(d["forms"]["limit"] == json({{"unlocked", true}, {"level", 6}}));
        CHECK(d["forms"]["master"] == json({{"unlocked", true}, {"level", 7}}));
        CHECK(d["forms"]["final"] == json({{"unlocked", false}, {"level", 2}}));

        CHECK(d["magic"] == json({
            {"fire", 3}, {"blizzard", 2}, {"thunder", 3}, {"cure", 3}, {"magnet", 2}, {"reflect", 3}
        }));
        CHECK(d["summons"] == json({
            {"stitch", true}, {"chickenLittle", false}, {"genie", true}, {"peterPan", false}
        }));
        CHECK(d["reportsMask"] == 167);

        CHECK(d["proofs"]["connection"] == 1);
        CHECK(d["proofs"]["nonexistence"] == 1);
        CHECK(d["proofs"]["peace"] == 0);
    }
}

TEST_CASE("kh2_spike_state guards unsupported builds and isolated faults") {
    FakeMemory m;
    const auto off = kh2_offsets(Kh2Build::Steam10010);
    REQUIRE(off.has_value());
    populate_kh2_memory(m, *off);

    const json unsup = kh2_spike_state(m, Kh2Build::Steam10010, 1, 2, false);
    CHECK(m.reads == 0);
    CHECK(unsup["worldId"].is_null());
    CHECK(unsup["sora"].is_null());
    CHECK(unsup["munny"].is_null());
    CHECK(unsup["magic"].is_null());
    CHECK(unsup["summons"].is_null());
    CHECK(unsup["reportsMask"].is_null());

    m.faults.insert(off->btlTyp);
    m.throws.insert(off->save + 0x36B3);
    m.throws.insert(off->save + 0x36C5);
    const json partial = kh2_spike_state(m, Kh2Build::Steam10010, 2, 3, true);
    CHECK(partial["battleType"].is_null());
    CHECK(partial["proofs"]["nonexistence"].is_null());
    CHECK(partial["proofs"]["connection"] == 1);
    CHECK(partial["reportsMask"].is_null());
    CHECK(partial["worldId"] == 0x04);
}
