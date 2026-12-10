#include <doctest/doctest.h>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <limits>
#include <random>
#include <sstream>
#include <string>
#include <vector>
#include "game/config.h"
#include "game/doctor.h"
#include "game/format.h"
#include "game/log.h"
#include "game/pacer.h"
#include "game/perf.h"
#include "test_paths.h"

using namespace ttwds::game;

TEST_CASE("config defaults when empty") {
    Config c = parse_config("");
    CHECK(c.bind == "127.0.0.1");
    CHECK(c.port == 7960);
    CHECK(c.logLevel == LogLevel::Info);
    CHECK(c.warnings.empty());
}

TEST_CASE("config parses sections, comments, whitespace and case") {
    Config c = parse_config(
        "; comment\r\n"
        "# also a comment\n"
        "[server]\n"
        "  BindAddress = 127.0.0.2  \n"
        "PORT=7961\n"
        "\n"
        "[Debug]\n"
        "LogLevel = DEBUG ; trailing comment\n");
    CHECK(c.bind == "127.0.0.2");
    CHECK(c.port == 7961);
    CHECK(c.logLevel == LogLevel::Debug);
    CHECK(c.warnings.empty());
}

TEST_CASE("config keys outside their section are ignored") {
    Config c = parse_config("Port=7999\n[Debug]\nPort=7998\nLogLevel=off\n");
    CHECK(c.port == 7960);
    CHECK(c.logLevel == LogLevel::Off);
}

TEST_CASE("config rejects bad values with warnings") {
    Config c = parse_config("[Server]\nBindAddress=0.0.0.0\nPort=abc\n[Debug]\nLogLevel=loud\n");
    CHECK(c.bind == "127.0.0.1");
    CHECK(c.port == 7960);
    CHECK(c.logLevel == LogLevel::Info);
    CHECK(c.warnings.size() == 3);
    for (const char* p : {"0", "65536", "-1", "7786", "7787", "7788", "8765", "27000", "28000", "79600"}) {
        Config d = parse_config(std::string("[Server]\nPort=") + p + "\n");
        CHECK_MESSAGE(d.port == 7960, p);
        CHECK(d.warnings.size() == 1);
    }
    CHECK(parse_config("[Server]\nPort=65535\n").port == 65535);
    CHECK(parse_config("[Server]\nBindAddress=localhost\n").bind == "127.0.0.1");
}

TEST_CASE("shipped ini parses cleanly") {
    std::ifstream f(ttwds_test::resolve_path(INI_PATH));
    REQUIRE(f.good());
    std::stringstream ss;
    ss << f.rdbuf();
    Config c = parse_config(ss.str());
    CHECK(c.bind == "127.0.0.1");
    CHECK(c.port == 7960);
    CHECK(c.logLevel == LogLevel::Info);
    CHECK(c.frameCapHz == 0.0);  // shipped off: GameNative's own limiter stays in charge
    CHECK_FALSE(c.profilerOn);   // measurement only, never on by default
    CHECK(c.profilerThresholdMs == doctest::Approx(20.0));
    CHECK(c.profilerArmMs == doctest::Approx(25.0));
    CHECK(c.profilerSampleMs == 2);
    CHECK(c.affinityMask == 0);  // shipped: the main thread's mask is left alone
    CHECK(c.affinityReapplyMs == 1000);
    CHECK_FALSE(c.affinityHighestPriority);
    CHECK(c.disableDxvkLimiter);              // only acts with FrameCapHz on
    CHECK(c.fastQpc == AutoMode::Auto);    // only under Wine
    CHECK(c.fastTimeGetTime == AutoMode::Auto);
    CHECK(c.paceWait == PaceWait::Spin);      // the busy last stretch keeps the Thor's X3 clocked
    CHECK(c.nopDinputPoll == AutoMode::Auto);  // under Wine
    CHECK_FALSE(c.noDinputPump);               // default off: toggled live for A/B first
    CHECK_FALSE(c.d3d9TebThreadId);
    CHECK(c.warnings.empty());
}

TEST_CASE("config [Clock] FastQpc and [Pacing] DisableDxvkLimiter") {
    Config d = parse_config("");
    CHECK(d.fastQpc == AutoMode::Auto);
    CHECK(d.disableDxvkLimiter);
    CHECK(parse_config("[Clock]\nFastQpc=on\n").fastQpc == AutoMode::On);
    CHECK(parse_config("[clock]\nfastqpc = OFF\n").fastQpc == AutoMode::Off);
    CHECK(parse_config("[Pacing]\nFastQpc=on\n").fastQpc == AutoMode::Auto);  // wrong section
    for (const char* v : {"off", "OFF", "false", "0"})
        CHECK_MESSAGE(!parse_config(std::string("[Pacing]\nDisableDxvkLimiter=") + v + "\n").disableDxvkLimiter, v);
    for (const char* v : {"on", "True", "1"})
        CHECK_MESSAGE(parse_config(std::string("[Pacing]\nDisableDxvkLimiter=off\nDisableDxvkLimiter=") + v + "\n").disableDxvkLimiter, v);
    Config bad = parse_config("[Clock]\nFastQpc=fast\n[Pacing]\nDisableDxvkLimiter=maybe\n");
    CHECK(bad.fastQpc == AutoMode::Auto);
    CHECK(bad.disableDxvkLimiter);
    CHECK(bad.warnings.size() == 2);

    CHECK(parse_config("[Clock]\nFastTimeGetTime=off\n").fastTimeGetTime == AutoMode::Off);
    CHECK(parse_config("[Clock]\nFastTimeGetTime=ON\n").fastTimeGetTime == AutoMode::On);
    Config badTgt = parse_config("[Clock]\nFastTimeGetTime=sometimes\n");
    CHECK(badTgt.fastTimeGetTime == AutoMode::Auto);
    CHECK(badTgt.warnings.size() == 1);
}

TEST_CASE("config [Pacing] Wait: spin (default) or sleep") {
    CHECK(parse_config("").paceWait == PaceWait::Spin);
    CHECK(parse_config("[Pacing]\nWait=sleep\n").paceWait == PaceWait::Sleep);
    CHECK(parse_config("[pacing]\nwait = SPIN\n").paceWait == PaceWait::Spin);
    Config bad = parse_config("[Pacing]\nWait=nap\n");
    CHECK(bad.paceWait == PaceWait::Spin);
    REQUIRE(bad.warnings.size() == 1);
    CHECK(bad.warnings[0].find("spin|sleep") != std::string::npos);
    PaceWait w = PaceWait::Spin;
    CHECK(parse_pace_wait("Sleep", w));
    CHECK(w == PaceWait::Sleep);
    CHECK_FALSE(parse_pace_wait("", w));
    CHECK(std::string(pace_wait_name(PaceWait::Spin)) == "spin");
    CHECK(std::string(pace_wait_name(PaceWait::Sleep)) == "sleep");
}

