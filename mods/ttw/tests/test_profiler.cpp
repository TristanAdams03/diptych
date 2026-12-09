// Portable core of the sampling slow-frame profiler (game/profiler.h): the lock-free ring the
// sampler thread writes, module lookup, aggregation, log lines, the line budget and spike.profile.
#include <doctest/doctest.h>

#include <cstdint>
#include <limits>
#include <string>
#include <thread>
#include <vector>

#include "fake_game.h"
#include "game/profiler.h"

using namespace ttwds::game;

namespace {

// FalloutNV.exe at 0x00400000 (.text 0x00401000-0x00FDF000, data after it), d3d9 and ntdll with
// their code sections (header page and data outside them).
ModuleMap test_map() {
    ModuleMap m;
    m.set({{0x7BC00000, 0x00100000, "ntdll", 0x7BC01000, 0x7BC90000},
           {0x00400000, 0x00E00000, "FalloutNV", 0, 0},
           {0x10000000, 0x00100000, "d3d9", 0x10001000, 0x10080000}},
          0x00400000, 0x00401000, 0x00FDF000);
    return m;
}

ProfSample sample(uint32_t eip, std::vector<uint32_t> stack = {}, uint32_t suspendNs = 42000) {
    ProfSample s;
    s.eip = eip;
    s.suspendNs = suspendNs;
    s.nStack = static_cast<uint8_t>(stack.size());
    for (size_t i = 0; i < stack.size() && i < kProfStackDwords; ++i) s.stack[i] = stack[i];
    return s;
}

// 15 samples: 8 in FalloutNV (two EIPs), 4 in d3d9 called from the exe, 2 in ntdll, 1 unknown
// (outside every module: walked like a host call, but with no stack to walk).
void fill(ProfAggregate& a, const ModuleMap& m, bool detail) {
    for (int i = 0; i < 5; ++i) a.add(sample(0x00C3A1F0), m, detail);
    for (int i = 0; i < 3; ++i) a.add(sample(0x00C3A200), m, detail);
    // 0x2A: not code; 0x01100000: inside FalloutNV but past .text (data); 0x0086E2D0: the caller.
    for (int i = 0; i < 4; ++i) a.add(sample(0x1001A2B0, {0x0000002A, 0x01100000, 0x0086E2D0, 0x00401234}), m, detail);
    // 0x10000010: a d3d9 return address first; the first exe .text dword wins.
    for (int i = 0; i < 2; ++i) a.add(sample(0x7BC41234, {0x10000010, 0x0086E1A4}), m, detail);
    a.add(sample(0x12345678), m, detail);
}

}  // namespace

TEST_CASE("profiler ring: order, full drops, wrap-around and clear") {
    SpscRing<int, 4> r;
    CHECK(r.front() == nullptr);
    for (int i = 1; i <= 4; ++i) CHECK(r.push(i));
    CHECK_FALSE(r.push(5));  // full: the new sample is dropped, never blocks
    CHECK(r.dropped() == 1);
    REQUIRE(r.front() != nullptr);
    CHECK(*r.front() == 1);
    r.pop();
    CHECK(r.push(6));
    std::vector<int> got;
    while (const int* v = r.front()) {
        got.push_back(*v);
        r.pop();
    }
    CHECK(got == std::vector<int>{2, 3, 4, 6});
    for (int i = 0; i < 3; ++i) CHECK(r.push(10 + i));
    r.clear();
    CHECK(r.front() == nullptr);
    r.resetDropped();
    CHECK(r.dropped() == 0);
}

TEST_CASE("profiler ring: a real producer thread and the consumer see every value in order") {
    SpscRing<uint32_t, 64> r;
    constexpr uint32_t kN = 200000;
    std::thread producer([&] {
        for (uint32_t i = 0; i < kN; ++i)
            while (!r.push(i)) std::this_thread::yield();
    });
    uint32_t expect = 0;
    bool inOrder = true;
    while (expect < kN) {
        if (const uint32_t* v = r.front()) {
            if (*v != expect) inOrder = false;
            ++expect;
            r.pop();
        } else {
            std::this_thread::yield();
        }
    }
    producer.join();
    CHECK(inOrder);
    CHECK(r.front() == nullptr);
}

