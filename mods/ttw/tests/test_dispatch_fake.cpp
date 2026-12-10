// Portable tests for the main-thread pieces that do not touch the engine: the per-frame
// pump (command drain + rate-limited state push) driven by FakeGame, and the pure
// formatting helpers the xNVSE layer uses.
#include <doctest/doctest.h>
#include <deque>
#include <string>
#include <vector>
#include "fake_game.h"
#include "game/format.h"
#include "proto/dispatcher.h"
#include "proto/messages.h"
#include "proto/pump.h"

using namespace ttwds::proto;
using nlohmann::json;

namespace {
struct FakeTransport : ITransport {
    std::deque<std::pair<std::string, std::string>> cmds;
    std::vector<std::string> sent;
    bool subscribed = false;
    int rate = 5;
    bool pollCommand(std::string& id, std::string& name) override {
        if (cmds.empty()) return false;
        id = cmds.front().first;
        name = cmds.front().second;
        cmds.pop_front();
        return true;
    }
    void sendToAll(std::string text) override { sent.push_back(std::move(text)); }
    bool hasSpikeSubscriber(int& rateHz) override {
        if (subscribed) rateHz = rate;
        return subscribed;
    }
};
}  // namespace

TEST_CASE("parse_form_id accepts 1..8 hex chars and rejects invalid ids") {
    uint32_t id = 0;
    CHECK(ttwds::game::parse_form_id("00015169", id));
    CHECK(id == 0x15169u);
    CHECK(ttwds::game::parse_form_id("F", id));
    CHECK(id == 0xFu);
    CHECK_FALSE(ttwds::game::parse_form_id("", id));
    CHECK_FALSE(ttwds::game::parse_form_id("00000000", id));
    CHECK_FALSE(ttwds::game::parse_form_id("123456789", id));
    CHECK_FALSE(ttwds::game::parse_form_id("0001G169", id));
}

TEST_CASE("equipFirstWeapon with a save returns ok with data.formId") {
    FakeGame g;
    json r = json::parse(run_command(g, "c1", "spike.equipFirstWeapon"));
    CHECK(r["ok"] == true);
    CHECK(r["id"] == "c1");
    CHECK(r["data"]["formId"] == "0001A6B9");
    CHECK(g.equipCalls == 1);
}

TEST_CASE("equipFirstWeapon without a save -> no save loaded") {
    FakeGame g;
    g.loaded = false;
    json r = json::parse(run_command(g, "c2", "spike.equipFirstWeapon"));
    CHECK(r["ok"] == false);
    CHECK(r["error"] == "no save loaded");
    CHECK(g.equipCalls == 0);
}

TEST_CASE("TTW-absent FakeGame snapshot reports null TTW globals") {
    FakeGame g;
    json s = json::parse(state_json(g.snapshot(1, 2)));
    CHECK(s["data"]["bInNVWasteland"].is_null());
    CHECK(s["data"]["bInDCWasteland"].is_null());
    CHECK(s["data"]["hp"] == 245.0);
    g.ttw = true;
    json t = json::parse(state_json(g.snapshot(1, 2)));
    CHECK(t["data"]["bInNVWasteland"] == 1);
}

TEST_CASE("pump counts frames and drains at most 8 commands per frame") {
    FakeGame g;
    FakeTransport t;
    for (int i = 0; i < 11; ++i) t.cmds.push_back({"id" + std::to_string(i), "spike.equipFirstWeapon"});
    std::vector<std::string> seen;
    FramePump p;
    p.tick(g, t, 0, [&](const std::string& id, const std::string&, const std::string&) { seen.push_back(id); });
    CHECK(p.frame() == 1);
    CHECK(g.equipCalls == 8);
    CHECK(t.sent.size() == 8);
    CHECK(seen.size() == 8);
    CHECK(json::parse(t.sent[0])["id"] == "id0");
    p.tick(g, t, 16, nullptr);
    CHECK(p.frame() == 2);
    CHECK(g.equipCalls == 11);
    CHECK(t.sent.size() == 11);
}