TEST_CASE("config FrameCapHz: fractional caps, 0 = off, range 20..240") {
    CHECK(parse_config("").frameCapHz == 0.0);
    CHECK(parse_config("[Pacing]\nFrameCapHz=59.748\n").frameCapHz == doctest::Approx(59.748));
    CHECK(parse_config("[pacing]\n  framecaphz = 60 ; thor\n").frameCapHz == doctest::Approx(60.0));
    CHECK(parse_config("[Pacing]\nFrameCapHz=20\n").frameCapHz == doctest::Approx(20.0));
    CHECK(parse_config("[Pacing]\nFrameCapHz=240\n").frameCapHz == doctest::Approx(240.0));
    CHECK(parse_config("[Pacing]\nFrameCapHz=0\n").warnings.empty());
    CHECK(parse_config("FrameCapHz=60\n[Server]\nFrameCapHz=60\n").frameCapHz == 0.0);  // outside [Pacing]
    for (const char* v : {"19.9", "240.1", "-60", "abc", "59,748", "6e1", "inf", "nan", "", "60fps"}) {
        Config c = parse_config(std::string("[Pacing]\nFrameCapHz=") + v + "\n");
        CHECK_MESSAGE(c.frameCapHz == 0.0, v);
        REQUIRE_MESSAGE(c.warnings.size() == 1, v);
        CHECK(c.warnings[0].find("FrameCapHz") != std::string::npos);
    }
}

TEST_CASE("config [Profiler]: Mode off|on, ThresholdMs 1..1000") {
    Config d = parse_config("");
    CHECK_FALSE(d.profilerOn);
    CHECK(d.profilerThresholdMs == doctest::Approx(20.0));
    Config c = parse_config("[profiler]\nMode = ON\nThresholdMs=33.5 ; hitches only\n");
    CHECK(c.profilerOn);
    CHECK(c.profilerThresholdMs == doctest::Approx(33.5));
    CHECK(c.warnings.empty());
    Config bad = parse_config("[Profiler]\nMode=sometimes\nThresholdMs=0\n");
    CHECK_FALSE(bad.profilerOn);
    CHECK(bad.profilerThresholdMs == doctest::Approx(20.0));
    CHECK(bad.warnings.size() == 2);
    CHECK(parse_config("[Profiler]\nThresholdMs=1001\n").warnings.size() == 1);
    CHECK(parse_config("[Pacing]\nMode=on\n").profilerOn == false);  // Mode outside [Profiler]
}

TEST_CASE("config [Profiler]: on = hitch mode, continuous, ArmMs and SampleMs") {
    Config d = parse_config("");
    CHECK_FALSE(d.profilerContinuous);
    CHECK(d.profilerArmMs == doctest::Approx(25.0));
    CHECK(d.profilerSampleMs == 2);
    for (const char* m : {"on", "hitch", "HITCH"}) {
        Config c = parse_config(std::string("[Profiler]\nMode=") + m + "\n");
        CHECK_MESSAGE(c.profilerOn, m);
        CHECK_FALSE(c.profilerContinuous);
    }
    Config cont = parse_config("[Profiler]\nMode=continuous\nArmMs=40.5\nSampleMs=3\n");
    CHECK(cont.profilerOn);
    CHECK(cont.profilerContinuous);
    CHECK(cont.profilerArmMs == doctest::Approx(40.5));
    CHECK(cont.profilerSampleMs == 3);
    CHECK(cont.warnings.empty());
    Config bad = parse_config("[Profiler]\nArmMs=0\nSampleMs=2.5\n");
    CHECK(bad.profilerArmMs == doctest::Approx(25.0));
    CHECK(bad.profilerSampleMs == 2);
    CHECK(bad.warnings.size() == 2);
    CHECK(parse_config("[Profiler]\nSampleMs=51\n").warnings.size() == 1);
}

TEST_CASE("config [Affinity]: MainMask hex or decimal, ReapplyMs, Priority") {
    Config d = parse_config("");
    CHECK(d.affinityMask == 0);
    CHECK(d.affinityReapplyMs == 1000);
    CHECK_FALSE(d.affinityHighestPriority);
    Config c = parse_config("[affinity]\nMainMask = 0x80 ; prime core\nReapplyMs=500\nPriority=HIGHEST\n");
    CHECK(c.affinityMask == 0x80);
    CHECK(c.affinityReapplyMs == 500);
    CHECK(c.affinityHighestPriority);
    CHECK(c.warnings.empty());
    CHECK(parse_config("[Affinity]\nMainMask=192\n").affinityMask == 0xC0);
    Config bad = parse_config("[Affinity]\nMainMask=prime\nReapplyMs=50\nPriority=realtime\n");
    CHECK(bad.affinityMask == 0);
    CHECK(bad.affinityReapplyMs == 1000);
    CHECK_FALSE(bad.affinityHighestPriority);
    CHECK(bad.warnings.size() == 3);
}

TEST_CASE("log level names") {
    CHECK(std::string(log_level_name(LogLevel::Off)) == "off");
    CHECK(std::string(log_level_name(LogLevel::Info)) == "info");
    CHECK(std::string(log_level_name(LogLevel::Debug)) == "debug");
}

TEST_CASE("logger filters by level and writes lines") {
    const std::string path = ttwds_test::temp_file("ttwds_log_test.log");
    std::remove(path.c_str());
    {
        Logger lg;
        REQUIRE(lg.open(path, LogLevel::Info));
        lg.info("hello %d", 42);
        lg.debug("hidden %s", "x");
        lg.setLevel(LogLevel::Debug);
        lg.debug("shown %s", "y");
        lg.setLevel(LogLevel::Off);
        lg.info("never");
    }
    std::ifstream f(path);
    std::stringstream ss;
    ss << f.rdbuf();
    const std::string s = ss.str();
    CHECK(s.find("[info] hello 42") != std::string::npos);
    CHECK(s.find("hidden") == std::string::npos);
    CHECK(s.find("[debug] shown y") != std::string::npos);
    CHECK(s.find("never") == std::string::npos);
    std::remove(path.c_str());
}

TEST_CASE("logger with level off creates no file") {
    const std::string path = ttwds_test::temp_file("ttwds_log_off.log");
    std::remove(path.c_str());
    {
        Logger lg;
        lg.open(path, LogLevel::Off);
        lg.info("x");
    }
    std::ifstream f(path);
    CHECK_FALSE(f.good());
}

static std::string slurp(const std::string& path) {
    std::ifstream f(path);
    std::stringstream ss;
    ss << f.rdbuf();
    return ss.str();
}