TEST_CASE("module display names drop only a trailing .exe / .dll") {
    CHECK(module_display_name("FalloutNV.exe") == "FalloutNV");
    CHECK(module_display_name("d3d9.DLL") == "d3d9");
    CHECK(module_display_name("nvse_1_4.dll") == "nvse_1_4");
    CHECK(module_display_name("dxvk.conf") == "dxvk.conf");
    CHECK(module_display_name("dll") == "dll");
}

TEST_CASE("module map: lookup, unknown addresses, labels and the exe .text") {
    const ModuleMap m = test_map();
    CHECK(m.size() == 3);
    CHECK(m.baseOf(0x00400000) == 0x00400000);
    CHECK(m.baseOf(0x011FFFFF) == 0x00400000);
    CHECK(m.baseOf(0x01200000) == 0);  // one past the end
    CHECK(m.baseOf(0x003FFFFF) == 0);  // below every module
    CHECK(m.baseOf(0x7BCFFFFF) == 0x7BC00000);
    CHECK(m.find(0x20000000) == -1);   // in a gap
    CHECK(m.nameOfBase(0x10000000) == "d3d9");
    CHECK(m.nameOfBase(0) == "?");
    CHECK(m.nameOfBase(0x10000001) == "?");
    CHECK(m.inExe(0x00C3A1F0));
    CHECK_FALSE(m.inExe(0x1001A2B0));
    CHECK(m.inExeText(0x0086E2D0));
    CHECK_FALSE(m.inExeText(0x01100000));  // exe data, not code
    CHECK(m.label(0x00C3A1F0) == "FalloutNV:0x00C3A1F0");  // the exe as an absolute VA
    CHECK(m.label(0x1001A2B0) == "d3d9+0x1A2B0");          // DLLs as module + RVA
    CHECK(m.label(0x12345678) == "?:0x12345678");
    CHECK(m.textBegin() == 0x00401000);
    CHECK(m.textEnd() == 0x00FDF000);
}

TEST_CASE("aggregate: module shares, top EIPs and exe callers") {
    const ModuleMap m = test_map();
    ProfAggregate a;
    fill(a, m, true);
    CHECK(a.samples() == 15);
    CHECK(a.unknown() == 1);
    CHECK(a.avgSuspendUs() == 42);
    CHECK(a.moduleShares(m) == "FalloutNV 53% d3d9 27% ntdll 13% ? 7%");
    CHECK(a.moduleShares(m, 2) == "FalloutNV 53% d3d9 27% other 20%");
    CHECK(a.topEips(m) ==
          "FalloutNV:0x00C3A1F0(5) d3d9+0x1A2B0(4) FalloutNV:0x00C3A200(3) ntdll+0x41234(2) ?:0x12345678(1)");
    CHECK(a.topEips(m, 2) == "FalloutNV:0x00C3A1F0(5) d3d9+0x1A2B0(4)");
    CHECK(a.topExeCallers() == "0x0086E2D0(4) 0x0086E1A4(2)");

    ProfAggregate normal;  // baseline: module shares only
    fill(normal, m, false);
    CHECK(normal.moduleShares(m) == a.moduleShares(m));
    CHECK(normal.topEips(m).empty());
    CHECK(normal.topExeCallers().empty());

    ProfAggregate w;
    w.merge(a);
    w.merge(a);
    w.add(sample(0x00C3A1F0, {}, 900000), m, true);
    CHECK(w.samples() == 31);
    CHECK(w.maxSuspendUs() == 900);
    CHECK(w.topEips(m, 1) == "FalloutNV:0x00C3A1F0(11)");
    CHECK(w.topExeCallers(1) == "0x0086E2D0(8)");
    w.reset();
    CHECK(w.samples() == 0);
    CHECK(w.moduleShares(m).empty());
}