TEST_CASE("pump runs at most one heavy read per frame, in order, light commands unthrottled") {
    FakeGame g;
    FakeTransport t;
    t.cmds.push_back({"h1", "spike.inventory"});
    t.cmds.push_back({"h2", "spike.character"});
    t.cmds.push_back({"l1", "spike.equipFirstWeapon"});
    t.cmds.push_back({"h3", "spike.quests"});
    t.cmds.push_back({"h4", "spike.dumpWorld"});
    std::vector<std::string> seen;
    auto obs = [&](const std::string& id, const std::string&, const std::string&) { seen.push_back(id); };
    FramePump p;
    p.tick(g, t, 0, obs);
    CHECK(seen == std::vector<std::string>{"h1", "l1"});
    CHECK(p.deferred() == 3);
    p.tick(g, t, 16, obs);
    p.tick(g, t, 33, obs);
    p.tick(g, t, 50, obs);
    CHECK(seen == std::vector<std::string>{"h1", "l1", "h2", "h3", "h4"});
    CHECK(p.deferred() == 0);
    CHECK(g.invCalls == 1);
    CHECK(g.charCalls == 1);
    CHECK(g.questsCalls == 1);
    CHECK(g.dumpCalls == 1);
    CHECK(is_heavy_command("spike.dumpWorld"));
    CHECK_FALSE(is_heavy_command("spike.equipItem"));
}

TEST_CASE("pump runs no heavy read on a snapshot-push frame") {
    FakeGame g;
    FakeTransport t;
    t.subscribed = true;
    t.rate = 5;  // 200 ms
    t.cmds.push_back({"h1", "spike.inventory"});
    FramePump p;
    p.tick(g, t, 1000, nullptr);  // first push is immediate: heavy waits
    CHECK(g.invCalls == 0);
    CHECK(g.snapshotCalls == 1);
    REQUIRE(t.sent.size() == 1);
    CHECK(json::parse(t.sent[0])["type"] == "state");
    p.tick(g, t, 1016, nullptr);  // no push due: heavy runs
    CHECK(g.invCalls == 1);
    CHECK(g.snapshotCalls == 1);
    CHECK(json::parse(t.sent[1])["id"] == "h1");
}

TEST_CASE("pump: a starving heavy read takes a push frame and the push moves one frame") {
    FakeGame g;
    FakeTransport t;
    t.subscribed = true;
    t.rate = 10;  // 100 ms; ticks 100 ms apart: every frame is a push frame
    t.cmds.push_back({"h1", "spike.quests"});
    FramePump p;
    p.tick(g, t, 0, nullptr);    // frame 1: deferred
    p.tick(g, t, 100, nullptr);  // frame 2
    p.tick(g, t, 200, nullptr);  // frame 3
    CHECK(g.questsCalls == 0);
    CHECK(g.snapshotCalls == 3);
    p.tick(g, t, 300, nullptr);  // frame 4: waited 3 frames -> runs, no push
    CHECK(g.questsCalls == 1);
    CHECK(g.snapshotCalls == 3);
    p.tick(g, t, 316, nullptr);  // overdue push happens on the next frame
    CHECK(g.snapshotCalls == 4);
}

TEST_CASE("pump defers heavy reads while loading, not while in a menu") {
    FakeGame g;
    FakeTransport t;
    g.blocked = "loading";
    t.cmds.push_back({"h1", "spike.inventory"});
    FramePump p;
    p.tick(g, t, 0, nullptr);
    p.tick(g, t, 16, nullptr);
    CHECK(g.invCalls == 0);
    CHECK(t.sent.empty());
    CHECK(p.deferred() == 1);
    g.blocked = "in menu";  // read-only commands still run in menus
    p.tick(g, t, 33, nullptr);
    CHECK(g.invCalls == 1);
    REQUIRE(t.sent.size() == 1);
    CHECK(json::parse(t.sent[0])["ok"] == true);
}

TEST_CASE("pump answers busy when too many heavy reads wait") {
    FakeGame g;
    FakeTransport t;
    g.blocked = "loading";
    const int n = static_cast<int>(FramePump::kMaxDeferred) + 1;
    for (int i = 0; i < n; ++i) t.cmds.push_back({"h" + std::to_string(i), "spike.dumpWorld"});
    FramePump p;
    for (int f = 0; f < 3; ++f) p.tick(g, t, f * 16, nullptr);
    CHECK(p.deferred() == FramePump::kMaxDeferred);
    REQUIRE(t.sent.size() == 1);
    const json busy = json::parse(t.sent[0]);
    CHECK(busy["id"] == "h" + std::to_string(n - 1));
    CHECK(busy["ok"] == false);
    CHECK(busy["error"] == "busy");
    CHECK(g.dumpCalls == 0);
}

