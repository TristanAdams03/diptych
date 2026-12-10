// xNVSE entry points for TTW DualScreen (skeleton per xNVSE nvse_plugin_example/main.cpp:115-205).
//
// Threading: NVSEPlugin_Load starts the loopback WebSocket server (its own thread, never touches
// game memory). Everything that reads the game runs in the kMessage_MainGameLoop handler, which
// xNVSE dispatches on the game main thread (X Hooks_Gameplay.cpp:888-942).
//
// ServerInfo: the server starts at Load with ttw=false; whether TaleOfTwoWastelands.esm is
// loaded is only known once the data handler is populated, so it is decided at DeferredInit
// (first main-loop iteration) and pushed with WsServer::setInfo. A `hello` that arrives before
// that (main menu not reached yet) reports ttw:false; DeferredInit then pushes an unsolicited
// `welcome` with the final ServerInfo to every connected client.
//
// Container doctor: NVSEPlugin_Load runs before WinMain reads the INIs, so that is where the
// staged <root>\config INIs and <root>\appdata load order are copied into place (game/doctor.h)
// and the registry "Installed Path" is fixed. Under auto mode it only runs under Wine.
//
// Shutdown: WsServer::stop() joins a thread, so it is never called from DllMain or a static
// destructor (loader lock). It runs on kMessage_ExitGame / kMessage_ExitGame_Console (main
// thread); otherwise process exit tears the socket down. The server object is leaked on
// purpose so no static destructor ever joins.
#include <windows.h>
#include <d3d9.h>      // Direct3DCreate9 via GetProcAddress (no d3d9.lib): the doctor's adapter name
#include <mmsystem.h>  // timeBeginPeriod: 1 ms Sleep granularity for the frame pacer on Windows

#include <cstdint>
#include <string>

#include "game/config.h"
#include "game/doctor.h"
#include "game/format.h"
#include "game/log.h"
#include "game/pacer.h"
#include "game/perf.h"
#include "game/affinity_win.h"
#include "game/fastclock_win.h"
#include "game/tweaks_win.h"
#include "game/profiler_win.h"
#include "game/readers.h"
#include "game/seh.h"
#include "proto/messages.h"
#include "proto/pump.h"
#include "server/ws_server.h"

#include "nvse/PluginAPI.h"
#include "nvse/nvse_version.h"

#pragma comment(lib, "winmm.lib")

// xNVSE's common/ sources reference gLog (common/IDebugLog.h:78). Never opened: our own
// Logger writes ttw_dualscreen.log.
IDebugLog gLog;

namespace {

using ttwds::game::Config;
using ttwds::game::Logger;
using ttwds::game::LogLevel;

constexpr const char* kPluginName = "TTW DualScreen";
constexpr UInt32 kPluginVersion = 1;
constexpr const char* kPluginVersionString = "0.0.1-spike";

// Leaked like g_server: no destructor (and its mutex) runs at process detach.
Logger& g_log = *new Logger();
Config g_cfg;
bool g_inited = false;
std::string g_dir;  // ...\Data\NVSE\Plugins\ (with trailing backslash)

PluginHandle g_handle = static_cast<PluginHandle>(kPluginHandle_Invalid);
NVSEMessagingInterface* g_messaging = nullptr;
ttwds::server::WsServer* g_server = nullptr;  // leaked by design (see header comment)
ttwds::game::NvseGame* g_game = nullptr;
ttwds::proto::FramePump g_pump;
ttwds::proto::ServerInfo g_info;
DWORD g_mainTid = 0;
ULONGLONG g_t0 = 0;
bool g_wrongThreadLogged = false;
bool g_pumpErrorLogged = false;

struct PerfClock {
    LARGE_INTEGER freq{};
    LARGE_INTEGER prevTick{};
    ULONGLONG lastFlushMs = 0;
    uint64_t lastTickUs = 0;  // plugin time in the previous main-loop call (inside this frame)
    ttwds::game::PerfWindow win;