TEST_CASE("log lines for a slow frame and the 30 s window") {
    const ModuleMap m = test_map();
    ProfAggregate a;
    fill(a, m, true);
    const std::string tail =
        " | FalloutNV 53% d3d9 27% ntdll 13% ? 7%"
        " | eip FalloutNV:0x00C3A1F0(5) d3d9+0x1A2B0(4) FalloutNV:0x00C3A200(3) ntdll+0x41234(2) ?:0x12345678(1)"
        " | exe-caller 0x0086E2D0(4) 0x0086E1A4(2)"
        " | host-call ?/exe:?(1)";
    ProfFrameInfo f;
    f.frameUs = 87300;
    f.paceUs = 0;
    f.pluginUs = 85;
    f.cell = "Megaton";
    CHECK(prof_frame_line(f, a, m) == "prof: frame 87.3ms n=15 susp=42us pace=0us plugin=85us cell=Megaton" + tail);
    ProfFrameInfo g;
    g.frameUs = 20049;
    g.paceUs = 3;
    CHECK(prof_frame_line(g, ProfAggregate{}, m) ==
          "prof: frame 20.0ms n=0 susp=0us pace=3us plugin=0us cell=? (no samples)");

    ProfAggregate normal;
    fill(normal, m, false);
    CHECK(prof_normal_line("30s", 1750, normal, m) ==
          "prof (30s): normal frames=1750 n=15 susp=42us | FalloutNV 53% d3d9 27% ntdll 13% ? 7%");
    CHECK(prof_normal_line("menu", 0, ProfAggregate{}, m) == "prof (menu): normal frames=0 n=0 susp=0us");

    ProfLineBudget b;
    b.lines = 10;
    b.dropped = 35;
    CHECK(prof_slow_line("30s", 45, 20.0, b, a, m) ==
          "prof (30s): slow frames=45 (>=20ms) n=15 susp=42us lines=10 dropped=35" + tail);
    CHECK(prof_slow_line("off", 1, 12.5, ProfLineBudget{}, ProfAggregate{}, m) ==
          "prof (off): slow frames=1 (>=12.5ms) n=0 susp=0us lines=0 dropped=0");
}

TEST_CASE("line budget: hitches first, at most 4 minor lines and 12 in all per window") {
    ProfLineBudget b;
    for (int i = 0; i < 4; ++i) CHECK(b.take(25000));
    CHECK_FALSE(b.take(49999));  // a 5th sub-50 ms frame waits for the next window
    for (int i = 0; i < 8; ++i) CHECK(b.take(50000));  // hitches still get the remaining 8
    CHECK_FALSE(b.take(125000));
    CHECK(b.lines == 12);
    CHECK(b.minorLines == 4);
    CHECK(b.dropped == 2);
    b.reset();
    CHECK(b.take(21000));
}

TEST_CASE("profile threshold, status reply and the shared spike.profile logic") {
    CHECK(valid_profile_threshold(1.0));
    CHECK(valid_profile_threshold(20.0));
    CHECK(valid_profile_threshold(1000.0));
    CHECK_FALSE(valid_profile_threshold(0.99));
    CHECK_FALSE(valid_profile_threshold(1000.5));
    CHECK_FALSE(valid_profile_threshold(std::numeric_limits<double>::quiet_NaN()));

    ProfilerStatus s;
    s.on = true;
    s.thresholdMs = 33.0;
    s.samples = 27000;
    s.avgSuspendUs = 41;
    s.maxSuspendUs = 900;
    s.failures = 2;
    s.intervalMs = 4;
    s.dropped = 7;
    s.mode = ProfMode::Continuous;
    s.armMs = 25.0;
    s.sampleMs = 2;
    const nlohmann::json j = profiler_status_json(s);
    CHECK(j == nlohmann::json{{"on", true}, {"mode", "continuous"}, {"thresholdMs", 33.0}, {"armMs", 25.0},
                              {"sampleMs", 2}, {"samples", 27000}, {"avgSuspendUs", 41}, {"maxSuspendUs", 900},
                              {"failures", 2}, {"intervalMs", 4}, {"dropped", 7}});

    using ttwds::proto::ProfileArgs;
    ProfileArgs onArgs;
    onArgs.on = true;
    CHECK(profile_command(nullptr, onArgs).error == "profiler unavailable");
    FakeProfiler p;
    ProfileArgs a;
    a.on = true;
    a.thresholdMs = 30.0;
    auto r = profile_command(&p, a);
    CHECK(r.ok);
    CHECK(r.data["on"] == true);
    CHECK(r.data["mode"] == "hitch");
    CHECK(r.data["thresholdMs"].get<double>() == doctest::Approx(30.0));
    ProfileArgs bad;
    bad.on = false;
    bad.thresholdMs = 0.0;
    r = profile_command(&p, bad);  // a bad threshold applies nothing, not even "off"
    CHECK_FALSE(r.ok);
    CHECK(r.error == "bad threshold");
    CHECK(p.st.on);
    CHECK(p.configureCalls == 1);
    r = profile_command(&p, ProfileArgs{});
    CHECK(r.ok);
    CHECK(p.configureCalls == 2);

    auto err = [&](ProfileArgs x) {
        auto res = profile_command(&p, x);
        CHECK_FALSE(res.ok);
        return res.error;
    };
    ProfileArgs m1;
    m1.mode = "sometimes";
    CHECK(err(m1) == "bad mode");
    ProfileArgs m2;
    m2.mode = "on";  // the INI's alias, not a command mode
    CHECK(err(m2) == "bad mode");
    ProfileArgs a1;
    a1.armMs = 0.5;
    CHECK(err(a1) == "bad arm");
    ProfileArgs s1;
    s1.sampleMs = 2.5;  // whole ms only (Sleep)
    CHECK(err(s1) == "bad sample interval");
    ProfileArgs s2;
    s2.sampleMs = 51;
    CHECK(err(s2) == "bad sample interval");
    CHECK(p.configureCalls == 2);  // none of those reached the profiler

    ProfileArgs all;
    all.mode = "continuous";
    all.armMs = 40;
    all.sampleMs = 3;
    r = profile_command(&p, all);
    CHECK(r.ok);
    CHECK(r.data["mode"] == "continuous");
    CHECK(r.data["armMs"].get<double>() == doctest::Approx(40.0));
    CHECK(r.data["sampleMs"] == 3);
}