TEST_CASE("logger rotates the previous log to .1") {
    const std::string path = ttwds_test::temp_file("ttwds_rot.log");
    std::remove(path.c_str());
    std::remove((path + ".1").c_str());
    {
        Logger a;
        REQUIRE(a.open(path, LogLevel::Info));
        a.info("first run");
    }
    {
        Logger b;
        REQUIRE(b.open(path, LogLevel::Info));
        b.info("second run");
    }
    {
        Logger c;
        REQUIRE(c.open(path, LogLevel::Info));
        c.info("third run");
    }
    CHECK(slurp(path).find("third run") != std::string::npos);
    CHECK(slurp(path).find("second run") == std::string::npos);
    CHECK(slurp(path + ".1").find("second run") != std::string::npos);  // .1 replaced
    CHECK(slurp(path + ".1").find("first run") == std::string::npos);
    std::remove(path.c_str());
    std::remove((path + ".1").c_str());
}

TEST_CASE("logger stops at the size cap with one final line") {
    const std::string path = ttwds_test::temp_file("ttwds_cap.log");
    std::remove(path.c_str());
    {
        Logger lg;
        lg.setMaxBytes(300);
        REQUIRE(lg.open(path, LogLevel::Info));
        for (int i = 0; i < 50; ++i) lg.info("line %d xxxxxxxxxxxxxxxxxxxx", i);
    }
    const std::string s = slurp(path);
    CHECK(s.size() < 450);
    CHECK(s.find("line 0 ") != std::string::npos);
    CHECK(s.find("line 49") == std::string::npos);
    size_t n = 0;
    for (size_t p = s.find("log size cap reached"); p != std::string::npos; p = s.find("log size cap reached", p + 1)) ++n;
    CHECK(n == 1);
    std::remove(path.c_str());
    std::remove((path + ".1").c_str());
}

TEST_CASE("logger force writes even with level off") {
    const std::string path = ttwds_test::temp_file("ttwds_force.log");
    std::remove(path.c_str());
    {
        Logger lg;
        lg.open(path, LogLevel::Off);
        lg.info("not this");
        lg.force("refusing: %s", "editor");
    }
    const std::string s = slurp(path);
    CHECK(s.find("refusing: editor") != std::string::npos);
    CHECK(s.find("not this") == std::string::npos);
    std::remove(path.c_str());
    std::remove((path + ".1").c_str());
}

TEST_CASE("internal map marker filter rejects DC grid ids and keeps real places") {
    CHECK(is_internal_map_marker(nullptr));
    CHECK(is_internal_map_marker(""));
    CHECK(is_internal_map_marker("DC15a"));
    CHECK(is_internal_map_marker("DC03c"));
    CHECK(is_internal_map_marker("DC01"));
    CHECK_FALSE(is_internal_map_marker("Megaton"));
    CHECK_FALSE(is_internal_map_marker("Vault 101"));
    CHECK_FALSE(is_internal_map_marker("Dogmeat's Territorial Mark"));
    CHECK_FALSE(is_internal_map_marker("D.C. Ruins"));
    CHECK_FALSE(is_internal_map_marker("DC Interiors"));
}

TEST_CASE("config doctor mode") {
    CHECK(parse_config("").doctor == DoctorMode::Auto);
    CHECK(parse_config("[Doctor]\nMode=OFF\n").doctor == DoctorMode::Off);
    CHECK(parse_config("[doctor]\nmode = on ; force on a PC\n").doctor == DoctorMode::On);
    const Config bad = parse_config("[Doctor]\nMode=sometimes\n");
    CHECK(bad.doctor == DoctorMode::Auto);
    CHECK(bad.warnings.size() == 1);
    CHECK(parse_config("Mode=off\n[Debug]\nMode=off\n").doctor == DoctorMode::Auto);
}

TEST_CASE("game root from plugin path") {
    CHECK(game_root_from_plugin_path("A:\\Data\\NVSE\\Plugins\\ttw_dualscreen.dll") == "A:");
    CHECK(game_root_from_plugin_path("C:\\Games\\Fallout New Vegas\\data\\nvse\\plugins\\ttw_dualscreen.dll") ==
          "C:\\Games\\Fallout New Vegas");
    CHECK(game_root_from_plugin_path("Z:/fnv/Data/NVSE/Plugins/ttw_dualscreen.dll") == "Z:/fnv");
    CHECK(game_root_from_plugin_path("C:\\x\\Data\\NVSE\\ttw_dualscreen.dll").empty());
    CHECK(game_root_from_plugin_path("C:\\x\\Data\\NVSE\\Plugins\\").empty());
    CHECK(game_root_from_plugin_path("Data\\NVSE\\Plugins\\ttw_dualscreen.dll").empty());
    CHECK(game_root_from_plugin_path("ttw_dualscreen.dll").empty());
    CHECK(game_root_from_plugin_path("").empty());
}

TEST_CASE("installed path value and path compare") {
    CHECK(installed_path_value("A:") == "A:\\");
    CHECK(installed_path_value("C:\\Games\\FNV\\") == "C:\\Games\\FNV\\");
    CHECK(installed_path_value("C:/Games/FNV//") == "C:/Games/FNV\\");
    CHECK(installed_path_value("").empty());
    CHECK(same_path_ci("a:\\", "A:/"));
    CHECK(same_path_ci("C:\\Games\\FNV\\", "c:/games/fnv/"));
    CHECK_FALSE(same_path_ci("A:", "A:\\"));  // "A:" + "Data" would be drive-relative
    CHECK_FALSE(same_path_ci("C:\\FNV\\", "D:\\FNV\\"));
}

TEST_CASE("ini_find_line is section-aware and case-insensitive") {
    const std::string prefs =
        "[General]\r\nsD3DDevice=\"wrong section\"\r\n"
        "[Display]\r\n;sD3DDevice=\"commented\"\r\n  SD3DDEVICE = \"Turnip Adreno (TM) 740\"\r\niSize W=1280\r\n";
    CHECK(ini_find_line(prefs, "display", "sD3DDevice") == "  SD3DDEVICE = \"Turnip Adreno (TM) 740\"");
    CHECK(ini_find_line(prefs, "Display", "iSize W") == "iSize W=1280");
    CHECK(ini_find_line(prefs, "Display", "iSize").empty());
    CHECK(ini_find_line(prefs, "Water", "sD3DDevice").empty());
    CHECK(ini_find_line("\xEF\xBB\xBF[Display]\nsD3DDevice=x", "Display", "sD3DDevice") == "sD3DDevice=x");
}

