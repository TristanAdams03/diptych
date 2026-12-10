#pragma once
// auto | on | off switches of the runtime patches ([Clock] FastQpc / FastTimeGetTime,
// [Input] NopDinputPoll). What auto means is up to each patch (usually: only under Wine).
#include <cctype>
#include <cstdint>
#include <string>
#include <string_view>

namespace ttwds::game {

enum class AutoMode : uint8_t { Auto, On, Off };

inline const char* auto_mode_name(AutoMode m) {
    return m == AutoMode::On ? "on" : (m == AutoMode::Off ? "off" : "auto");
}

// Case-insensitive; false (out untouched) for anything else.
inline bool parse_auto_mode(std::string_view s, AutoMode& out) {
    std::string v(s);
    for (auto& c : v) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
    if (v == "auto") out = AutoMode::Auto;
    else if (v == "on") out = AutoMode::On;
    else if (v == "off") out = AutoMode::Off;
    else return false;
    return true;
}

}  // namespace ttwds::game