TEST_CASE("hitch arming: sample only a frame that has already run ArmMs, and not a load screen") {
    constexpr int64_t ms = 1000000;
    const int64_t start = 5000 * ms;
    CHECK_FALSE(hitch_should_sample(0, 30 * ms, 25 * ms));               // no frame published yet
    CHECK_FALSE(hitch_should_sample(start, start + 24 * ms, 25 * ms));
    CHECK(hitch_should_sample(start, start + 25 * ms, 25 * ms));         // inclusive
    CHECK(hitch_should_sample(start, start + 120 * ms, 25 * ms));
    CHECK(hitch_should_sample(start, start + 1999 * ms, 25 * ms));
    CHECK_FALSE(hitch_should_sample(start, start + 2000 * ms, 25 * ms));  // >= 2 s: a load, not a hitch
    CHECK_FALSE(hitch_should_sample(start, start - 1, 25 * ms));          // a frame started after "now"
}

TEST_CASE("sampler schedule: 2 ms idle ticks, SampleMs while armed, 1 ms continuous, back-off floor 4 ms") {
    CHECK(prof_sleep_ms(ProfMode::Hitch, false, 2, false) == kProfHitchTickMs);
    CHECK(prof_sleep_ms(ProfMode::Hitch, true, 2, false) == 2);
    CHECK(prof_sleep_ms(ProfMode::Hitch, true, 5, false) == 5);
    CHECK(prof_sleep_ms(ProfMode::Hitch, true, 2, true) == 4);
    CHECK(prof_sleep_ms(ProfMode::Hitch, true, 5, true) == 5);
    CHECK(prof_sleep_ms(ProfMode::Hitch, false, 2, true) == 4);
    CHECK(prof_sleep_ms(ProfMode::Continuous, false, 2, false) == 1);
    CHECK(prof_sleep_ms(ProfMode::Continuous, true, 9, true) == 4);
}

TEST_CASE("hitch mode suspends the main thread only inside a hitch") {
    // Replays the sampler loop against a timeline: 300 frames of 16.7 ms, one 80 ms hitch at frame
    // 150. Counts the suspends the sampler would make (each sample also takes ~0.5 ms here).
    constexpr int64_t ms = 1000000;
    std::vector<std::pair<int64_t, int64_t>> frames;  // [start, end)
    int64_t t = 1000 * ms;
    for (int i = 0; i < 300; ++i) {
        const int64_t len = i == 150 ? 80 * ms : 16700000;
        frames.push_back({t, t + len});
        t += len;
    }
    auto frameStartAt = [&](int64_t now) {
        for (const auto& [b, e] : frames)
            if (now >= b && now < e) return b;
        return int64_t{0};
    };
    int suspendsInHitch = 0, suspendsElsewhere = 0;
    bool armed = false;
    for (int64_t now = frames.front().first; now < frames.back().second;) {
        now += static_cast<int64_t>(prof_sleep_ms(ProfMode::Hitch, armed, 2, false)) * ms;
        armed = hitch_should_sample(frameStartAt(now), now, 25 * ms);
        if (!armed) continue;
        (frameStartAt(now) == frames[150].first ? suspendsInHitch : suspendsElsewhere) += 1;
        now += 500000;  // the suspend + GetThreadContext itself
    }
    CHECK(suspendsElsewhere == 0);
    CHECK(suspendsInHitch >= 20);  // (80 - 25) ms at one per ~2.5 ms
    CHECK(suspendsInHitch <= 28);
}

