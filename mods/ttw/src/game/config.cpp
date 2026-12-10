#include "game/config.h"
#include <algorithm>
#include <cctype>
#include "game/affinity.h"
#include "game/pacer.h"
#include "game/profiler.h"

namespace ttwds::game {

namespace {

std::string_view trim(std::string_view s) {
    while (!s.empty() && std::isspace(static_cast<unsigned char>(s.front()))) s.remove_prefix(1);
    while (!s.empty() && std::isspace(static_cast<unsigned char>(s.back()))) s.remove_suffix(1);
    return s;
}

std::string lower(std::string_view s) {
    std::string o(s);
    for (auto& c : o) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
    return o;
}

// 127.a.b.c with each octet 0-255.
bool is_loopback_literal(std::string_view s) {
    int octets = 0;
    size_t i = 0;
    while (i <= s.size()) {
        size_t j = s.find('.', i);
        if (j == std::string_view::npos) j = s.size();
        std::string_view part = s.substr(i, j - i);
        if (part.empty() || part.size() > 3) return false;
        int v = 0;
        for (char c : part) {
            if (c < '0' || c > '9') return false;
            v = v * 10 + (c - '0');
        }
        if (v > 255 || (octets == 0 && v != 127)) return false;
        ++octets;
        i = j + 1;
        if (j == s.size()) break;
    }
    return octets == 4;
}

// Ports other local tools on the device own (global constraints).
bool reserved_port(long p) {
    return (p >= 7786 && p <= 7788) || p == 8765 || p == 27000 || p == 28000;
}

// on/off switches: on|off|true|false|1|0, case-insensitive.
bool parse_switch(std::string_view s, bool& out) {
    const std::string v = lower(s);
    if (v == "on" || v == "true" || v == "1") out = true;
    else if (v == "off" || v == "false" || v == "0") out = false;
    else return false;
    return true;
}

}  // namespace

Config parse_config(std::string_view text) {
    Config c;
    std::string section;
    size_t pos = 0;
    while (pos < text.size()) {
        size_t eol = text.find('\n', pos);
        if (eol == std::string_view::npos) eol = text.size();
        std::string_view line = text.substr(pos, eol - pos);
        pos = eol + 1;

        line = trim(line);
        if (line.empty() || line.front() == ';' || line.front() == '#') continue;
        if (line.front() == '[') {
            const size_t close = line.find(']');
            section = lower(trim(line.substr(1, close == std::string_view::npos ? line.size() - 1 : close - 1)));
            continue;
        }
        const size_t eq = line.find('=');
        if (eq == std::string_view::npos) continue;
        const std::string key = lower(trim(line.substr(0, eq)));
        std::string_view value = line.substr(eq + 1);
        const size_t cmt = value.find_first_of(";#");
        if (cmt != std::string_view::npos) value = value.substr(0, cmt);
        value = trim(value);

        if (section == "server" && key == "bindaddress") {
            if (is_loopback_literal(value))
                c.bind = std::string(value);
            else
                c.warnings.push_back("BindAddress '" + std::string(value) + "' is not 127.x.x.x; using 127.0.0.1");
        } else if (section == "server" && key == "port") {
            long p = -1;
            if (!value.empty() && value.size() <= 5 &&
                std::all_of(value.begin(), value.end(), [](char ch) { return ch >= '0' && ch <= '9'; }))
                p = std::stol(std::string(value));
            if (p >= 1 && p <= 65535 && !reserved_port(p))
                c.port = static_cast<uint16_t>(p);
            else
                c.warnings.push_back("Port '" + std::string(value) + "' rejected; using 7960");
        } else if (section == "debug" && key == "loglevel") {
            const std::string v = lower(value);
            if (v == "off") c.logLevel = LogLevel::Off;
            else if (v == "info") c.logLevel = LogLevel::Info;
            else if (v == "debug") c.logLevel = LogLevel::Debug;
            else c.warnings.push_back("LogLevel '" + std::string(value) + "' unknown; using info");
        } else if (section == "doctor" && key == "mode") {
            const std::string v = lower(value);
            if (v == "auto") c.doctor = DoctorMode::Auto;
            else if (v == "on") c.doctor = DoctorMode::On;
            else if (v == "off") c.doctor = DoctorMode::Off;
            else c.warnings.push_back("Doctor Mode '" + std::string(value) + "' unknown; using auto");
        } else if (section == "pacing" && key == "framecaphz") {
            double hz = 0.0;
            if (parse_frame_cap(value, hz) && valid_frame_cap(hz))
                c.frameCapHz = hz;
            else
                c.warnings.push_back("FrameCapHz '" + std::string(value) + "' rejected (0 or 20..240); pacing off");
        } else if (section == "pacing" && key == "disabledxvklimiter") {
            if (!parse_switch(value, c.disableDxvkLimiter))
                c.warnings.push_back("DisableDxvkLimiter '" + std::string(value) + "' unknown (on|off); using on");
        } else if (section == "pacing" && key == "wait") {
            if (!parse_pace_wait(value, c.paceWait))
                c.warnings.push_back("Pacing Wait '" + std::string(value) + "' unknown (spin|sleep); using spin");
        } else if (section == "clock" && key == "fastqpc") {
            if (!parse_auto_mode(value, c.fastQpc))
                c.warnings.push_back("Clock FastQpc '" + std::string(value) + "' unknown (auto|on|off); using auto");
        } else if (section == "input" && key == "nopdinputpoll") {
            if (!parse_auto_mode(value, c.nopDinputPoll))
                c.warnings.push_back("Input NopDinputPoll '" + std::string(value) + "' unknown (auto|on|off); using auto");
        } else if (section == "input" && key == "nodinputpump") {
            if (!parse_switch(value, c.noDinputPump))
                c.warnings.push_back("Input NoDinputPump '" + std::string(value) + "' unknown (on|off); using off");
        } else if (section == "d3d" && key == "tebthreadid") {
            if (!parse_switch(value, c.d3d9TebThreadId))
                c.warnings.push_back("D3D TebThreadId '" + std::string(value) + "' unknown (on|off); using off");
        } else if (section == "clock" && key == "fasttimegettime") {
            if (!parse_auto_mode(value, c.fastTimeGetTime))
                c.warnings.push_back("Clock FastTimeGetTime '" + std::string(value) + "' unknown (auto|on|off); using auto");
        } else if (section == "profiler" && key == "mode") {
            const std::string v = lower(value);
            if (v == "on" || v == "hitch") {
                c.profilerOn = true;
                c.profilerContinuous = false;
            } else if (v == "continuous") {
                c.profilerOn = true;
                c.profilerContinuous = true;
            } else if (v == "off") {
                c.profilerOn = false;
            } else {
                c.warnings.push_back("Profiler Mode '" + std::string(value) + "' unknown; using off");
            }
        } else if (section == "profiler" && key == "thresholdms") {
            double ms = 0.0;
            if (parse_frame_cap(value, ms) && valid_profile_threshold(ms))
                c.profilerThresholdMs = ms;
            else
                c.warnings.push_back("Profiler ThresholdMs '" + std::string(value) + "' rejected (1..1000); using 20");
        } else if (section == "profiler" && key == "armms") {
            double ms = 0.0;
            if (parse_frame_cap(value, ms) && valid_profile_arm(ms))
                c.profilerArmMs = ms;
            else
                c.warnings.push_back("Profiler ArmMs '" + std::string(value) + "' rejected (1..1000); using 25");
        } else if (section == "profiler" && key == "samplems") {
            double ms = 0.0;
            if (parse_frame_cap(value, ms) && valid_profile_sample(ms))
                c.profilerSampleMs = static_cast<uint32_t>(ms);
            else
                c.warnings.push_back("Profiler SampleMs '" + std::string(value) + "' rejected (whole ms, 1..50); using 2");
        } else if (section == "affinity" && key == "mainmask") {
            uint32_t m = 0;
            if (parse_cpu_mask(value, m))
                c.affinityMask = m;
            else
                c.warnings.push_back("Affinity MainMask '" + std::string(value) + "' rejected (hex 0x.. or decimal); leaving the main thread alone");
        } else if (section == "affinity" && key == "reapplyms") {
            double ms = 0.0;
            if (parse_frame_cap(value, ms) && valid_reapply_ms(ms))
                c.affinityReapplyMs = static_cast<uint32_t>(ms);
            else
                c.warnings.push_back("Affinity ReapplyMs '" + std::string(value) + "' rejected (whole ms, 100..10000); using 1000");
        } else if (section == "affinity" && key == "priority") {
            ThreadPriority p = ThreadPriority::Normal;
            if (parse_thread_priority(value, p))
                c.affinityHighestPriority = p == ThreadPriority::Highest;
            else
                c.warnings.push_back("Affinity Priority '" + std::string(value) + "' unknown; using normal");
        }
    }
    return c;
}

}  // namespace ttwds::game
