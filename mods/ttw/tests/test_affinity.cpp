// Portable core of main-thread core control (game/affinity.h): mask parsing, the re-apply timing,
// the per-window CPU histogram and spike.setAffinity's shared validation.
#include <doctest/doctest.h>

#include <cmath>
#include <limits>
#include <string>

#include "fake_game.h"
#include "game/affinity.h"

using namespace ttwds::game;

TEST_CASE("cpu masks: hex or decimal, 0 allowed, 32 bits at most") {
    uint32_t m = 7;
    CHECK(parse_cpu_mask("0x80", m));
    CHECK(m == 0x80);
    CHECK(parse_cpu_mask("0XC0", m));
    CHECK(m == 0xC0);
    CHECK(parse_cpu_mask("0xff", m));
    CHECK(m == 0xFF);
    CHECK(parse_cpu_mask("128", m));
    CHECK(m == 128);
    CHECK(parse_cpu_mask("0", m));
    CHECK(m == 0);
    CHECK(parse_cpu_mask("0xFFFFFFFF", m));
    CHECK(m == 0xFFFFFFFFu);
    CHECK(parse_cpu_mask("4294967295", m));
    CHECK(m == 0xFFFFFFFFu);
    m = 5;
    for (const char* bad : {"", "0x", "0x1FFFFFFFF", "4294967296", "-1", "12a", " 1", "0x8g", "0b1", "1.5"}) {
        CHECK_FALSE_MESSAGE(parse_cpu_mask(bad, m), bad);
    }
    CHECK(m == 5);  // untouched by every refusal
    CHECK(cpu_mask_hex(0x80) == "0x80");
    CHECK(cpu_mask_hex(0) == "0x0");
    CHECK(cpu_in_mask(7, 0x80));
    CHECK_FALSE(cpu_in_mask(6, 0x80));
    CHECK(cpu_in_mask(0, 0x1));
    CHECK_FALSE(cpu_in_mask(40, 0xFFFFFFFFu));  // beyond a 32-bit mask
}

TEST_CASE("re-apply timing: at once on the first try, then every ReapplyMs") {
    CHECK(reapply_due(5000, 0, 1000, false));    // never tried: now
    CHECK_FALSE(reapply_due(5999, 5000, 1000, true));
    CHECK(reapply_due(6000, 5000, 1000, true));  // inclusive
    CHECK(reapply_due(4000, 5000, 1000, true));  // clock went backwards: re-apply rather than wait
    CHECK(valid_reapply_ms(100.0));
    CHECK(valid_reapply_ms(10000.0));
    CHECK_FALSE(valid_reapply_ms(99.0));
    CHECK_FALSE(valid_reapply_ms(10001.0));
    CHECK_FALSE(valid_reapply_ms(150.5));
    CHECK_FALSE(valid_reapply_ms(std::numeric_limits<double>::quiet_NaN()));
}

TEST_CASE("thread priority names") {
    ThreadPriority p = ThreadPriority::Normal;
    CHECK(parse_thread_priority("highest", p));
    CHECK(p == ThreadPriority::Highest);
    CHECK(parse_thread_priority("Normal", p));
    CHECK(p == ThreadPriority::Normal);
    CHECK_FALSE(parse_thread_priority("realtime", p));
    CHECK(std::string(thread_priority_name(ThreadPriority::Highest)) == "highest");
    CHECK(std::string(thread_priority_name(ThreadPriority::Normal)) == "normal");
}

TEST_CASE("cpu histogram: shares per CPU, stolen frames and rewrites while managed") {
    CpuHistogram h;
    CHECK(h.summary().empty());
    for (int i = 0; i < 31; ++i) h.add(3, 0);
    for (int i = 0; i < 22; ++i) h.add(4, 0);
    for (int i = 0; i < 45; ++i) h.add(6, 0);
    for (int i = 0; i < 2; ++i) h.add(7, 0);
    CHECK(h.summary() == " | cpu 3:31% 4:22% 6:45% 7:2%");  // not managed: no stolen count

    h.reset();
    for (int i = 0; i < 90; ++i) h.add(7, 0x80);  // pinned to the prime core ...
    for (int i = 0; i < 10; ++i) h.add(5, 0x80);  // ... except where the vendor service won
    h.rewrites = 3;
    CHECK(h.frames == 100);
    CHECK(h.managedFrames == 100);
    CHECK(h.stolen == 10);
    CHECK(h.summary() == " | cpu 5:10% 7:90% stolen=10 rewritten=3");

    h.reset();
    h.add(9, 0);  // a CPU past the 8 we name
    h.add(2, 0);
    CHECK(h.beyond == 1);
    CHECK(h.summary() == " | cpu 2:50% 8+:50%");
}

TEST_CASE("affinity status reply and the shared spike.setAffinity logic") {
    AffinityStatus s;
    s.mask = 0x80;
    s.reapplyMs = 500;
    s.priority = ThreadPriority::Highest;
    s.originalMask = 0xDF;
    s.applies = 12;
    s.failures = 1;
    s.rewrites = 4;
    s.cpu = 7;
    CHECK(affinity_status_json(s) == nlohmann::json{{"mask", 128}, {"maskHex", "0x80"}, {"managing", true},
                                                    {"reapplyMs", 500}, {"priority", "highest"},
                                                    {"originalMask", 0xDF}, {"iniMask", 0}, {"applies", 12},
                                                    {"failures", 1}, {"rewrites", 4}, {"cpu", 7}});

    using ttwds::proto::AffinityArgs;
    AffinityArgs set;
    set.mask = "0x80";
    CHECK(affinity_command(nullptr, set).error == "affinity unavailable");
    FakeAffinity a;
    auto r = affinity_command(&a, set);
    CHECK(r.ok);
    CHECK(r.data["mask"] == 128);
    CHECK(r.data["managing"] == true);
    CHECK(r.data["originalMask"] == 0xFF);

    auto err = [&](AffinityArgs x) {
        auto res = affinity_command(&a, x);
        CHECK_FALSE(res.ok);
        return res.error;
    };
    AffinityArgs m1;
    m1.mask = "-1";
    CHECK(err(m1) == "bad mask");
    AffinityArgs r1;
    r1.reapplyMs = 50;
    CHECK(err(r1) == "bad reapply");
    AffinityArgs p1;
    p1.priority = "realtime";
    CHECK(err(p1) == "bad priority");
    AffinityArgs both;  // a bad field anywhere: nothing is applied
    both.mask = "0x40";
    both.reapplyMs = 20000;
    CHECK(err(both) == "bad reapply");
    CHECK(a.st.mask == 0x80);
    CHECK(a.configureCalls == 1);

    AffinityArgs stop;
    stop.mask = "0";
    stop.priority = "highest";
    stop.reapplyMs = 250;
    r = affinity_command(&a, stop);
    CHECK(r.ok);
    CHECK(r.data["managing"] == false);
    CHECK(r.data["priority"] == "highest");
    CHECK(r.data["reapplyMs"] == 250);

    a.error = "mask outside the process cpus";
    AffinityArgs far;
    far.mask = "0x100";
    CHECK(err(far) == "mask outside the process cpus");
}
