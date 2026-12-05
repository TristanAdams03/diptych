#include <doctest/doctest.h>

#include <optional>
#include <string>

#include <nlohmann/json.hpp>

#include "core/kh1_watch.h"
#include "core/kh2_commands.h"
#include "core/log_ring.h"
#include "fake_memory.h"

using namespace diptych::core;
using nlohmann::json;

TEST_CASE("kh2.probe reads memory and checks bounds/support") {
    FakeMemory m;
    m.set(0x09A98B0, 0x4B);
    m.set(0x09A98B1, 0x48);

    const json ok = json::parse(run_kh2_command(m, true, "p1", "kh2.probe", {{"offset", 0x09A98B0}, {"length", 2}}));
    CHECK(ok["type"] == "result");
    CHECK(ok["id"] == "p1");
    CHECK(ok["ok"] == true);
    CHECK(ok["data"]["hex"] == "4b48");

    const json oob =
        json::parse(run_kh2_command(m, true, "p2", "kh2.probe", {{"offset", m.image_size()}, {"length", 1}}));
    CHECK(oob["ok"] == false);
    CHECK(oob["error"] == "out of range");

    const json unsup = json::parse(run_kh2_command(m, false, "p3", "kh2.probe", {{"offset", 0}, {"length", 1}}));
    CHECK(unsup["ok"] == false);
    CHECK(unsup["error"] == "unsupported build");
}

TEST_CASE("kh2.watch validates and replaces client watch set") {
    FakeMemory m;
    m.set(0x09ABC50, 0xA5);
    std::optional<WatchSet> watch;

    const json setRes = json::parse(run_kh2_command(
        m, true, "w1", "kh2.watch", {{"regions", json::array({{{"offset", 0x09ABC50}, {"length", 1}}})}}, nullptr,
        &watch));
    CHECK(setRes["ok"] == true);
    CHECK(setRes["data"]["count"] == 1);
    REQUIRE(watch.has_value());
    CHECK(read_watch(m, *watch) == json::array({{{"offset", 0x09ABC50}, {"hex", "a5"}}}));

    const json clearRes =
        json::parse(run_kh2_command(m, true, "w2", "kh2.watch", {{"regions", json::array()}}, nullptr, &watch));
    CHECK(clearRes["ok"] == true);
    CHECK(clearRes["data"]["count"] == 0);
    REQUIRE(watch.has_value());
    CHECK(watch->regions.empty());

    const json badRes = json::parse(run_kh2_command(m, true, "w3", "kh2.watch", json::array(), nullptr, &watch));
    CHECK(badRes["ok"] == false);
    CHECK(badRes["error"] == "bad command");
}

TEST_CASE("kh2.log works on unsupported builds and unknown commands fail cleanly") {
    FakeMemory m;
    LogRing ring;
    ring.add("diptych_kh2 loaded", true);
    ring.add("steady state");

    const json logRes = json::parse(run_kh2_command(m, false, "l1", "kh2.log", json::object(), &ring));
    CHECK(logRes["ok"] == true);
    CHECK(logRes["data"]["lines"] == json::array({"diptych_kh2 loaded", "steady state"}));

    const json unk = json::parse(run_kh2_command(m, true, "u1", "kh1.pressInput", json::object()));
    CHECK(unk["ok"] == false);
    CHECK(unk["error"] == "unknown command");
}