TEST_CASE("pump pushes state only when subscribed and rate-limited") {
    FakeGame g;
    FakeTransport t;
    FramePump p;
    p.tick(g, t, 0, nullptr);
    CHECK(t.sent.empty());
    CHECK(g.snapshotCalls == 0);  // no subscriber: never build a snapshot

    t.subscribed = true;
    t.rate = 5;  // 200 ms
    p.tick(g, t, 1000, nullptr);
    REQUIRE(t.sent.size() == 1);  // first push is immediate
    json s = json::parse(t.sent[0]);
    CHECK(s["type"] == "state");
    CHECK(s["data"]["frame"] == 2);
    CHECK(s["data"]["ms"] == 1000);
    p.tick(g, t, 1100, nullptr);
    CHECK(t.sent.size() == 1);
    p.tick(g, t, 1199, nullptr);
    CHECK(t.sent.size() == 1);
    p.tick(g, t, 1200, nullptr);
    CHECK(t.sent.size() == 2);

    t.rate = 10;  // 100 ms
    p.tick(g, t, 1300, nullptr);
    CHECK(t.sent.size() == 3);
    t.rate = 0;  // nonsense rate is clamped to 1 Hz, never divides by zero
    p.tick(g, t, 1400, nullptr);
    CHECK(t.sent.size() == 3);
    p.tick(g, t, 2300, nullptr);
    CHECK(t.sent.size() == 4);
}

TEST_CASE("pump reset forgets the last push time") {
    FakeGame g;
    FakeTransport t;
    t.subscribed = true;
    FramePump p;
    p.tick(g, t, 5000, nullptr);
    p.resetPushClock();
    p.tick(g, t, 5001, nullptr);
    CHECK(t.sent.size() == 2);
}

TEST_CASE("format helpers") {
    using namespace ttwds::game;
    CHECK(xnvse_version_string(0x06040090) == "6.4.9");   // MAKE_NEW_VEGAS_VERSION(6,4,9)
    CHECK(xnvse_version_string(0x060500A0) == "6.5.10");
    CHECK(hex_form_id(0x0001A6B9) == "0001A6B9");
    CHECK(hex_form_id(0xFF000ABC) == "FF000ABC");
    CHECK(equip_line(0x0C01A6B9) == "player.equipitem 0C01A6B9 0 1");
    CHECK(unequip_line(0x0C01A6B9) == "player.unequipitem 0C01A6B9 0 1");
    auto rgb = rgb_from_system_color(0xFFB642FFu);  // JG: GetColor(type) >> 8 == 0xRRGGBB
    CHECK(rgb[0] == 255);
    CHECK(rgb[1] == 182);
    CHECK(rgb[2] == 66);
}

TEST_CASE("equip refused while in a menu or loading; dumpWorld still runs") {
    for (const char* reason : {"in menu", "loading"}) {
        FakeGame g;
        g.blocked = reason;
        json r = json::parse(run_command(g, "e1", "spike.equipFirstWeapon"));
        CHECK(r["ok"] == false);
        CHECK(r["error"] == reason);
        CHECK(g.equipCalls == 0);
        json d = json::parse(run_command(g, "d1", "spike.dumpWorld"));
        CHECK(d["ok"] == true);
        CHECK(g.dumpCalls == 1);
    }
}

TEST_CASE("no save wins over blocked") {
    FakeGame g;
    g.loaded = false;
    g.blocked = "loading";
    json r = json::parse(run_command(g, "e2", "spike.equipFirstWeapon"));
    CHECK(r["error"] == "no save loaded");
}