TEST_CASE("host-call samples: first return address in any module and the first in the exe") {
    const ModuleMap m = test_map();
    CHECK(is_host_call(0x00010000, m));  // the FEX trampoline
    CHECK(is_host_call(0x000100FF, m));
    CHECK(is_host_call(0x12345678, m));  // in no module
    CHECK_FALSE(is_host_call(0x1001A2B0, m));
    CHECK(m.inCode(0x10002000));
    CHECK_FALSE(m.inCode(0x10000010));   // d3d9's header page, not code
    CHECK_FALSE(m.inCode(0x10090000));   // d3d9 data
    CHECK(m.inCode(0x0086E2D0));         // the exe's code is its .text
    CHECK_FALSE(m.inCode(0x01100000));
    CHECK_FALSE(m.inCode(0x12345678));

    ProfAggregate a;
    // 3x: the trampoline called from ntdll code, itself called from the game (data dwords skipped).
    for (int i = 0; i < 3; ++i)
        a.add(sample(0x00010000, {0x00010002, 0x10000010, 0x7BC41000, 0x10002000, 0x0086E2D0}), m, true);
    // 2x: straight from the game.
    for (int i = 0; i < 2; ++i) a.add(sample(0x00010002, {0x0000002A, 0x0086E1A4}), m, true);
    // 1x: from d3d9 with no game frame in the 16 copied dwords.
    a.add(sample(0x00010000, {0x10002000}), m, true);
    CHECK(a.samples() == 6);
    CHECK(a.unknown() == 0);  // the trampoline has its own bucket, never "?"
    CHECK(a.moduleShares(m) == "host-call 100%");
    CHECK(a.topHostCallers(m) == "ntdll+0x41000/exe:0x0086E2D0(3) exe:0x0086E1A4(2) d3d9+0x2000/exe:?(1)");
    CHECK(a.topExeCallers() == "0x0086E2D0(3) 0x0086E1A4(2)");
    CHECK(a.topEips(m) == "?:0x00010000(4) ?:0x00010002(2)");

    ProfAggregate b;  // normal-frame baseline: buckets only, no caller walk
    b.add(sample(0x00010000, {0x7BC41000}), m, false);
    CHECK(b.moduleShares(m) == "host-call 100%");
    CHECK(b.topHostCallers(m).empty());
    b.merge(a);
    CHECK(b.topHostCallers(m, 1) == "ntdll+0x41000/exe:0x0086E2D0(3)");
}

TEST_CASE("profiler modes and the hitch window line") {
    ProfMode md = ProfMode::Continuous;
    CHECK(parse_prof_mode("hitch", md));
    CHECK(md == ProfMode::Hitch);
    CHECK(parse_prof_mode("continuous", md));
    CHECK(md == ProfMode::Continuous);
    CHECK_FALSE(parse_prof_mode("on", md));
    CHECK_FALSE(parse_prof_mode("Hitch", md));
    CHECK(std::string(prof_mode_name(ProfMode::Hitch)) == "hitch");
    CHECK(std::string(prof_mode_name(ProfMode::Continuous)) == "continuous");
    CHECK(valid_profile_arm(25.0));
    CHECK_FALSE(valid_profile_arm(0.0));
    CHECK(valid_profile_sample(1.0));
    CHECK(valid_profile_sample(50.0));
    CHECK_FALSE(valid_profile_sample(0.0));
    CHECK_FALSE(valid_profile_sample(1.5));
    CHECK(prof_hitch_line("30s", 25.0, 2, 1790, 45, 20.0, 12) ==
          "prof (30s): hitch arm=25ms every 2ms frames=1790 slow=45 (>=20ms) sampled=12");
}