TEST_CASE("ini_set_line replaces, inserts and appends without touching anything else") {
    const std::string dev = "sD3DDevice=\"Turnip Adreno (TM) 740\"";
    // Replace in place; the rest is byte-identical (comments, odd spacing, CRLF).
    CHECK(ini_set_line("[General]\r\nsD3DDevice=keep\r\n[Display]\r\n; c\r\nsD3DDevice=\"NVIDIA RTX\"\r\nx = 1\r\n",
                       "Display", "sD3DDevice", dev) ==
          "[General]\r\nsD3DDevice=keep\r\n[Display]\r\n; c\r\n" + dev + "\r\nx = 1\r\n");
    // Missing key: right after the first matching header, LF style kept.
    CHECK(ini_set_line("[display]\nx=1\n", "Display", "sD3DDevice", dev) == "[display]\n" + dev + "\nx=1\n");
    // Header is the last line without a line break.
    CHECK(ini_set_line("[A]\r\n[Display]", "Display", "sD3DDevice", dev) == "[A]\r\n[Display]\r\n" + dev + "\r\n");
    // Missing section: appended, CRLF by default.
    CHECK(ini_set_line("[A]\r\nk=v", "Display", "sD3DDevice", dev) == "[A]\r\nk=v\r\n[Display]\r\n" + dev + "\r\n");
    CHECK(ini_set_line("", "Display", "sD3DDevice", dev) == "[Display]\r\n" + dev + "\r\n");
    // Last line without a break is replaced and stays without one.
    CHECK(ini_set_line("[Display]\nsD3DDevice=old", "Display", "sD3DDevice", dev) == "[Display]\n" + dev);
}

TEST_CASE("content stamp") {
    CHECK(content_stamp("") == "cbf29ce484222325");  // FNV-1a 64 offset basis
    CHECK(content_stamp("a") == "af63dc4c8601ec8c");
    CHECK(content_stamp("abc") != content_stamp("abd"));
    CHECK(content_stamp("x").size() == 16);
}

namespace {

namespace fs = std::filesystem;

void put(const fs::path& p, const std::string& data) {
    fs::create_directories(p.parent_path());
    std::ofstream f(p, std::ios::binary | std::ios::trunc);
    f << data;
}

std::string get(const fs::path& p) {
    std::ifstream f(p, std::ios::binary);
    std::stringstream ss;
    ss << f.rdbuf();
    return ss.str();
}

struct DoctorFixture {
    fs::path base;
    DoctorPaths paths;
    DoctorFixture() {
        base = fs::temp_directory_path() / "ttwds_doctor_test";
        std::error_code ec;
        fs::remove_all(base, ec);
        paths.root = (base / "game").string();
        paths.docsDir = (base / "home" / "Documents" / "My Games" / "FalloutNV").string();
        paths.appDir = (base / "home" / "AppData" / "Local" / "FalloutNV").string();
        fs::create_directories(paths.root);
    }
    ~DoctorFixture() {
        std::error_code ec;
        fs::remove_all(base, ec);
    }
    fs::path cfg(const char* n) const { return fs::path(paths.root) / "config" / n; }
    fs::path docs(const char* n) const { return fs::path(paths.docsDir) / n; }
    fs::path app(const char* n) const { return fs::path(paths.appDir) / n; }
};

}  // namespace

TEST_CASE("doctor without staged folders does nothing") {
    DoctorFixture fx;
    const DoctorResult r = sync_container_files(fx.paths);
    CHECK_FALSE(r.stagedConfig);
    CHECK_FALSE(r.stagedAppdata);
    CHECK(r.written == 0);
    CHECK(r.failed == 0);
    CHECK_FALSE(fs::exists(fx.paths.docsDir));
    CHECK(r.summary().find("nothing to sync") != std::string::npos);
    CHECK(sync_container_files(DoctorPaths{}).failed == 0);
}

TEST_CASE("doctor syncs staged INIs and load order, then stays idle") {
    DoctorFixture fx;
    const std::string stagedPrefs = "[Display]\r\nsD3DDevice=\"NVIDIA GeForce RTX 3080\"\r\niPresentInterval=0\r\n";
    put(fx.cfg("Fallout.ini"), "[General]\r\nsLanguage=ENGLISH\r\n");
    put(fx.cfg("FalloutCustom.ini"), "[HAVOK]\r\niNumHavokThreads=1\r\n");
    put(fx.cfg("FalloutPrefs.ini"), stagedPrefs);
    put(fs::path(fx.paths.root) / "appdata" / "plugins.txt", "FalloutNV.esm\r\nTaleOfTwoWastelands.esm\r\n");
    put(fs::path(fx.paths.root) / "appdata" / "loadorder.txt", "FalloutNV.esm\r\n");
    fs::create_directories(fs::path(fx.paths.root) / "appdata" / "subdir");  // not recursed

    // First boot: nothing at the destination yet.
    DoctorResult r = sync_container_files(fx.paths);
    CHECK(r.stagedConfig);
    CHECK(r.stagedAppdata);
    CHECK(r.written == 5);
    CHECK(r.same == 0);
    CHECK(r.failed == 0);
    CHECK_FALSE(r.deviceKept);
    CHECK(get(fx.docs("FalloutCustom.ini")) == "[HAVOK]\r\niNumHavokThreads=1\r\n");
    CHECK(get(fx.docs("FalloutPrefs.ini")) == stagedPrefs);
    CHECK(get(fx.app("plugins.txt")) == "FalloutNV.esm\r\nTaleOfTwoWastelands.esm\r\n");
    CHECK_FALSE(fs::exists(fx.app("subdir")));
    CHECK(fs::exists(fx.docs(kDoctorStampName)));

    // Second boot: everything identical, nothing written.
    r = sync_container_files(fx.paths);
    CHECK(r.written == 0);
    CHECK(r.same == 5);
    CHECK(r.prefsKept);
    CHECK(r.notes.empty());

    // The game rewrites FalloutPrefs.ini (container GPU, a menu setting): kept, since the
    // staged copy did not change. FalloutCustom.ini edited at the destination: staged copy wins.
    const std::string livePrefs =
        "[Display]\r\nsD3DDevice=\"Turnip Adreno (TM) 740\"\r\niPresentInterval=0\r\n[Audio]\r\nfMasterVolume=0.4\r\n";
    put(fx.docs("FalloutPrefs.ini"), livePrefs);
    put(fx.docs("FalloutCustom.ini"), "[HAVOK]\r\niNumHavokThreads=4\r\n");
    r = sync_container_files(fx.paths);
    CHECK(r.prefsKept);
    CHECK(r.written == 1);
    CHECK(get(fx.docs("FalloutPrefs.ini")) == livePrefs);
    CHECK(get(fx.docs("FalloutCustom.ini")) == "[HAVOK]\r\niNumHavokThreads=1\r\n");

    // A new staged FalloutPrefs.ini is merged key by key: staged keys win, the live-only
    // [Audio] section survives, and the container's sD3DDevice is kept.
    put(fx.cfg("FalloutPrefs.ini"), "[Display]\r\nsD3DDevice=\"NVIDIA GeForce RTX 3080\"\r\niPresentInterval=1\r\n");
    r = sync_container_files(fx.paths);
    CHECK_FALSE(r.prefsKept);
    CHECK(r.deviceKept);
    CHECK(r.written == 1);
    CHECK(get(fx.docs("FalloutPrefs.ini")) ==
          "[Display]\r\nsD3DDevice=\"Turnip Adreno (TM) 740\"\r\niPresentInterval=1\r\n[Audio]\r\nfMasterVolume=0.4\r\n");
    REQUIRE_FALSE(r.notes.empty());
    CHECK(r.notes.back() == "FalloutPrefs.ini: merged 1 staged keys (kept live sD3DDevice)");
    CHECK(r.summary().find("1 written") != std::string::npos);
    r = sync_container_files(fx.paths);
    CHECK(r.prefsKept);
    CHECK(r.written == 0);

    // Live FalloutPrefs.ini deleted: synced again even though the stamp matches.
    fs::remove(fx.docs("FalloutPrefs.ini"));
    r = sync_container_files(fx.paths);
    CHECK(r.written == 1);
    CHECK(fs::exists(fx.docs("FalloutPrefs.ini")));
}