TEST_CASE("setActiveQuest validation rule") {
    using namespace ttwds::game;
    CHECK(set_active_quest_error(QuestTarget{true, true, true, false}) == nullptr);
    CHECK(std::string(set_active_quest_error(QuestTarget{})) == "quest not found");
    CHECK(std::string(set_active_quest_error(QuestTarget{true, false, true, false})) == "not a quest");
    CHECK(std::string(set_active_quest_error(QuestTarget{true, true, false, false})) == "quest not running");
    // Completed wins over the running bit: a finished quest can keep bit 0 set.
    CHECK(std::string(set_active_quest_error(QuestTarget{true, true, true, true})) == "quest completed");
    CHECK(std::string(set_active_quest_error(QuestTarget{true, true, false, true})) == "quest completed");
}

TEST_CASE("setActiveQuest routes to the main thread with its args") {
    Subscription sub;
    auto in = classify(R"({"type":"command","id":"q0","name":"spike.setActiveQuest","args":{"formId":"0001A2B3"}})",
                       ServerInfo{}, sub);
    CHECK(in.route == Route::MainThread);
    CHECK(in.commandName == "spike.setActiveQuest");
    CHECK(in.commandArgs["formId"] == "0001A2B3");
}

TEST_CASE("setActiveQuest success returns ok, formId and name and switches the quest") {
    FakeGame g;
    json r = json::parse(run_command(g, "q1", "spike.setActiveQuest", {{"formId", "1a2b3"}}));
    CHECK(r["ok"] == true);
    CHECK(r["data"]["formId"] == "0001A2B3");
    CHECK(r["data"]["name"] == "Wasteland Survival Guide");
    CHECK(g.activeQuestId == "0001A2B3");
    REQUIRE(g.switchedTo.size() == 1);
    CHECK(g.switchedTo[0] == 0x0001A2B3u);

    // A u32 JSON number is accepted and normalized to the same hex form.
    json n = json::parse(run_command(g, "q2", "spike.setActiveQuest", {{"formId", 0x14E86}}));
    CHECK(n["ok"] == true);
    CHECK(n["data"]["formId"] == "00014E86");
    CHECK(n["data"]["name"] == "The Power of the Atom");
}

TEST_CASE("setActiveQuest refused while in a menu or loading, and without a save") {
    for (const char* reason : {"in menu", "loading"}) {
        FakeGame g;
        g.blocked = reason;
        json r = json::parse(run_command(g, "q3", "spike.setActiveQuest", {{"formId", "0001A2B3"}}));
        CHECK(r["ok"] == false);
        CHECK(r["error"] == reason);
        CHECK(g.setQuestCalls == 0);
        CHECK(g.switchedTo.empty());
    }
    FakeGame g;
    g.loaded = false;
    g.blocked = "loading";
    json r = json::parse(run_command(g, "q4", "spike.setActiveQuest", {{"formId", "0001A2B3"}}));
    CHECK(r["error"] == "no save loaded");
    CHECK(g.setQuestCalls == 0);
}

TEST_CASE("setActiveQuest rejects bad args and invalid, non-running or completed quests") {
    FakeGame g;
    auto err = [&](const json& args) {
        json r = json::parse(run_command(g, "q5", "spike.setActiveQuest", args));
        CHECK(r["ok"] == false);
        return r["error"].get<std::string>();
    };
    CHECK(err(json::object()) == "bad command");                         // missing formId
    CHECK(err({{"formId", true}}) == "bad command");                     // wrong type
    CHECK(err({{"formId", -5}}) == "bad command");                       // negative number
    CHECK(err({{"formId", 0}}) == "bad command");                        // FormID 0
    CHECK(err({{"formId", 0x100000000ll}}) == "bad command");            // > u32
    CHECK(err({{"formId", "xyz"}}) == "bad command");                    // not hex
    CHECK(err({{"formId", "123456789"}}) == "bad command");              // 9 digits
    CHECK(err({{"formId", "00C0FFEE"}}) == "quest not found");           // no such form
    CHECK(err({{"formId", "00015169"}}) == "not a quest");               // a Stimpak
    CHECK(err({{"formId", "000AAAAA"}}) == "quest not running");
    CHECK(err({{"formId", "000BBBBB"}}) == "quest completed");
    CHECK(g.switchedTo.empty());
    CHECK(g.activeQuestId == "00014E86");  // unchanged by every refusal
}

TEST_CASE("setActiveQuest is a light command for the pump") {
    CHECK_FALSE(is_heavy_command("spike.setActiveQuest"));
}

