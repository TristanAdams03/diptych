#pragma once
// ttw_dualscreen.ini: [Server] BindAddress, Port; [Debug] LogLevel; [Doctor] Mode; [Pacing] FrameCapHz,
// DisableDxvkLimiter, Wait; [Profiler] Mode, ThresholdMs, ArmMs, SampleMs; [Affinity] MainMask,
// ReapplyMs, Priority; [Clock] FastQpc, FastTimeGetTime; [Input] NopDinputPoll, NoDinputPump;
// [D3D] TebThreadId.
// Portable, never throws.
#include <cstdint>
#include <string>
#include <string_view>
#include <vector>
#include "game/fastclock.h"
#include "game/log.h"
#include "game/pacer.h"

namespace ttwds::game {

// Container doctor (game/doctor.h): auto = only under Wine (GameNative/Winlator), so a PC
// install is never touched; on = always; off = never.
enum class DoctorMode { Auto, On, Off };

struct Config {
    std::string bind = "127.0.0.1";
    uint16_t port = 7960;
    LogLevel logLevel = LogLevel::Info;
    DoctorMode doctor = DoctorMode::Auto;
    // Main-loop frame cap in Hz (game/pacer.h): 0 = off, else 20..240, fractional allowed.
    double frameCapHz = 0.0;
    // With the cap on at load, set DXVK_FRAME_RATE=0 (unless it is set) so DXVK's own limiter,
    // which busy-waits on QPC, stays out of the way (game/fastclock.h should_disable_dxvk_limiter).
    bool disableDxvkLimiter = true;
    // How the pacer waits (game/pacer.h PaceWait): spin keeps the main thread on its fast core.
    PaceWait paceWait = PaceWait::Spin;
    // Sampling slow-frame profiler (game/profiler.h): off by default; frames >= ThresholdMs get a line.
    // Mode=on|hitch samples only frames already past ArmMs (every SampleMs); continuous every 1 ms.
    bool profilerOn = false;
    bool profilerContinuous = false;
    double profilerThresholdMs = 20.0;
    double profilerArmMs = 25.0;
    uint32_t profilerSampleMs = 2;
    // Main-thread core control (game/affinity.h): 0 = leave the main thread's mask alone.
    uint32_t affinityMask = 0;
    uint32_t affinityReapplyMs = 1000;
    bool affinityHighestPriority = false;
    // Fast QueryPerformanceCounter (game/fastclock.h): auto = only under Wine.
    AutoMode fastQpc = AutoMode::Auto;
    // winmm!timeGetTime from the fast clock: auto = when the QPC hook is on, on an ARM64 host.
    AutoMode fastTimeGetTime = AutoMode::Auto;
    // Runtime patches (game/tweaks.h), all switchable live with spike.setTweak.
    AutoMode nopDinputPoll = AutoMode::Auto;  // FNV's keyboard/mouse Poll(): auto = under Wine
    bool noDinputPump = false;                // Wine dinput8's per-poll X MsgWait (ARM64 host only)
    bool d3d9TebThreadId = false;             // DXVK's GetCurrentThreadId calls (ARM64 host only)
    std::vector<std::string> warnings;  // one per rejected value; logged after the log opens
};

// Sections and keys are case-insensitive; ';' and '#' start comments; unknown keys ignored.
// BindAddress must be a 127.x.x.x literal; Port 1-65535 and not a reserved port; FrameCapHz a
// decimal number, 0 or 20..240; [Profiler] Mode off|on|hitch|continuous, ThresholdMs and ArmMs
// decimal numbers 1..1000, SampleMs whole ms 1..50; [Affinity] MainMask hex (0x80) or decimal,
// ReapplyMs whole ms 100..10000, Priority normal|highest; [Pacing] DisableDxvkLimiter on|off;
// Wait spin|sleep; [Clock] FastQpc, FastTimeGetTime auto|on|off; [Input] NopDinputPoll auto|on|off,
// NoDinputPump on|off; [D3D] TebThreadId on|off.
Config parse_config(std::string_view text);

}  // namespace ttwds::game
