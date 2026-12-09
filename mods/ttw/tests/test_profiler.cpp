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

// FalloutNV.exe at 0x00400000 (.text 0x00401000-0x00FDF000, data after it), d3d9 and ntdll.
ModuleMap test_map() {
    ModuleMap m;
    m.set({{0x7BC00000, 0x00100000, "ntdll"},
           {0x00400000, 0x00E00000, "FalloutNV"},
           {0x10000000, 0x00100000, "d3d9"}},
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

// 15 samples: 8 in FalloutNV (two EIPs), 4 in d3d9 called from the exe, 2 in ntdll, 1 unknown.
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
        " | exe-caller 0x0086E2D0(4) 0x0086E1A4(2)";
    CHECK(prof_frame_line(87300, a, m) == "prof: frame 87.3ms n=15 susp=42us" + tail);
    CHECK(prof_frame_line(20049, ProfAggregate{}, m) == "prof: frame 20.0ms n=0 susp=0us (no samples)");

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
    const nlohmann::json j = profiler_status_json(s);
    CHECK(j == nlohmann::json{{"on", true}, {"thresholdMs", 33.0}, {"samples", 27000}, {"avgSuspendUs", 41},
                              {"maxSuspendUs", 900}, {"failures", 2}, {"intervalMs", 4}, {"dropped", 7}});

    CHECK(profile_command(nullptr, true, std::nullopt).error == "profiler unavailable");
    FakeProfiler p;
    auto r = profile_command(&p, true, 30.0);
    CHECK(r.ok);
    CHECK(r.data["on"] == true);
    CHECK(r.data["thresholdMs"].get<double>() == doctest::Approx(30.0));
    r = profile_command(&p, false, 0.0);  // a bad threshold applies nothing, not even "off"
    CHECK_FALSE(r.ok);
    CHECK(r.error == "bad threshold");
    CHECK(p.st.on);
    CHECK(p.configureCalls == 1);
    r = profile_command(&p, std::nullopt, std::nullopt);
    CHECK(r.ok);
    CHECK(p.configureCalls == 2);
}
