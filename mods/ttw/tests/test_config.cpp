#include <doctest/doctest.h>
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <sstream>
#include <string>
#include "game/config.h"
#include "game/doctor.h"
#include "game/format.h"
#include "game/log.h"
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
    CHECK(c.warnings.empty());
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
}