TEST_CASE("a game without setActiveQuest answers unknown command") {
    struct Bare : FakeGame {
        ttwds::proto::CommandResult setActiveQuest(const std::string& f) override {
            return ttwds::proto::IGame::setActiveQuest(f);
        }
    } g;
    json r = json::parse(run_command(g, "q6", "spike.setActiveQuest", {{"formId", "0001A2B3"}}));
    CHECK(r["ok"] == false);
    CHECK(r["error"] == "unknown command");
}

TEST_CASE("setFrameCap sets, reports and clears the cap with no save, in menus and while loading") {
    FakeGame g;
    g.loaded = false;
    g.blocked = "loading";
    g.iniCapHz = 59.748;
    json r = json::parse(run_command(g, "f1", "spike.setFrameCap", {{"hz", 59.748}}));
    CHECK(r["ok"] == true);
    CHECK(r["data"]["hz"].get<double>() == doctest::Approx(59.748));
    CHECK(r["data"]["enabled"] == true);
    CHECK(r["data"]["periodUs"].get<double>() == doctest::Approx(16736.962).epsilon(1e-9));
    CHECK(r["data"]["iniHz"].get<double>() == doctest::Approx(59.748));
    CHECK(r["data"]["reanchors"] == 0);
    CHECK(g.pacer.rateHz() == doctest::Approx(59.748));

    // No hz (or hz null, or no args at all) only reports.
    for (const json& args : {json::object(), json{{"hz", nullptr}}, json()}) {
        json q = json::parse(run_command(g, "f2", "spike.setFrameCap", args));
        CHECK(q["ok"] == true);
        CHECK(q["data"]["hz"].get<double>() == doctest::Approx(59.748));
    }

    json i = json::parse(run_command(g, "f3", "spike.setFrameCap", {{"hz", 60}}));  // an integer is fine
    CHECK(i["data"]["hz"].get<double>() == doctest::Approx(60.0));
    CHECK(i["data"]["periodUs"].get<double>() == doctest::Approx(16666.667).epsilon(1e-9));

    json off = json::parse(run_command(g, "f4", "spike.setFrameCap", {{"hz", 0}}));
    CHECK(off["ok"] == true);
    CHECK(off["data"]["hz"].get<double>() == 0.0);
    CHECK(off["data"]["enabled"] == false);
    CHECK_FALSE(g.pacer.enabled());
    CHECK(g.frameCapCalls == 6);
}

TEST_CASE("setFrameCap rejects out-of-range caps and bad args, keeping the cap") {
    FakeGame g;
    run_command(g, "f5", "spike.setFrameCap", {{"hz", 59.748}});
    auto err = [&](const json& args) {
        json r = json::parse(run_command(g, "f6", "spike.setFrameCap", args));
        CHECK(r["ok"] == false);
        return r["error"].get<std::string>();
    };
    CHECK(err({{"hz", 19.99}}) == "bad frame cap");
    CHECK(err({{"hz", 240.5}}) == "bad frame cap");
    CHECK(err({{"hz", -60}}) == "bad frame cap");
    CHECK(err({{"hz", "60"}}) == "bad command");  // a string is not a number
    CHECK(err({{"hz", true}}) == "bad command");
    CHECK(err(json::array({60})) == "bad command");
    CHECK(g.pacer.rateHz() == doctest::Approx(59.748));  // unchanged by every refusal
}

TEST_CASE("setFrameCap routes to the main thread and is a light command") {
    Subscription sub;
    auto in = classify(R"({"type":"command","id":"f7","name":"spike.setFrameCap","args":{"hz":59.748}})",
                       ServerInfo{}, sub);
    CHECK(in.route == Route::MainThread);
    CHECK(in.commandArgs["hz"].get<double>() == doctest::Approx(59.748));
    CHECK_FALSE(is_heavy_command("spike.setFrameCap"));
}

TEST_CASE("a game without setFrameCap answers unknown command") {
    struct Bare : FakeGame {
        ttwds::proto::CommandResult setFrameCap(std::optional<double> hz) override {
            return ttwds::proto::IGame::setFrameCap(hz);
        }
    } g;
    g.loaded = false;
    json r = json::parse(run_command(g, "f8", "spike.setFrameCap", {{"hz", 60}}));
    CHECK(r["ok"] == false);
    CHECK(r["error"] == "unknown command");
}