TEST_CASE("doctor merges staged FalloutPrefs.ini keys into the live file") {
    DoctorFixture fx;
    put(fx.docs("FalloutPrefs.ini"),
        "; live header\r\n[Display]\r\nsD3DDevice=\"Turnip Adreno (TM) 740\"\r\niSize W=1280\r\n"
        "bDrawShadows=1 ; game\r\n[Controls]\r\nfMouseSensitivity=0.002\r\n");
    put(fx.cfg("FalloutPrefs.ini"),
        "; staged comment\r\n[display]\r\niSize W=1920\r\nbShadowsOnGrass=0\r\n\r\n[Grass]\r\n"
        "iMinGrassSize=100\r\nnot a key line\r\n[LOD]\r\nfLODFadeOutMultItems=10\r\n");
    const DoctorResult r = sync_container_files(fx.paths);
    CHECK(r.failed == 0);
    CHECK(r.written == 1);
    CHECK(r.deviceKept);  // live sD3DDevice is never replaced
    CHECK(get(fx.docs("FalloutPrefs.ini")) ==
          "; live header\r\n[Display]\r\nbShadowsOnGrass=0\r\nsD3DDevice=\"Turnip Adreno (TM) 740\"\r\n"
          "iSize W=1920\r\nbDrawShadows=1 ; game\r\n[Controls]\r\nfMouseSensitivity=0.002\r\n"
          "[Grass]\r\niMinGrassSize=100\r\n[LOD]\r\nfLODFadeOutMultItems=10\r\n");
}

TEST_CASE("align_prefs_device writes the current adapter into [Display] sD3DDevice") {
    const std::string prefs = "[General]\r\nA=1\r\n[Display]\r\nsD3DDevice=\"Turnip Adreno (TM) 740\"\r\niSize W=1600\r\n";
    std::string was = "untouched";
    CHECK(align_prefs_device(prefs, "NVIDIA GeForce RTX 4080", &was) ==
          "[General]\r\nA=1\r\n[Display]\r\nsD3DDevice=\"NVIDIA GeForce RTX 4080\"\r\niSize W=1600\r\n");
    CHECK(was == "Turnip Adreno (TM) 740");

    // Already the adapter (spacing, key case and quotes aside): left byte for byte.
    const std::string same = "[display]\r\n  SD3DDEVICE = \"Turnip Adreno (TM) 740\"  \r\nx=1\r\n";
    was = "untouched";
    CHECK(align_prefs_device(same, "Turnip Adreno (TM) 740", &was) == same);
    CHECK(was == "Turnip Adreno (TM) 740");
    CHECK(align_prefs_device("[Display]\nsD3DDevice=Turnip Adreno (TM) 740\n", "Turnip Adreno (TM) 740", nullptr) ==
          "[Display]\nsD3DDevice=Turnip Adreno (TM) 740\n");

    // Missing key or section: added (the game then sees a known device instead of none).
    was = "untouched";
    CHECK(align_prefs_device("[Display]\r\niSize W=1600\r\n", "GPU", &was) ==
          "[Display]\r\nsD3DDevice=\"GPU\"\r\niSize W=1600\r\n");
    CHECK(was.empty());
    CHECK(align_prefs_device("[Audio]\nfMasterVolume=1\n", "GPU", nullptr) ==
          "[Audio]\nfMasterVolume=1\n[Display]\nsD3DDevice=\"GPU\"\n");

    // A name the INI line cannot carry, or none at all: no change.
    CHECK(align_prefs_device(prefs, "", nullptr) == prefs);
    CHECK(align_prefs_device(prefs, "   ", nullptr) == prefs);
    CHECK(align_prefs_device(prefs, "Bad \"quoted\" GPU", nullptr) == prefs);
    CHECK(align_prefs_device(prefs, "Bad\r\nGPU", nullptr) == prefs);
    CHECK(align_prefs_device(prefs, std::string(300, 'x'), nullptr) == prefs);
}

TEST_CASE("doctor sets the live sD3DDevice to the current adapter") {
    DoctorFixture fx;
    fx.paths.adapterDesc = "Turnip Adreno (TM) 740";
    put(fx.cfg("FalloutPrefs.ini"), "[Display]\r\nsD3DDevice=\"NVIDIA GeForce RTX 3080\"\r\niPresentInterval=0\r\n");

    // First boot: the staged copy (built on a PC) lands with the adapter the game will see, so
    // the game does not open its launcher and reset the settings.
    DoctorResult r = sync_container_files(fx.paths);
    CHECK(r.failed == 0);
    CHECK(r.deviceAligned);
    CHECK(r.deviceWas == "NVIDIA GeForce RTX 3080");
    CHECK(get(fx.docs("FalloutPrefs.ini")) == "[Display]\r\nsD3DDevice=\"Turnip Adreno (TM) 740\"\r\niPresentInterval=0\r\n");
    REQUIRE_FALSE(r.notes.empty());
    CHECK(r.notes.back() ==
          "FalloutPrefs.ini: sD3DDevice \"NVIDIA GeForce RTX 3080\" -> \"Turnip Adreno (TM) 740\" (current adapter)");
    CHECK(r.summary().find("sD3DDevice set to the current adapter") != std::string::npos);

    // Same adapter next boot: nothing written.
    r = sync_container_files(fx.paths);
    CHECK_FALSE(r.deviceAligned);
    CHECK(r.written == 0);

    // The container switched DXVK builds and the adapter name changed: the live file follows it
    // and keeps every other key.
    put(fx.docs("FalloutPrefs.ini"),
        "[Display]\r\nsD3DDevice=\"Turnip Adreno (TM) 740\"\r\niPresentInterval=0\r\n[Audio]\r\nfMasterVolume=0.4\r\n");
    fx.paths.adapterDesc = "AMD Radeon RX 480";
    r = sync_container_files(fx.paths);
    CHECK(r.deviceAligned);
    CHECK(r.written == 1);
    CHECK(get(fx.docs("FalloutPrefs.ini")) ==
          "[Display]\r\nsD3DDevice=\"AMD Radeon RX 480\"\r\niPresentInterval=0\r\n[Audio]\r\nfMasterVolume=0.4\r\n");

    // No adapter name (the query failed): the live file is left alone.
    put(fx.docs("FalloutPrefs.ini"), "[Display]\r\nsD3DDevice=\"Other\"\r\n");
    fx.paths.adapterDesc.clear();
    r = sync_container_files(fx.paths);
    CHECK_FALSE(r.deviceAligned);
    CHECK(get(fx.docs("FalloutPrefs.ini")) == "[Display]\r\nsD3DDevice=\"Other\"\r\n");
}