    uint64_t us(LONGLONG ticks) const {
        return freq.QuadPart > 0 ? static_cast<uint64_t>(ticks * 1000000LL / freq.QuadPart) : 0;
    }
    void reset(ULONGLONG nowMs) {
        lastFlushMs = nowMs;
        win.reset();
    }
} g_perf;

// Exact-rate main-loop frame cap ([Pacing] FrameCapHz, spike.setFrameCap); main thread only.
ttwds::game::FramePacer g_pacer;
bool g_timerPeriodSet = false;  // timeBeginPeriod(1) is held while the cap is on
// Sampling slow-frame profiler ([Profiler], spike.profile). Leaked like g_log and g_server: no
// static destructor ever joins its sampler thread at process exit.
ttwds::game::SamplingProfiler& g_prof = *new ttwds::game::SamplingProfiler(g_log);
uint64_t g_lastPaceWaitUs = 0;  // the pacer's wait at the top of this main-loop call (profiler lines)
// Main-thread core control ([Affinity], spike.setAffinity) and the per-frame CPU histogram.
ttwds::game::MainThreadAffinity& g_aff = *new ttwds::game::MainThreadAffinity(g_log);
// Fast QueryPerformanceCounter under Wine ([Clock] FastQpc). Leaked: its worker never stops.
ttwds::game::FastClock& g_clock = *new ttwds::game::FastClock(g_log);
// Live A/B switches of the runtime patches (spike.setTweak, game/tweaks.h).
ttwds::game::TweakControl& g_tweaks = *new ttwds::game::TweakControl(g_log, g_clock);
bool g_underWine = false;  // decided once in init_once
// The pacer sleeps with NtDelayExecution (sub-ms under Wine) until g_spinMarginNs before a deadline.
using NtDelayExecutionFn = LONG(NTAPI*)(BOOLEAN, const LARGE_INTEGER*);
NtDelayExecutionFn g_ntDelay = nullptr;
int64_t g_spinMarginNs = ttwds::game::kPaceSpinMarginNativeNs;

void log_container_inis() {
    char home[MAX_PATH] = {};
    const DWORD n = GetEnvironmentVariableA("USERPROFILE", home, static_cast<DWORD>(sizeof home));
    if (n == 0 || n >= sizeof home) return;
    const std::string dir = std::string(home, n) + "\\Documents\\My Games\\FalloutNV\\";
    const std::string fIni = dir + "Fallout.ini";
    const std::string fPrefs = dir + "FalloutPrefs.ini";
    const std::string fCustom = dir + "FalloutCustom.ini";
    auto rd = [](const std::string& p, const char* sec, const char* key, int defVal) -> int {
        return static_cast<int>(GetPrivateProfileIntA(sec, key, defVal, p.c_str()));
    };
    // FalloutCustom.ini is applied last, so it overrides Fallout.ini and FalloutPrefs.ini.
    auto rdC = [&](const char* sec, const char* key, int defVal) -> int {
        const int cv = rd(fCustom, sec, key, -999);
        return cv != -999 ? cv : rd(fIni, sec, key, defVal);
    };
    auto rdP = [&](const char* sec, const char* key) -> int {
        const int cv = rd(fCustom, sec, key, -999);
        return cv != -999 ? cv : rd(fPrefs, sec, key, -1);
    };
    g_log.info(
        "ini diag (%s): ThreadedAI=%d HWThreads=%d HavokThreads=%d MultiAudio=%d AlwaysActive=%d | "
        "Size=%dx%d Full=%d VSync=%d MSAA=%d Shadows=%d ShadowRes=%d ActorShad=%d/%d/%d WaterRefl=%d Grass=%d",
        GetFileAttributesA(fCustom.c_str()) != INVALID_FILE_ATTRIBUTES ? "custom+ini" : "ini",
        rdC("General", "bUseThreadedAI", -1), rdC("General", "iNumHWThreads", -1),
        rdC("HAVOK", "iNumHavokThreads", -1), rdC("Audio", "bMultiThreadAudio", -1),
        rdC("General", "bAlwaysActive", -1),
        rdP("Display", "iSize W"), rdP("Display", "iSize H"), rdP("Display", "bFull Screen"),
        rdP("Display", "iPresentInterval"), rdP("Display", "iMultiSample"), rdP("Display", "bDrawShadows"),
        rdP("Display", "iShadowMapResolution"), rdP("Display", "bDoActorShadows"),
        rdP("Display", "iActorShadowCountExt"), rdP("Display", "iActorShadowCountInt"),
        rdP("Water", "bUseWaterReflections"), rdP("Grass", "fGrassStartFadeDistance"));
}

void flush_perf_window(const char* reason, ULONGLONG nowMs) {
    if (g_perf.win.frames > 0 || g_perf.win.ticks > 0)
        g_log.info("%s | heavy cmds waiting=%zu%s%s%s", g_perf.win.summary(reason).c_str(), g_pump.deferred(),
                   g_pacer.enabled() ? ttwds::game::pace_summary(g_pacer).c_str() : "",
                   g_aff.windowSummary().c_str(), g_clock.windowSummary(nowMs - g_perf.lastFlushMs).c_str());
    g_perf.reset(nowMs);
    g_pacer.resetStats();
    g_aff.resetWindow();
    g_clock.resetWindow();
    g_prof.flushWindow(reason);
}

int64_t qpc_ns() {
    LARGE_INTEGER t{};
    QueryPerformanceCounter(&t);
    return ttwds::game::ticks_to_ns(t.QuadPart, g_perf.freq.QuadPart);
}

// Holds the main thread until deadlineNs ([Pacing] Wait, game/pacer.h has the arithmetic and its
// tests). A deadline more than 250 ms out is ignored (the pacer never asks for one).
// - spin (default): Sleep for all but the last ~1.5-2.5 ms, then yield until the deadline. The
//   busy last stretch keeps the Thor's governor from clocking down or migrating the main thread
//   (fight A/B: 'sleep' had 2-3x the late frames); with [Clock] FastQpc each QPC is ~37 ns.
// - sleep: NtDelayExecution until g_spinMarginNs before it (250 us under Wine, where the sleep is
//   a microsecond select(); 2 ms on Windows, which sleeps in timer ticks), then YieldProcessor.
void wait_until_ns(int64_t deadlineNs) {
    const int64_t remaining = deadlineNs - qpc_ns();
    if (!ttwds::game::pace_should_wait(remaining)) return;
    if (g_cfg.paceWait == ttwds::game::PaceWait::Spin) {
        const DWORD ms = static_cast<DWORD>(ttwds::game::pace_spin_sleep_ms(remaining));
        if (ms > 0) Sleep(ms);
        while (qpc_ns() < deadlineNs) {
            if (!SwitchToThread()) YieldProcessor();
        }
        return;
    }
    const int64_t sleepNs = ttwds::game::pace_sleep_ns(remaining, g_spinMarginNs);
    if (sleepNs > 0) {
        if (g_ntDelay) {
            LARGE_INTEGER interval{};
            interval.QuadPart = ttwds::game::nt_relative_interval(sleepNs);
            g_ntDelay(FALSE, &interval);
        } else {
            Sleep(static_cast<DWORD>(sleepNs / 1000000));
        }
    }
    while (qpc_ns() < deadlineNs) YieldProcessor();
}

// First thing in each main-loop call, before the perf frame measurement, so the perf window
// measures paced frame starts. game/pacer.h decides the deadline (and re-anchors after a load or
// hitch); this only waits for it.
void pace_frame() {
    g_lastPaceWaitUs = 0;
    if (g_pacer.enabled() && !g_timerPeriodSet) {
        timeBeginPeriod(1);
        g_timerPeriodSet = true;
    } else if (!g_pacer.enabled() && g_timerPeriodSet) {
        timeEndPeriod(1);
        g_timerPeriodSet = false;
    }
    if (!g_pacer.enabled() || g_perf.freq.QuadPart <= 0) return;
    const int64_t now = qpc_ns();
    const int64_t deadline = g_pacer.plan(now);
    if (deadline > now) {
        g_prof.setPaceWait(true);  // samples taken in our own wait are not game work
        wait_until_ns(deadline);
        g_prof.setPaceWait(false);
        const int64_t started = qpc_ns();
        g_pacer.started(started);
        g_lastPaceWaitUs = static_cast<uint64_t>(started - now) / 1000;
    } else {
        g_pacer.started(now);
    }
}

// Sets the frame cap (validated by the caller: 0 or 20..240). From spike.setFrameCap, on the main
// thread inside the frame pump. The perf window is closed first so it keeps the old cap's numbers
// and the next one measures only the new cap.
void apply_frame_cap(double hz) {
    const double old = g_pacer.rateHz();
    if (hz == old) return;
    flush_perf_window("cap change", GetTickCount64());
    g_pacer.setRateHz(hz);
    if (g_pacer.enabled())
        g_log.info("pace: frame cap %.3f -> %.3f Hz (GameNative's FPS limiter must be off)", old, g_pacer.rateHz());
    else
        g_log.info("pace: frame cap %.3f Hz -> off", old);
}

// Full path of this DLL, from our own module handle (the game's working directory is the FNV
// root, but we do not rely on it). Empty if it cannot be resolved.
std::string module_path() {
    HMODULE self = nullptr;
    if (!GetModuleHandleExA(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT,
                            reinterpret_cast<LPCSTR>(&module_path), &self))
        return {};
    char buf[MAX_PATH * 2] = {};
    const DWORD n = GetModuleFileNameA(self, buf, static_cast<DWORD>(sizeof buf));
    if (n == 0 || n >= sizeof buf) return {};
    return std::string(buf, n);
}

std::string plugin_dir() {
    const std::string path = module_path();
    if (path.empty()) return "Data\\NVSE\\Plugins\\";
    const size_t slash = path.find_last_of("\\/");
    return slash == std::string::npos ? std::string() : path.substr(0, slash + 1);
}

std::string env_var(const char* name) {
    char buf[MAX_PATH * 2] = {};
    const DWORD n = GetEnvironmentVariableA(name, buf, static_cast<DWORD>(sizeof buf));
    return (n == 0 || n >= sizeof buf) ? std::string() : std::string(buf, n);
}

// GameNative / Winlator run the game under Wine (Proton). Wine's ntdll exports
// wine_get_version unless a staging option hides it; every Wine prefix has HKCU\Software\Wine.
bool running_under_wine() {
    if (HMODULE nt = GetModuleHandleA("ntdll.dll"))
        if (GetProcAddress(nt, "wine_get_version")) return true;
    HKEY k = nullptr;
    if (RegOpenKeyExA(HKEY_CURRENT_USER, "Software\\Wine", 0, KEY_QUERY_VALUE, &k) == ERROR_SUCCESS) {
        RegCloseKey(k);
        return true;
    }
    return false;
}

// HKLM\SOFTWARE\Bethesda Softworks\FalloutNV "Installed Path". From a 32-bit process the
// 32-bit view (KEY_WOW64_32KEY) is HKLM\SOFTWARE\WOW6432Node\..., which is where FNV and
// its tools (all 32-bit) look; naming WOW6432Node explicitly from a 32-bit process is not
// portable across Windows and Wine.
std::string ensure_installed_path(const std::string& want) {
    HKEY k = nullptr;
    LONG rc = RegCreateKeyExA(HKEY_LOCAL_MACHINE, "SOFTWARE\\Bethesda Softworks\\FalloutNV", 0, nullptr,
                              REG_OPTION_NON_VOLATILE, KEY_QUERY_VALUE | KEY_SET_VALUE | KEY_WOW64_32KEY, nullptr,
                              &k, nullptr);
    if (rc != ERROR_SUCCESS) return "open failed (" + std::to_string(rc) + ")";
    char cur[MAX_PATH * 2] = {};
    DWORD type = 0;
    DWORD cb = static_cast<DWORD>(sizeof cur - 1);
    std::string result;
    if (RegQueryValueExA(k, "Installed Path", nullptr, &type, reinterpret_cast<LPBYTE>(cur), &cb) == ERROR_SUCCESS &&
        type == REG_SZ && ttwds::game::same_path_ci(cur, want)) {
        result = "ok";
    } else {
        rc = RegSetValueExA(k, "Installed Path", 0, REG_SZ, reinterpret_cast<const BYTE*>(want.c_str()),
                            static_cast<DWORD>(want.size() + 1));
        result = rc == ERROR_SUCCESS ? "set (was '" + std::string(cur) + "')" : "set failed (" + std::to_string(rc) + ")";
    }
    RegCloseKey(k);
    return result;
}

// The default adapter as the game will see it: FNV compares Description with FalloutPrefs.ini
// [Display] sD3DDevice and opens its launcher (which resets the graphics settings) on a mismatch.
// FalloutNV.exe imports d3d9.dll, so this is the same DXVK/Wine module the game will use.
struct AdapterQuery {
    char desc[MAX_DEVICE_IDENTIFIER_STRING];
    DWORD vendor;
    DWORD device;
    bool ok;
};

void query_default_adapter(void* ctx) {
    auto* q = static_cast<AdapterQuery*>(ctx);
    HMODULE m = LoadLibraryW(L"d3d9.dll");
    if (!m) return;
    using CreateFn = IDirect3D9*(WINAPI*)(UINT);
    if (auto create = reinterpret_cast<CreateFn>(GetProcAddress(m, "Direct3DCreate9"))) {
        if (IDirect3D9* d3d = create(D3D_SDK_VERSION)) {
            D3DADAPTER_IDENTIFIER9 id{};
            if (SUCCEEDED(d3d->GetAdapterIdentifier(D3DADAPTER_DEFAULT, 0, &id))) {
                lstrcpynA(q->desc, id.Description, sizeof q->desc);
                q->vendor = id.VendorId;
                q->device = id.DeviceId;
                q->ok = true;
            }
            d3d->Release();
        }
    }
    FreeLibrary(m);
}

std::string default_adapter_description() {
    AdapterQuery q{};
    LARGE_INTEGER t0{}, t1{};
    QueryPerformanceCounter(&t0);
    unsigned long code = 0;
    const bool clean = ttwds::game::seh_call(query_default_adapter, &q, &code);
    QueryPerformanceCounter(&t1);
    const auto us = static_cast<unsigned long long>(g_perf.us(t1.QuadPart - t0.QuadPart));
    if (!clean) {
        g_log.info("doctor: adapter query faulted (0x%08lx); sD3DDevice left alone", code);
        return {};
    }
    if (!q.ok) {
        g_log.info("doctor: no D3D9 adapter identifier (%lluus); sD3DDevice left alone", us);
        return {};
    }
    g_log.info("doctor: adapter \"%s\" vendor %04lx device %04lx (%lluus)", q.desc, q.vendor, q.device, us);
    return q.desc;
}

// See the header comment and game/doctor.h. Runs once, from NVSEPlugin_Load.
void run_container_doctor() {
    using ttwds::game::DoctorMode;
    LARGE_INTEGER t0{}, t1{};
    QueryPerformanceCounter(&t0);
    const bool wine = running_under_wine();
    if (g_cfg.doctor == DoctorMode::Off || (g_cfg.doctor == DoctorMode::Auto && !wine)) {
        g_log.info("doctor: skipped (mode %s, wine=%d)", g_cfg.doctor == DoctorMode::Off ? "off" : "auto", wine ? 1 : 0);
        return;
    }
    const std::string dll = module_path();
    const std::string root = ttwds::game::game_root_from_plugin_path(dll);
    if (root.empty()) {
        g_log.info("doctor: skipped (plugin is not under <root>\\Data\\NVSE\\Plugins: '%s')", dll.c_str());
        return;
    }
    const std::string reg = ensure_installed_path(ttwds::game::installed_path_value(root));
    const std::string home = env_var("USERPROFILE");
    ttwds::game::DoctorPaths paths;
    paths.root = root;
    if (!home.empty()) {
        paths.docsDir = home + "\\Documents\\My Games\\FalloutNV";
        paths.appDir = home + "\\AppData\\Local\\FalloutNV";
    }
    paths.adapterDesc = default_adapter_description();
    const ttwds::game::DoctorResult r = ttwds::game::sync_container_files(paths);
    QueryPerformanceCounter(&t1);
    for (const auto& n : r.notes) g_log.info("doctor: %s", n.c_str());
    g_log.info("doctor: root=%s wine=%d registry=%s | %s | %lluus", root.c_str(), wine ? 1 : 0, reg.c_str(),
               r.summary().c_str(), static_cast<unsigned long long>(g_perf.us(t1.QuadPart - t0.QuadPart)));
}

std::string read_file(const std::string& path) {
    std::string out;
    if (std::FILE* f = std::fopen(path.c_str(), "rb")) {
        char buf[4096];
        size_t n;
        while ((n = std::fread(buf, 1, sizeof buf, f)) > 0 && out.size() < (1u << 16)) out.append(buf, n);
        std::fclose(f);
    }
    return out;
}

void init_once() {
    if (g_inited) return;
    g_inited = true;
    g_t0 = GetTickCount64();
    QueryPerformanceFrequency(&g_perf.freq);
    g_perf.reset(g_t0);
    g_dir = plugin_dir();
    const std::string ini = read_file(g_dir + "ttw_dualscreen.ini");
    g_cfg = ttwds::game::parse_config(ini);
    g_log.open(g_dir + "ttw_dualscreen.log", g_cfg.logLevel);
    g_log.info("%s %s (log level %s)", kPluginName, kPluginVersionString, ttwds::game::log_level_name(g_cfg.logLevel));
    g_log.info("ini: %s%s", (g_dir + "ttw_dualscreen.ini").c_str(), ini.empty() ? " (missing or empty; defaults)" : "");
    for (const auto& w : g_cfg.warnings) g_log.info("ini warning: %s", w.c_str());
    g_prof.init(g_cfg.profilerThresholdMs, g_cfg.profilerArmMs, g_cfg.profilerSampleMs, g_cfg.profilerContinuous,
                g_perf.freq.QuadPart);
    g_aff.init(g_cfg.affinityMask, g_cfg.affinityReapplyMs,
               g_cfg.affinityHighestPriority ? ttwds::game::ThreadPriority::Highest : ttwds::game::ThreadPriority::Normal);
    if (g_cfg.affinityMask)
        g_log.info("affinity: ini MainMask %s, re-applied every %u ms from the first MainGameLoop",
                   ttwds::game::cpu_mask_hex(g_cfg.affinityMask).c_str(), static_cast<unsigned>(g_cfg.affinityReapplyMs));
    g_pacer.setRateHz(g_cfg.frameCapHz);
    g_underWine = running_under_wine();
    if (HMODULE nt = GetModuleHandleA("ntdll.dll"))
        g_ntDelay = reinterpret_cast<NtDelayExecutionFn>(GetProcAddress(nt, "NtDelayExecution"));
    g_spinMarginNs = g_underWine ? ttwds::game::kPaceSpinMarginWineNs : ttwds::game::kPaceSpinMarginNativeNs;
    if (g_pacer.enabled())
        g_log.info("pace: frame cap %.3f Hz from ini (period %lld ns; GameNative's FPS limiter must be off); "
                   "Wait=%s (%s)",
                   g_pacer.rateHz(), static_cast<long long>(g_pacer.periodNs()),
                   ttwds::game::pace_wait_name(g_cfg.paceWait),
                   g_cfg.paceWait == ttwds::game::PaceWait::Spin
                       ? "Sleep to 1.5-2.5 ms before, then spin on QPC"
                       : (g_ntDelay ? (g_underWine ? "NtDelayExecution to 250 us before, then spin"
                                                   : "NtDelayExecution to 2 ms before, then spin")
                                    : "Sleep, then spin"));
}

// [Pacing] DisableDxvkLimiter: DXVK reads DXVK_FRAME_RATE when it creates the swapchain, after
// plugin load, and the variable overrides dxvk.conf's d3d9.maxFrameRate (0 = no limit). Only with
// the plugin's cap on at load: spike.setFrameCap later cannot reach an existing swapchain.
void maybe_disable_dxvk_limiter() {
    const std::string fr = env_var("DXVK_FRAME_RATE");
    if (!ttwds::game::should_disable_dxvk_limiter(g_cfg.disableDxvkLimiter, g_cfg.frameCapHz, fr)) {
        if (g_cfg.frameCapHz > 0.0)
            g_log.info("pace: DXVK's frame limiter left alone (DisableDxvkLimiter=%s, DXVK_FRAME_RATE='%s')",
                       g_cfg.disableDxvkLimiter ? "on" : "off", fr.c_str());
        return;
    }
    if (SetEnvironmentVariableA("DXVK_FRAME_RATE", "0"))
        g_log.info("pace: set DXVK_FRAME_RATE=0: DXVK's own frame limiter off (it busy-waits on QPC; the plugin "
                   "paces at %.3f Hz). DXVK_CONFIG='%s'",
                   g_cfg.frameCapHz, env_var("DXVK_CONFIG").c_str());
    else
        g_log.info("pace: could not set DXVK_FRAME_RATE (%lu)", GetLastError());
}

struct ServerTransport final : ttwds::proto::ITransport {
    ttwds::server::WsServer& s;
    explicit ServerTransport(ttwds::server::WsServer& srv) : s(srv) {}
    bool pollCommand(std::string& id, std::string& name) override {
        nlohmann::json unused;
        return pollCommand(id, name, unused);
    }
    bool pollCommand(std::string& id, std::string& name, nlohmann::json& args) override {
        ttwds::server::PendingCommand pc;
        if (!s.pollCommand(pc)) return false;
        id = std::move(pc.id);
        name = std::move(pc.name);
        args = std::move(pc.args);
        return true;
    }
    void sendToAll(std::string text) override { s.sendToAll(std::move(text)); }
    bool hasSpikeSubscriber(int& rateHz) override { return s.hasSpikeSubscriber(rateHz); }
};

// For the profiler's frame lines: where the player is now (a guarded game read, see
// NvseGame::location), so no app subscriber is needed for the line to name the cell.
const char* current_location() { return g_game ? g_game->location(GetTickCount64()) : nullptr; }

void on_main_loop() {
    const DWORD tid = GetCurrentThreadId();
    if (!g_mainTid) {
        g_mainTid = tid;
        if (g_game) g_game->setMainThread(tid);
        g_log.info("first MainGameLoop (main thread %lu)", tid);
        // The sampler needs the main thread's handle and stack bounds, so it starts here.
        if (g_cfg.profilerOn) {
            ttwds::game::ProfilerChange turnOn;
            turnOn.on = true;
            if (const char* err = g_prof.configure(turnOn)) g_log.info("prof: [Profiler] Mode: %s", err);
        }
    } else if (tid != g_mainTid) {
        if (!g_wrongThreadLogged) g_log.info("MainGameLoop on unexpected thread %lu; skipped", tid);
        g_wrongThreadLogged = true;
        return;
    }
    pace_frame();
    // Publishes the new frame's start (hitch mode arms on it) and attributes the frame that just ended.
    // lastTickUs is the plugin's work at the start of that frame; current_location is only called
    // when a frame line is written.
    if (g_prof.on()) g_prof.onFrame(qpc_ns(), g_lastPaceWaitUs, g_perf.lastTickUs, current_location);
    // Re-pins the main thread when [Affinity] / spike.setAffinity asks (the vendor service keeps
    // overwriting it) and records which CPU this frame starts on.
    g_aff.onFrame(GetTickCount64());
    if (!g_server || !g_game) return;
    const ULONGLONG nowMs = GetTickCount64();
    LARGE_INTEGER tStart{};
    QueryPerformanceCounter(&tStart);
    // A hitch is only recorded here; its log line is written after tEnd so the /sdcard write
    // neither inflates this tick's pluginUs nor delays the commands and snapshot push below.
    uint64_t hitchFrameUs = 0, hitchPluginUs = 0;
    if (g_perf.prevTick.QuadPart != 0) {
        const uint64_t frameUs = g_perf.us(tStart.QuadPart - g_perf.prevTick.QuadPart);
        if (g_perf.win.addFrame(frameUs)) {
            hitchFrameUs = frameUs;
            hitchPluginUs = g_perf.lastTickUs;  // plugin time inside the hitched frame
        }
    }
    g_perf.prevTick = tStart;

    ServerTransport t(*g_server);
    try {
        // Replies can be many KB (inventory, world markers): full text only at debug level so
        // commands sent mid-fight do not write KBs to /sdcard on the main thread. The pump runs
        // at most one heavy read per frame, none on a snapshot-push frame and none while
        // loading (proto/pump.h), so the plugin's share of a 16.7 ms frame stays small.
        g_pump.tick(*g_game, t, static_cast<int64_t>(nowMs - g_t0),
                    [](const std::string& id, const std::string& name, const std::string& reply) {
                        if (g_log.level() >= LogLevel::Debug)
                            g_log.debug("command %s id=%s -> %s", name.c_str(), id.c_str(), reply.c_str());
                        else if (reply.find("\"ok\":false") != std::string::npos)
                            g_log.info("command %s id=%s failed (%zu bytes; LogLevel=debug for the reply)",
                                       name.c_str(), id.c_str(), reply.size());
                    });
    } catch (...) {
        if (!g_pumpErrorLogged) g_log.info("frame pump threw a C++ exception; continuing");
        g_pumpErrorLogged = true;
    }

    LARGE_INTEGER tEnd{};
    QueryPerformanceCounter(&tEnd);
    g_perf.lastTickUs = g_perf.us(tEnd.QuadPart - tStart.QuadPart);
    g_perf.win.addTick(g_perf.lastTickUs);
    if (hitchFrameUs)  // the location is read here, after tEnd: only hitch frames pay for it
        g_log.info("%s", ttwds::game::hitch_line(hitchFrameUs, hitchPluginUs, g_game->location(nowMs)).c_str());
    if (nowMs - g_perf.lastFlushMs >= 30000) {
        // While a cap or a core mask is on every window is logged: an A/B reads exactly these lines.
        if (g_perf.win.troubled() || g_pacer.enabled() || g_aff.managing()) {
            flush_perf_window("30s", nowMs);
        } else {
            g_perf.reset(nowMs);
            g_pacer.resetStats();
            g_aff.resetWindow();
            g_clock.resetWindow();
            g_prof.flushWindow("30s");
        }
    }
}

void on_deferred_init() {
    if (!g_game) return;
    const int idx = g_game->ttwModIndex();
    g_info.ttw = idx >= 0;
    if (g_server) {
        g_server->setInfo(g_info);
        // Clients that said hello before DeferredInit got ttw:false; re-announce.
        g_server->sendToAll(ttwds::proto::welcome_json(g_info));
    }
    if (idx >= 0)
        g_log.info("DeferredInit: TaleOfTwoWastelands.esm loaded at index %02X", static_cast<unsigned>(idx));
    else
        g_log.info("DeferredInit: TaleOfTwoWastelands.esm not loaded");
}

void message_handler(NVSEMessagingInterface::Message* msg) {
    if (!msg) return;
    switch (msg->type) {
        case NVSEMessagingInterface::kMessage_MainGameLoop:
            on_main_loop();
            break;
        case NVSEMessagingInterface::kMessage_DeferredInit:
            on_deferred_init();
            break;
        case NVSEMessagingInterface::kMessage_PostLoadGame: {
            // data = (void*)bLoadSucceeded (X Serialization.cpp:763)
            const bool ok = msg->data != nullptr;
            g_log.info("PostLoadGame (success=%d)", ok ? 1 : 0);
            if (g_game) g_game->onPostLoadGame(ok);
            if (ok) g_tweaks.onPostLoadGame();  // arms dinputNoPump once the startup movies are over
            g_pump.resetPushClock();
            break;
        }
        case NVSEMessagingInterface::kMessage_NewGame:
            g_log.info("NewGame");
            if (g_game) g_game->onNewGame();
            g_tweaks.onPostLoadGame();  // the startup movies are over here too
            g_pump.resetPushClock();
            break;
        case NVSEMessagingInterface::kMessage_PreLoadGame:
            g_log.info("PreLoadGame");
            if (g_game) g_game->onPreLoadGame();
            break;
        case NVSEMessagingInterface::kMessage_ExitToMainMenu:
            flush_perf_window("menu", GetTickCount64());
            g_log.info("ExitToMainMenu");
            if (g_game) g_game->onExitToMainMenu();
            break;
        case NVSEMessagingInterface::kMessage_ExitGame:
        case NVSEMessagingInterface::kMessage_ExitGame_Console:
            flush_perf_window("exit", GetTickCount64());
            g_prof.shutdown();
            g_log.info("exit game: stopping server");
            if (g_server) g_server->stop();
            break;
        default:
            break;
    }
}

}  // namespace