TEST_CASE("profile turns the profiler on and off, sets the threshold and reports, with no save") {
    FakeGame g;
    g.loaded = false;
    g.blocked = "loading";
    json r = json::parse(run_command(g, "p1", "spike.profile", {{"on", true}, {"thresholdMs", 25}}));
    CHECK(r["ok"] == true);
    CHECK(r["data"]["on"] == true);
    CHECK(r["data"]["thresholdMs"].get<double>() == doctest::Approx(25.0));
    for (const char* k : {"samples", "avgSuspendUs", "maxSuspendUs", "failures", "intervalMs", "dropped"})
        CHECK_MESSAGE(r["data"].contains(k), k);

    // No args, {} and nulls only report.
    for (const json& args : {json(), json::object(), json{{"on", nullptr}, {"thresholdMs", nullptr}}}) {
        json q = json::parse(run_command(g, "p2", "spike.profile", args));
        CHECK(q["ok"] == true);
        CHECK(q["data"]["on"] == true);
        CHECK(q["data"]["thresholdMs"].get<double>() == doctest::Approx(25.0));
    }

    json t = json::parse(run_command(g, "p3", "spike.profile", {{"thresholdMs", 12.5}}));  // threshold alone
    CHECK(t["data"]["on"] == true);
    CHECK(t["data"]["thresholdMs"].get<double>() == doctest::Approx(12.5));

    json off = json::parse(run_command(g, "p4", "spike.profile", {{"on", false}}));
    CHECK(off["ok"] == true);
    CHECK(off["data"]["on"] == false);
    CHECK(g.profileCalls == 6);
}

TEST_CASE("profile rejects bad args and thresholds, and reports a failed start") {
    FakeGame g;
    auto err = [&](const json& args) {
        json r = json::parse(run_command(g, "p5", "spike.profile", args));
        CHECK(r["ok"] == false);
        return r["error"].get<std::string>();
    };
    CHECK(err({{"on", 1}}) == "bad command");            // not a bool
    CHECK(err({{"on", "true"}}) == "bad command");
    CHECK(err({{"thresholdMs", "20"}}) == "bad command");  // not a number
    CHECK(err(json::array({true})) == "bad command");
    CHECK(err({{"thresholdMs", 0.5}}) == "bad threshold");
    CHECK(err({{"thresholdMs", 1001}}) == "bad threshold");
    CHECK(err({{"on", true}, {"thresholdMs", -1}}) == "bad threshold");  // nothing applied
    CHECK_FALSE(g.profiler.st.on);
    CHECK(g.profiler.st.thresholdMs == doctest::Approx(20.0));
    g.profiler.startError = "profiler failed to start";
    CHECK(err({{"on", true}}) == "profiler failed to start");
    CHECK_FALSE(g.profiler.st.on);
}

TEST_CASE("profile routes to the main thread and is a light command") {
    Subscription sub;
    auto in = classify(R"({"type":"command","id":"p6","name":"spike.profile","args":{"on":true}})", ServerInfo{}, sub);
    CHECK(in.route == Route::MainThread);
    CHECK(in.commandArgs["on"] == true);
    CHECK_FALSE(is_heavy_command("spike.profile"));
}

TEST_CASE("a game without profile answers unknown command") {
    struct Bare : FakeGame {
        ttwds::proto::CommandResult profile(const ttwds::proto::ProfileArgs& a) override {
            return ttwds::proto::IGame::profile(a);
        }
    } g;
    json r = json::parse(run_command(g, "p7", "spike.profile", json::object()));
    CHECK(r["ok"] == false);
    CHECK(r["error"] == "unknown command");
}

