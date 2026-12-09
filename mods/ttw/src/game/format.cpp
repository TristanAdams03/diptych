#include "game/format.h"
#include <cstdio>
#include <string_view>

namespace ttwds::game {

namespace {

char lower_ascii(char c) { return (c >= 'A' && c <= 'Z') ? static_cast<char>(c - 'A' + 'a') : c; }
bool is_sep(char c) { return c == '\\' || c == '/'; }
bool is_space(char c) { return c == ' ' || c == '\t' || c == '\r' || c == '\n'; }

bool equals_ci(std::string_view a, std::string_view b) {
    if (a.size() != b.size()) return false;
    for (size_t i = 0; i < a.size(); ++i)
        if (lower_ascii(a[i]) != lower_ascii(b[i])) return false;
    return true;
}

std::string_view trim(std::string_view s) {
    while (!s.empty() && is_space(s.front())) s.remove_prefix(1);
    while (!s.empty() && is_space(s.back())) s.remove_suffix(1);
    return s;
}

// One physical line of an INI text: [start, end) excludes the EOL; next is the following line.
struct IniLine {
    size_t start = 0, end = 0, next = 0;
};

bool next_line(const std::string& text, size_t pos, IniLine& l) {
    if (pos >= text.size()) return false;
    size_t nl = text.find('\n', pos);
    l.start = pos;
    l.next = nl == std::string::npos ? text.size() : nl + 1;
    l.end = nl == std::string::npos ? text.size() : nl;
    if (l.end > l.start && text[l.end - 1] == '\r') --l.end;
    return true;
}

// Section name of a "[name]" line, or false.
bool section_of(std::string_view line, std::string_view& name) {
    if (line.substr(0, 3) == "\xEF\xBB\xBF") line.remove_prefix(3);  // UTF-8 BOM on line 1
    line = trim(line);
    if (line.size() < 2 || line.front() != '[') return false;
    const size_t close = line.find(']');
    if (close == std::string_view::npos) return false;
    name = trim(line.substr(1, close - 1));
    return true;
}

bool is_key_line(std::string_view line, std::string_view key) {
    line = trim(line);
    if (line.empty() || line.front() == ';' || line.front() == '#') return false;
    const size_t eq = line.find('=');
    return eq != std::string_view::npos && equals_ci(trim(line.substr(0, eq)), key);
}

}  // namespace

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
std::string set_active_quest_line(uint32_t formId) { return "SetActiveQuest " + hex_form_id(formId); }

const char* set_active_quest_error(const QuestTarget& q) {
    if (!q.found) return "quest not found";
    if (!q.isQuest) return "not a quest";
    if (q.completed) return "quest completed";
    if (!q.running) return "quest not running";
    return nullptr;
}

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

std::string game_root_from_plugin_path(const std::string& dllPath) {
    static constexpr const char* kTail[] = {"Plugins", "NVSE", "Data"};
    size_t end = dllPath.find_last_of("\\/");  // drop the file name
    if (end == std::string::npos || end + 1 >= dllPath.size()) return {};
    for (const char* want : kTail) {
        if (end == 0) return {};
        const size_t sep = dllPath.find_last_of("\\/", end - 1);
        if (sep == std::string::npos) return {};
        if (!equals_ci(std::string_view(dllPath).substr(sep + 1, end - sep - 1), want)) return {};
        end = sep;
    }
    std::string root = dllPath.substr(0, end);
    while (!root.empty() && is_sep(root.back())) root.pop_back();
    return root;
}

std::string installed_path_value(const std::string& root) {
    std::string v = root;
    while (!v.empty() && is_sep(v.back())) v.pop_back();
    if (v.empty()) return {};
    v.push_back('\\');
    return v;
}

bool same_path_ci(const std::string& a, const std::string& b) {
    if (a.size() != b.size()) return false;
    for (size_t i = 0; i < a.size(); ++i) {
        const char x = is_sep(a[i]) ? '\\' : lower_ascii(a[i]);
        const char y = is_sep(b[i]) ? '\\' : lower_ascii(b[i]);
        if (x != y) return false;
    }
    return true;
}

std::string ini_find_line(const std::string& text, const char* section, const char* key) {
    bool in = false;
    IniLine l;
    for (size_t pos = 0; next_line(text, pos, l); pos = l.next) {
        const std::string_view line(text.data() + l.start, l.end - l.start);
        std::string_view name;
        if (section_of(line, name)) {
            in = equals_ci(name, section);
            continue;
        }
        if (in && is_key_line(line, key)) return std::string(line);
    }
    return {};
}

std::string ini_set_line(const std::string& text, const char* section, const char* key, const std::string& line) {
    const char* eol = (text.find('\n') != std::string::npos && text.find("\r\n") == std::string::npos) ? "\n" : "\r\n";
    bool in = false;
    size_t headerNext = std::string::npos;  // where a missing key goes (line after the first header)
    bool headerHasEol = true;
    IniLine l;
    for (size_t pos = 0; next_line(text, pos, l); pos = l.next) {
        const std::string_view cur(text.data() + l.start, l.end - l.start);
        std::string_view name;
        if (section_of(cur, name)) {
            in = equals_ci(name, section);
            if (in && headerNext == std::string::npos) {
                headerNext = l.next;
                headerHasEol = l.next > l.end;
            }
            continue;
        }
        if (in && is_key_line(cur, key)) return text.substr(0, l.start) + line + text.substr(l.end);
    }
    if (headerNext != std::string::npos) {
        if (!headerHasEol) return text + eol + line + eol;
        return text.substr(0, headerNext) + line + eol + text.substr(headerNext);
    }
    std::string out = text;
    if (!out.empty() && out.back() != '\n') out += eol;
    out += "[";
    out += section;
    out += "]";
    out += eol;
    out += line;
    out += eol;
    return out;
}

std::string content_stamp(const std::string& data) {
    uint64_t h = 14695981039346656037ull;
    for (unsigned char c : data) {
        h ^= c;
        h *= 1099511628211ull;
    }
    char b[24];
    std::snprintf(b, sizeof b, "%016llx", static_cast<unsigned long long>(h));
    return b;
}

}  // namespace ttwds::game