extern "C" {

bool NVSEPlugin_Query(const NVSEInterface* nvse, PluginInfo* info) {
    init_once();
    info->infoVersion = PluginInfo::kInfoVersion;
    info->name = kPluginName;
    info->version = kPluginVersion;
    if (nvse->isEditor) {
        g_log.force("query: refusing to load in the editor");
        return false;
    }
    if (nvse->runtimeVersion != RUNTIME_VERSION_1_4_0_525) {
        g_log.force("query: refusing: runtime %08X is not FNV 1.4.0.525 (%08X)", nvse->runtimeVersion,
                   static_cast<UInt32>(RUNTIME_VERSION_1_4_0_525));
        return false;
    }
    g_log.info("query: ok (xNVSE %s, runtime %08X)", ttwds::game::xnvse_version_string(nvse->nvseVersion).c_str(),
               nvse->runtimeVersion);
    return true;
}

bool NVSEPlugin_Load(NVSEInterface* nvse) {
    init_once();
    // Before anything else and before WinMain loads the INIs (see header comment).
    run_container_doctor();
    log_container_inis();
    g_handle = nvse->GetPluginHandle();
    g_messaging = static_cast<NVSEMessagingInterface*>(nvse->QueryInterface(kInterface_Messaging));
    if (!g_messaging) {
        g_log.info("load: failed: no messaging interface");
        return false;
    }
    if (g_messaging->version < 4)
        g_log.info("load: messaging interface v%u < 4: no MainGameLoop, the plugin will stay idle",
                   g_messaging->version);
    auto* console = static_cast<NVSEConsoleInterface*>(nvse->QueryInterface(kInterface_Console));
    g_log.info("load: console interface %s (v%u)", console ? "available" : "unavailable", console ? console->version : 0u);

    g_info.pluginVersion = kPluginVersionString;
    g_info.game = "FalloutNV 1.4.0.525";
    g_info.xnvse = ttwds::game::xnvse_version_string(nvse->nvseVersion);
    g_info.ttw = false;  // decided at DeferredInit

    g_game = new ttwds::game::NvseGame(g_log);
    g_game->setConsole(console);
    g_game->setPacer(&g_pacer, apply_frame_cap, g_cfg.frameCapHz);
    g_game->setProfiler(&g_prof);
    g_game->setAffinityControl(&g_aff);
    // Register before starting the server so a failed Load never leaves a socket open.
    if (!g_messaging->RegisterListener(g_handle, "NVSE", message_handler)) {
        g_log.info("load: RegisterListener failed");
        return false;
    }

    g_server = new ttwds::server::WsServer();
    g_server->setEventLog([](const std::string& e) { g_log.info("server: %s", e.c_str()); });
    if (g_server->start(g_cfg.bind, g_cfg.port, g_info))
        g_log.info("load: server listening on %s:%u", g_cfg.bind.c_str(), static_cast<unsigned>(g_server->port()));
    else
        g_log.info("load: server failed to start on %s:%u (port in use?); plugin stays loaded, idle",
                   g_cfg.bind.c_str(), static_cast<unsigned>(g_cfg.port));

    // Last, once Load can no longer fail: xNVSE FreeLibrary()s a plugin whose Load fails, and the
    // fast clock's hook jumps into this DLL (it also pins the DLL).
    maybe_disable_dxvk_limiter();
    g_clock.start(g_cfg.fastQpc, g_cfg.fastTimeGetTime, g_underWine);
    // Every tweak change closes the perf window first, so each 30 s window measures one setup.
    g_tweaks.setBeforeChange([](const char* reason) { flush_perf_window(reason, GetTickCount64()); });
    ttwds::game::TweakControl::Init tweakInit;
    tweakInit.nopDinputPoll = g_cfg.nopDinputPoll;
    tweakInit.noDinputPump = g_cfg.noDinputPump;
    tweakInit.d3d9TebThreadId = g_cfg.d3d9TebThreadId;
    tweakInit.underWine = g_underWine;
    g_tweaks.init(tweakInit);
    g_game->setTweakControl(&g_tweaks);
    g_log.info("load: ok");
    return true;
}

}  // extern "C"