TEST_CASE("profile carries mode, armMs and sampleMs, and type-checks them") {
    FakeGame g;
    json r = json::parse(run_command(g, "p8", "spike.profile",
                                     {{"on", true}, {"mode", "continuous"}, {"armMs", 30}, {"sampleMs", 3}}));
    CHECK(r["ok"] == true);
    CHECK(r["data"]["mode"] == "continuous");
    CHECK(r["data"]["armMs"].get<double>() == doctest::Approx(30.0));
    CHECK(r["data"]["sampleMs"] == 3);
    json h = json::parse(run_command(g, "p9", "spike.profile", {{"mode", "hitch"}}));
    CHECK(h["data"]["mode"] == "hitch");
    CHECK(h["data"]["on"] == true);  // mode alone keeps the profiler on
    auto err = [&](const json& args) {
        json e = json::parse(run_command(g, "p10", "spike.profile", args));
        CHECK(e["ok"] == false);
        return e["error"].get<std::string>();
    };
    CHECK(err({{"mode", 1}}) == "bad command");
    CHECK(err({{"armMs", "25"}}) == "bad command");
    CHECK(err({{"sampleMs", true}}) == "bad command");
    CHECK(err({{"mode", "fast"}}) == "bad mode");
    CHECK(err({{"armMs", 5000}}) == "bad arm");
    CHECK(err({{"sampleMs", 0}}) == "bad sample interval");
    CHECK(g.profiler.st.mode == ttwds::game::ProfMode::Hitch);  // refusals change nothing
}

TEST_CASE("setAffinity takes a decimal or hex mask, reapplyMs and priority, with no save") {
    FakeGame g;
    g.loaded = false;
    g.blocked = "loading";
    json r = json::parse(run_command(g, "a1", "spike.setAffinity", {{"mask", 128}, {"reapplyMs", 500}}));
    CHECK(r["ok"] == true);
    CHECK(r["data"]["mask"] == 128);
    CHECK(r["data"]["maskHex"] == "0x80");
    CHECK(r["data"]["managing"] == true);
    CHECK(r["data"]["reapplyMs"] == 500);
    for (const char* k : {"priority", "originalMask", "iniMask", "applies", "failures", "rewrites", "cpu"})
        CHECK_MESSAGE(r["data"].contains(k), k);

    json h = json::parse(run_command(g, "a2", "spike.setAffinity", {{"mask", "0xC0"}, {"priority", "highest"}}));
    CHECK(h["data"]["mask"] == 0xC0);
    CHECK(h["data"]["priority"] == "highest");

    for (const json& args : {json(), json::object(), json{{"mask", nullptr}}}) {  // query only
        json q = json::parse(run_command(g, "a3", "spike.setAffinity", args));
        CHECK(q["ok"] == true);
        CHECK(q["data"]["mask"] == 0xC0);
    }

    json off = json::parse(run_command(g, "a4", "spike.setAffinity", {{"mask", 0}}));
    CHECK(off["data"]["managing"] == false);
    CHECK(g.affinityCalls == 6);
}

TEST_CASE("setAffinity type-checks and validates its args") {
    FakeGame g;
    auto err = [&](const json& args) {
        json r = json::parse(run_command(g, "a5", "spike.setAffinity", args));
        CHECK(r["ok"] == false);
        return r["error"].get<std::string>();
    };
    CHECK(err({{"mask", 1.5}}) == "bad command");    // a float is no mask
    CHECK(err({{"mask", true}}) == "bad command");
    CHECK(err({{"reapplyMs", "1000"}}) == "bad command");
    CHECK(err({{"priority", 2}}) == "bad command");
    CHECK(err(json::array({128})) == "bad command");
    CHECK(err({{"mask", -1}}) == "bad mask");
    CHECK(err({{"mask", 0x100000000ll}}) == "bad mask");
    CHECK(err({{"mask", "0xZZ"}}) == "bad mask");
    CHECK(err({{"reapplyMs", 99}}) == "bad reapply");
    CHECK(err({{"priority", "idle"}}) == "bad priority");
    CHECK(g.affinity.configureCalls == 0);
}

TEST_CASE("setAffinity routes to the main thread, is light, and old games answer unknown command") {
    Subscription sub;
    auto in = classify(R"({"type":"command","id":"a6","name":"spike.setAffinity","args":{"mask":128}})", ServerInfo{}, sub);
    CHECK(in.route == Route::MainThread);
    CHECK(in.commandArgs["mask"] == 128);
    CHECK_FALSE(is_heavy_command("spike.setAffinity"));
    struct Bare : FakeGame {
        ttwds::proto::CommandResult setAffinity(const ttwds::proto::AffinityArgs& a) override {
            return ttwds::proto::IGame::setAffinity(a);
        }
    } g;
    json r = json::parse(run_command(g, "a7", "spike.setAffinity", json::object()));
    CHECK(r["error"] == "unknown command");
}

