#include "game/format.h"
#include <cstdio>

namespace ttwds::game {

std::string xnvse_version_string(uint32_t v) {
    char b[32];
    std::snprintf(b, sizeof b, "%u.%u.%u", (v >> 24) & 0xFFu, (v >> 16) & 0xFFu, (v >> 4) & 0xFFFu);
    return b;
}

std::string hex_form_id(uint32_t formId) {
    char b[16];
    std::snprintf(b, sizeof b, "%08X", formId);
    return b;
}

bool parse_form_id(const std::string& hex, uint32_t& out) {
    if (hex.empty() || hex.size() > 8) return false;
    uint32_t val = 0;
    for (unsigned char c : hex) {
        uint32_t d = 0;
        if (c >= '0' && c <= '9') d = c - '0';
        else if (c >= 'a' && c <= 'f') d = 10 + (c - 'a');
        else if (c >= 'A' && c <= 'F') d = 10 + (c - 'A');
        else return false;
        val = (val << 4) | d;
    }
    if (val == 0) return false;
    out = val;
    return true;
}

std::string equip_line(uint32_t formId) { return "player.equipitem " + hex_form_id(formId) + " 0 1"; }
std::string unequip_line(uint32_t formId) { return "player.unequipitem " + hex_form_id(formId) + " 0 1"; }

std::array<int, 3> rgb_from_system_color(uint32_t raw) {
    const uint32_t c = raw >> 8;
    return {static_cast<int>((c >> 16) & 0xFF), static_cast<int>((c >> 8) & 0xFF), static_cast<int>(c & 0xFF)};
}

bool is_internal_map_marker(const char* name) {
    if (!name || !name[0]) return true;
    const unsigned char* s = reinterpret_cast<const unsigned char*>(name);
    size_t len = 0;
    while (s[len] != '\0') ++len;
    // FO3/TTW DC worldspace region grid markers: "DC01a".."DC99z" (4 or 5 chars).
    if (s[0] == 'D' && s[1] == 'C' && (len == 4 || len == 5) &&
        s[2] >= '0' && s[2] <= '9' && s[3] >= '0' && s[3] <= '9') {
        if (len == 4) return true;
        if ((s[4] >= 'a' && s[4] <= 'z') || (s[4] >= 'A' && s[4] <= 'Z')) return true;
    }
    return false;
}

}  // namespace ttwds::game