TEST_CASE("doctor aligns sD3DDevice without a staged config folder") {
    DoctorFixture fx;
    fx.paths.adapterDesc = "GPU";
    put(fx.docs("FalloutPrefs.ini"), "[Display]\r\nsD3DDevice=\"Old\"\r\n");
    const DoctorResult r = sync_container_files(fx.paths);
    CHECK(r.deviceAligned);
    CHECK(r.written == 1);
    CHECK(get(fx.docs("FalloutPrefs.ini")) == "[Display]\r\nsD3DDevice=\"GPU\"\r\n");
    // No live prefs yet (the game never ran): nothing is created.
    DoctorFixture fresh;
    fresh.paths.adapterDesc = "GPU";
    CHECK_FALSE(sync_container_files(fresh.paths).deviceAligned);
    CHECK_FALSE(fs::exists(fresh.docs("FalloutPrefs.ini")));
}

TEST_CASE("doctor clears read-only destinations") {
    DoctorFixture fx;
    put(fx.cfg("Fallout.ini"), "[General]\r\nA=1\r\n");
    put(fx.docs("Fallout.ini"), "[General]\r\nA=0\r\n");
    fs::permissions(fx.docs("Fallout.ini"),
                    fs::perms::owner_write | fs::perms::group_write | fs::perms::others_write,
                    fs::perm_options::remove);
    const DoctorResult r = sync_container_files(fx.paths);
    CHECK(r.failed == 0);
    CHECK(r.written == 1);
    CHECK(get(fx.docs("Fallout.ini")) == "[General]\r\nA=1\r\n");
    CHECK((fs::status(fx.docs("Fallout.ini")).permissions() & fs::perms::owner_write) != fs::perms::none);
}

TEST_CASE("perf window buckets frames and rate-limits hitch logs") {
    PerfWindow w;
    CHECK_FALSE(w.troubled());
    CHECK_FALSE(w.addFrame(16700));
    CHECK_FALSE(w.addFrame(17000));   // exactly 17 ms is not slow
    CHECK_FALSE(w.addFrame(17001));   // jitter around a 60 FPS cap is not counted
    CHECK_FALSE(w.addFrame(20000));   // exactly 20 ms is not slow
    CHECK_FALSE(w.addFrame(33001));
    CHECK(w.addFrame(50000));         // hitch threshold is inclusive
    CHECK(w.addFrame(100001));
    CHECK(w.slow20 == 3);
    CHECK(w.slow25 == 3);
    CHECK(w.slow33 == 3);
    CHECK(w.slow100 == 1);
    CHECK(w.maxFrameUs == 100001);
    CHECK(w.hitches == 2);
    CHECK(w.troubled());
    for (int i = 0; i < 20; ++i) w.addFrame(60000);
    CHECK(w.hitches == 22);
    CHECK(w.hitchesLogged == PerfWindow::kMaxHitchLogs);
    w.addTick(100);
    w.addTick(300);
    const std::string line = w.summary("30s");
    CHECK(line.find("perf (30s): frames=27 ") == 0);
    CHECK(line.find("slow20=23 slow25=23 slow33=23 slow100=1 maxFrameMs=100 hitches=22 (8 logged)") != std::string::npos);
    CHECK(line.find("plugin avgTick=200us maxTick=300us") != std::string::npos);
    w.reset();
    CHECK(w.frames == 0);
    CHECK(w.hitchesLogged == 0);
    CHECK(w.addFrame(70000));  // a new window logs again
}

TEST_CASE("perf window: troubled thresholds") {
    PerfWindow ok;
    for (int i = 0; i < 200; ++i) ok.addFrame(16600);
    ok.addFrame(20500);  // 1 of 201 frames over 20 ms: < 1%
    ok.addTick(1999);
    CHECK_FALSE(ok.troubled());
    ok.addFrame(20500);  // 2 of 202: still < 1%
    CHECK_FALSE(ok.troubled());
    ok.addTick(2000);
    CHECK(ok.troubled());

    PerfWindow missed;
    for (int i = 0; i < 99; ++i) missed.addFrame(16600);
    missed.addFrame(21000);  // 1 of 100: 1%
    CHECK(missed.troubled());
    CHECK(missed.summary("menu").find("avgFrameMs=16.6 ") != std::string::npos);
}

TEST_CASE("hitch line") {
    CHECK(hitch_line(73449, 120, "Megaton") == "hitch: frameMs=73.4 pluginUs=120 cell=Megaton");
    CHECK(hitch_line(50000, 0, "") == "hitch: frameMs=50.0 pluginUs=0 cell=?");
    CHECK(hitch_line(1234567, 5, nullptr) == "hitch: frameMs=1234.6 pluginUs=5 cell=?");
    CHECK(hitch_line(61000, 40, "Megaton [ext WastelandNV 1,-3]") ==
          "hitch: frameMs=61.0 pluginUs=40 cell=Megaton [ext WastelandNV 1,-3]");
}

TEST_CASE("location label: cell, interior/exterior, worldspace and grid cell") {
    char b[128];
    auto label = [&](const char* cell, bool interior, const char* ws, float x, float y) {
        location_label(b, sizeof b, cell, interior, ws, x, y);
        return std::string(b);
    };
    CHECK(label("Megaton", false, "Wasteland", 4100.0f, -9000.0f) == "Megaton [ext Wasteland 1,-3]");
    CHECK(label("Goodsprings", false, "WastelandNV", 0.0f, -0.0f) == "Goodsprings [ext WastelandNV 0,0]");
    CHECK(label("Somewhere", false, "WastelandNV", -1.0f, 4095.9f) == "Somewhere [ext WastelandNV -1,0]");
    CHECK(label("Vault 101", true, "Wasteland", 10.0f, 20.0f) == "Vault 101 [int]");  // ws ignored inside
    CHECK(label("", false, "WastelandNV", 8192.0f, 8192.0f) == "[ext WastelandNV 2,2]");  // nameless exterior
    CHECK(label("Capital Wasteland", false, "", 0.0f, 0.0f) == "Capital Wasteland [ext 0,0]");
    const float nan = std::numeric_limits<float>::quiet_NaN();
    CHECK(label("Megaton", false, "Wasteland", nan, 0.0f) == "Megaton [ext Wasteland]");  // no usable grid
    CHECK(label("Megaton", false, nullptr, std::numeric_limits<float>::infinity(), 0.0f) == "Megaton [ext]");
    CHECK(label("", true, "", 0.0f, 0.0f).empty());     // nothing known
    CHECK(label(nullptr, false, nullptr, nan, nan).empty());

    // A long name is cut so the tag survives.
    const std::string longName(300, 'n');
    const std::string cut = label(longName.c_str(), false, "WastelandNV", 0.0f, 0.0f);
    CHECK(cut.size() == sizeof b - 1);
    CHECK(cut.substr(cut.size() - 22) == " [ext WastelandNV 0,0]");
    char tiny[8];
    location_label(tiny, 7, "Megaton", true, "", 0.0f, 0.0f);  // only the tag fits
    CHECK(std::string(tiny) == "[int]");
    location_label(tiny, 8, "Megaton", true, "", 0.0f, 0.0f);  // one character of the name, then the tag
    CHECK(std::string(tiny) == "M [int]");
    location_label(tiny, 0, "Megaton", true, "", 0.0f, 0.0f);  // n = 0: untouched, no crash

    // One read per frame at most: a prof line and a hitch line for the same frame share it.
    CHECK(location_refresh_due(1000, 0, false));  // never read since the save loaded
    CHECK_FALSE(location_refresh_due(1049, 1000, true));
    CHECK(location_refresh_due(1050, 1000, true));
    CHECK(location_refresh_due(900, 1000, true));  // clock went backwards: read again
}