TEST_CASE("setTweak: status with no args, switches one tweak by name, with no save") {
    FakeGame g;
    g.loaded = false;
    g.blocked = "loading";
    for (const json& args : {json(), json::object(), json{{"name", nullptr}, {"on", nullptr}}}) {
        json q = json::parse(run_command(g, "t1", "spike.setTweak", args));
        REQUIRE(q["ok"] == true);
        for (const char* k : {"fastQpc", "fastTgt", "dinputPollNop", "d3d9TebTid", "dinputNoPump"}) {
            CHECK_MESSAGE(q["data"][k]["on"] == false, k);
            CHECK_MESSAGE(q["data"][k].contains("available"), k);
        }
        CHECK(q["data"]["d3d9TebTid"]["available"] == false);
        CHECK(q["data"]["d3d9TebTid"]["note"] == "needs an ARM64 host");
        CHECK_FALSE(q["data"]["fastQpc"].contains("note"));  // only when there is something to say
    }
    CHECK(g.tweaks.setCalls == 0);  // a status read switches nothing

    json on = json::parse(run_command(g, "t2", "spike.setTweak", {{"name", "fastQpc"}, {"on", true}}));
    CHECK(on["ok"] == true);
    CHECK(on["data"]["fastQpc"]["on"] == true);
    json tgt = json::parse(run_command(g, "t3", "spike.setTweak", {{"name", "FASTTGT"}, {"on", true}}));
    CHECK(tgt["data"]["fastTgt"]["on"] == true);
    // fastQpc off takes fastTgt with it; the reply shows both.
    json off = json::parse(run_command(g, "t4", "spike.setTweak", {{"name", "fastQpc"}, {"on", false}}));
    CHECK(off["data"]["fastQpc"]["on"] == false);
    CHECK(off["data"]["fastTgt"]["on"] == false);
    json poll = json::parse(run_command(g, "t5", "spike.setTweak", {{"name", "dinputPollNop"}, {"on", true}}));
    CHECK(poll["data"]["dinputPollNop"]["on"] == true);
}

TEST_CASE("setTweak type-checks its args and passes the control's errors through") {
    FakeGame g;
    auto err = [&](const json& args) {
        json r = json::parse(run_command(g, "t6", "spike.setTweak", args));
        CHECK(r["ok"] == false);
        return r["error"].get<std::string>();
    };
    CHECK(err({{"name", "fastQpc"}}) == "bad command");  // a name needs on, and on a name
    CHECK(err({{"on", true}}) == "bad command");
    CHECK(err({{"name", 1}, {"on", true}}) == "bad command");
    CHECK(err({{"name", "fastQpc"}, {"on", 1}}) == "bad command");
    CHECK(err({{"name", "fastQpc"}, {"on", "true"}}) == "bad command");
    CHECK(err(json::array({"fastQpc"})) == "bad command");
    CHECK(g.tweakCalls == 0);
    CHECK(err({{"name", "turbo"}, {"on", true}}) == "bad tweak");
    CHECK(err({{"name", "d3d9TebTid"}, {"on", true}}) == "not available (see status)");
    CHECK(err({{"name", "fastTgt"}, {"on", true}}) == "fastTgt needs fastQpc on");
}

TEST_CASE("setTweak routes to the main thread, is light, and old games answer unknown command") {
    Subscription sub;
    auto in = classify(R"({"type":"command","id":"t7","name":"spike.setTweak","args":{"name":"fastQpc","on":false}})",
                       ServerInfo{}, sub);
    CHECK(in.route == Route::MainThread);
    CHECK(in.commandArgs["on"] == false);
    CHECK_FALSE(is_heavy_command("spike.setTweak"));
    struct Bare : FakeGame {
        ttwds::proto::CommandResult setTweak(const ttwds::proto::TweakArgs& a) override {
            return ttwds::proto::IGame::setTweak(a);
        }
    } g;
    json r = json::parse(run_command(g, "t8", "spike.setTweak", json::object()));
    CHECK(r["error"] == "unknown command");
    CHECK(ttwds::game::tweak_command(nullptr, ttwds::proto::TweakArgs{}).error == "tweaks unavailable");
}
