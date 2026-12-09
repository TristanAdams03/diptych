#pragma once
// ttw_dualscreen.ini: [Server] BindAddress, Port; [Debug] LogLevel; [Doctor] Mode; [Pacing] FrameCapHz;
// [Profiler] Mode, ThresholdMs, ArmMs, SampleMs; [Affinity] MainMask, ReapplyMs, Priority.
// Portable, never throws.
#include <cstdint>
#include <string>
#include <string_view>
#include <vector>
#include "game/log.h"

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
    std::vector<std::string> warnings;  // one per rejected value; logged after the log opens
};

// Sections and keys are case-insensitive; ';' and '#' start comments; unknown keys ignored.
// BindAddress must be a 127.x.x.x literal; Port 1-65535 and not a reserved port; FrameCapHz a
// decimal number, 0 or 20..240; [Profiler] Mode off|on|hitch|continuous, ThresholdMs and ArmMs
// decimal numbers 1..1000, SampleMs whole ms 1..50; [Affinity] MainMask hex (0x80) or decimal,
// ReapplyMs whole ms 100..10000, Priority normal|highest.
Config parse_config(std::string_view text);

}  // namespace ttwds::game