namespace {
constexpr int64_t kMs = 1000000;  // ns

// Plays the main loop against a FramePacer: plan at `now`, wake at the deadline (never early),
// work, repeat. Returns each frame's start.
struct PaceSim {
    explicit PaceSim(FramePacer& pacer, int64_t startNs = 0) : p(pacer), now(startNs) {}
    FramePacer& p;
    int64_t now;
    std::vector<int64_t> starts;
    void frame(int64_t workNs, int64_t wakeLateNs = 0) {
        const int64_t deadline = p.plan(now);
        const int64_t start = deadline > now ? deadline + wakeLateNs : now;
        p.started(start);
        starts.push_back(start);
        now = start + workNs;
    }
};
}  // namespace

TEST_CASE("frame cap validation and parsing") {
    CHECK(valid_frame_cap(0.0));
    CHECK(valid_frame_cap(20.0));
    CHECK(valid_frame_cap(59.748));
    CHECK(valid_frame_cap(240.0));
    CHECK_FALSE(valid_frame_cap(19.999));
    CHECK_FALSE(valid_frame_cap(240.001));
    CHECK_FALSE(valid_frame_cap(-60.0));
    CHECK_FALSE(valid_frame_cap(std::numeric_limits<double>::quiet_NaN()));
    CHECK_FALSE(valid_frame_cap(std::numeric_limits<double>::infinity()));
    double v = -1;
    CHECK(parse_frame_cap("59.748", v));
    CHECK(v == doctest::Approx(59.748));
    CHECK(parse_frame_cap("0", v));
    CHECK(v == 0.0);
    CHECK_FALSE(parse_frame_cap("", v));
    CHECK_FALSE(parse_frame_cap("59,748", v));
    CHECK_FALSE(parse_frame_cap("6e1", v));
    CHECK_FALSE(parse_frame_cap("inf", v));
}

TEST_CASE("QPC ticks to ns never overflow") {
    CHECK(ticks_to_ns(12345678901234LL, 10000000) == 1234567890123400LL);  // 10 MHz (Wine, Windows 10)
    CHECK(ticks_to_ns(9000000000000000000LL, 3000000000LL) == 3000000000000000000LL);  // TSC rate, ~95 years up
    CHECK(ticks_to_ns(3000000001LL, 3000000000LL) == 1000000000LL);  // 0.33 ns rounds down
    CHECK(ticks_to_ns(5, 0) == 0);
}

TEST_CASE("pacer wait=spin: Sleep whole ms to 1.5-2.5 ms before the deadline (the original wait)") {
    CHECK(pace_spin_sleep_ms(16000000) == 14);  // floor(16 - 1.5)
    CHECK(pace_spin_sleep_ms(3500000) == 2);
    CHECK(pace_spin_sleep_ms(3499999) == 1);
    CHECK(pace_spin_sleep_ms(2500000) == 1);
    CHECK(pace_spin_sleep_ms(2499999) == 0);
    CHECK(pace_spin_sleep_ms(2000001) == 0);
    CHECK(pace_spin_sleep_ms(2000000) == 0);  // not more than 2 ms: spin only
    CHECK(pace_spin_sleep_ms(1000000) == 0);
    CHECK(pace_spin_sleep_ms(0) == 0);
    CHECK(pace_spin_sleep_ms(-3000000) == 0);
    CHECK(pace_spin_sleep_ms(250000000) == 248);
    CHECK(pace_spin_sleep_ms(250000001) == 0);  // beyond the 250 ms the pacer never asks for
    // Whatever the remaining time, the spin covers at least 1.5 ms after the Sleep.
    for (int64_t r = 2000001; r <= 30000000; r += 77777)
        CHECK(r - pace_spin_sleep_ms(r) * 1000000 >= 1500000);
}

TEST_CASE("pacer wait=sleep: NtDelayExecution until the spin margin, then spin") {
    // Under Wine: sleep to 250 us before the deadline.
    CHECK(pace_sleep_ns(16000000, kPaceSpinMarginWineNs) == 16000000 - 250000);
    CHECK(pace_sleep_ns(300000, kPaceSpinMarginWineNs) == 50000);   // exactly the minimum sleep
    CHECK(pace_sleep_ns(299999, kPaceSpinMarginWineNs) == 0);       // shorter: spin only
    CHECK(pace_sleep_ns(100000, kPaceSpinMarginWineNs) == 0);
    // Native Windows keeps a 2 ms margin (timer-tick sleeps).
    CHECK(pace_sleep_ns(16000000, kPaceSpinMarginNativeNs) == 14000000);
    CHECK(pace_sleep_ns(1500000, kPaceSpinMarginNativeNs) == 0);
    // Nothing to wait for, or a deadline the pacer never asks for.
    CHECK_FALSE(pace_should_wait(0));
    CHECK_FALSE(pace_should_wait(-5));
    CHECK(pace_should_wait(kPaceMaxWaitNs));
    CHECK_FALSE(pace_should_wait(kPaceMaxWaitNs + 1));
    CHECK(pace_sleep_ns(kPaceMaxWaitNs + 1, kPaceSpinMarginWineNs) == 0);
    CHECK(pace_sleep_ns(-1, kPaceSpinMarginWineNs) == 0);
    // NtDelayExecution: negative = relative, 100 ns units, at least one.
    CHECK(nt_relative_interval(15750000) == -157500);
    CHECK(nt_relative_interval(150) == -1);
    CHECK(nt_relative_interval(0) == -1);
}

