#pragma once
// ttw_dualscreen.ini: [Server] BindAddress, Port; [Debug] LogLevel; [Doctor] Mode; [Pacing] FrameCapHz.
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
    std::vector<std::string> warnings;  // one per rejected value; logged after the log opens
};

// Sections and keys are case-insensitive; ';' and '#' start comments; unknown keys ignored.
// BindAddress must be a 127.x.x.x literal; Port 1-65535 and not a reserved port; FrameCapHz a
// decimal number, 0 or 20..240.
Config parse_config(std::string_view text);

}  // namespace ttwds::game