TEST_CASE("pacer off passes every frame straight through") {
    FramePacer p;
    CHECK_FALSE(p.enabled());
    CHECK(p.plan(123) == 123);
    p.started(123);
    CHECK(p.stats().frames == 0);
    p.setRateHz(59.748);
    CHECK(p.enabled());
    CHECK(p.periodNs() == 16736962);
    p.setRateHz(0.0);
    CHECK_FALSE(p.enabled());
    p.setRateHz(10.0);  // out of range: off
    CHECK_FALSE(p.enabled());
}

TEST_CASE("pacer: jittery frames average exactly the period and never burst") {
    FramePacer p;
    p.setRateHz(59.748);
    const int64_t P = p.periodNs();
    PaceSim sim{p, 1000 * kMs};
    std::mt19937 rng(20261209);
    const int n = 10000;
    for (int i = 0; i < n; ++i) {
        // Mostly 6-15 ms of work; every 37th frame a 24 ms spike (late, but under 2 P: repaid, not re-anchored).
        int64_t work = 6 * kMs + static_cast<int64_t>(rng() % 9000000u);
        if (i % 37 == 0) work = 24 * kMs;
        sim.frame(work, static_cast<int64_t>(rng() % 300000u));  // Sleep + yield wake up to 0.3 ms late
    }
    int64_t minInterval = std::numeric_limits<int64_t>::max();
    for (size_t i = 1; i < sim.starts.size(); ++i) minInterval = std::min(minInterval, sim.starts[i] - sim.starts[i - 1]);
    const double mean = static_cast<double>(sim.starts.back() - sim.starts.front()) / (n - 1);
    CHECK(std::abs(mean - static_cast<double>(P)) / static_cast<double>(P) < 0.001);
    CHECK(minInterval >= P * 3 / 4);
    CHECK(p.stats().frames == static_cast<uint64_t>(n));
    CHECK(p.stats().reanchors == 0);
    CHECK(p.stats().late > 0);  // the spikes were caught up, not dropped
}

TEST_CASE("pacer repays a slow frame in 0.75 P steps, then holds the grid") {
    FramePacer p;
    p.setRateHz(50.0);  // P = 20 ms, 0.75 P = 15 ms
    PaceSim sim{p};
    for (int64_t work : {32, 1, 1, 1, 1, 1}) sim.frame(work * kMs);
    // 32 ms frame: 12 ms of debt, repaid at most 5 ms per frame; back on the 20 ms grid at 100 ms.
    CHECK(sim.starts == std::vector<int64_t>{0, 32 * kMs, 47 * kMs, 62 * kMs, 80 * kMs, 100 * kMs});
    CHECK(p.stats().late == 1);
    CHECK(p.stats().reanchors == 0);
}

TEST_CASE("pacer re-anchors after a load-length frame or when a period behind, without a burst") {
    FramePacer p;
    p.setRateHz(50.0);
    PaceSim sim{p};
    sim.frame(1 * kMs);   // starts at 0
    sim.frame(60 * kMs);  // starts at 20, then a 60 ms load
    sim.frame(1 * kMs);   // >= 50 ms frame: starts now (80) on a fresh grid
    sim.frame(1 * kMs);   // a full period later, not a 15 ms catch-up step
    CHECK(sim.starts == std::vector<int64_t>{0, 20 * kMs, 80 * kMs, 100 * kMs});
    CHECK(p.stats().reanchors == 1);

    FramePacer q;
    q.setRateHz(100.0);  // P = 10 ms
    PaceSim s2{q};
    s2.frame(25 * kMs);  // 25 ms: under 50 ms, but 15 ms past its 10 ms slot (> 1 period)
    s2.frame(1 * kMs);
    s2.frame(1 * kMs);
    CHECK(s2.starts == std::vector<int64_t>{0, 25 * kMs, 35 * kMs});
    CHECK(q.stats().reanchors == 1);
    CHECK(q.stats().late == 0);  // a re-anchored frame is on its new grid, not late

    q.setRateHz(60.0);  // a new rate starts a fresh grid without counting a re-anchor
    s2.frame(1 * kMs);
    CHECK(q.stats().reanchors == 0);
}

TEST_CASE("pacer: a game slower than the cap is never held back") {
    FramePacer p;
    p.setRateHz(50.0);
    PaceSim sim{p};
    for (int i = 0; i < 40; ++i) sim.frame(25 * kMs);
    for (size_t i = 1; i < sim.starts.size(); ++i) CHECK(sim.starts[i] - sim.starts[i - 1] == 25 * kMs);
    CHECK(p.stats().waitedNs == 0);
    CHECK(p.stats().reanchors > 0);  // it drifts a period behind and restarts instead of bursting
}

TEST_CASE("pace summary and frame cap reply") {
    FramePacer p;
    p.setRateHz(50.0);
    PaceSim sim{p};
    sim.frame(1 * kMs);  // starts at 0, no wait
    sim.frame(1 * kMs);  // planned at 1 ms, starts at 20: 19 ms wait
    sim.frame(1 * kMs);  // planned at 21 ms, starts at 40: 19 ms wait
    CHECK(pace_summary(p) == " | pace cap=50.000 avgWaitUs=12666 maxWaitUs=19000 late=0 reanchors=0");
    const nlohmann::json j = frame_cap_json(p, 59.748);
    CHECK(j["hz"].get<double>() == doctest::Approx(50.0));
    CHECK(j["enabled"] == true);
    CHECK(j["periodUs"].get<double>() == doctest::Approx(20000.0));
    CHECK(j["iniHz"].get<double>() == doctest::Approx(59.748));
    CHECK(j["frames"] == 3);
    CHECK(j["avgWaitUs"] == 12666);
    CHECK(j["maxWaitUs"] == 19000);
    p.resetStats();
    CHECK(pace_summary(p) == " | pace cap=50.000 avgWaitUs=0 maxWaitUs=0 late=0 reanchors=0");
}

TEST_CASE("config [Input] NopDinputPoll, NoDinputPump and [D3D] TebThreadId") {
    Config d = parse_config("");
    CHECK(d.nopDinputPoll == AutoMode::Auto);
    CHECK_FALSE(d.noDinputPump);
    CHECK_FALSE(d.d3d9TebThreadId);
    Config c = parse_config("[Input]\nNopDinputPoll=off\nNoDinputPump=on\n[D3D]\nTebThreadId=ON\n");
    CHECK(c.nopDinputPoll == AutoMode::Off);
    CHECK(c.noDinputPump);
    CHECK(c.d3d9TebThreadId);
    CHECK(c.warnings.empty());
    CHECK(parse_config("[Input]\nTebThreadId=on\n").d3d9TebThreadId == false);  // wrong section
    Config bad = parse_config("[Input]\nNopDinputPoll=maybe\nNoDinputPump=2\n[D3D]\nTebThreadId=fast\n");
    CHECK(bad.nopDinputPoll == AutoMode::Auto);
    CHECK_FALSE(bad.noDinputPump);
    CHECK_FALSE(bad.d3d9TebThreadId);
    CHECK(bad.warnings.size() == 3);
}
