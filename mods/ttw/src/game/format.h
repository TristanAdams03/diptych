#pragma once
// Pure formatting / path / INI helpers for the xNVSE layer (portable, unit-tested).
#include <array>
#include <cstdint>
#include <string>

namespace ttwds::game {

// NVSEInterface::nvseVersion is MAKE_NEW_VEGAS_VERSION(major, minor, beta)
// = major<<24 | minor<<16 | beta<<4 (xNVSE nvse_version.h:13-14). -> "6.4.9"
std::string xnvse_version_string(uint32_t packed);
// "0001A6B9": 8 uppercase hex digits.
std::string hex_form_id(uint32_t formId);
// Parses 1..8 hex digits into a non-zero FormID.
bool parse_form_id(const std::string& hex, uint32_t& out);
// Console line for EquipItem / UnequipItem: NoUnequip 0, HideMessage 1.
std::string equip_line(uint32_t formId);
std::string unequip_line(uint32_t formId);
// Console line that makes a quest the active (tracked) one: "SetActiveQuest 0001A2B3".
// Going through the console lets the game refresh the compass, map markers and HUD itself.
std::string set_active_quest_line(uint32_t formId);
// What LookupFormByID found for spike.setActiveQuest. `running` / `completed` are TESQuest
// flags bit 0 / bit 1, the same bits read_quests reports as active / completed.
struct QuestTarget {
    bool found = false;    // LookupFormByID returned a form
    bool isQuest = false;  // ... and it is a TESQuest
    bool running = false;
    bool completed = false;
};
// nullptr when the quest can be made active, else the client-facing error
// ("quest not found", "not a quest", "quest not running", "quest completed").
const char* set_active_quest_error(const QuestTarget& q);
// SystemColorManager::GetColor returns 0xRRGGBBxx; JG GetSystemColor shifts >> 8
// (JG functions/fn_ui.cpp:193). -> {r, g, b}
std::array<int, 3> rgb_from_system_color(uint32_t raw);
// Bethesda/TTW Capital Wasteland leaves internal region-grid markers ("DC01a".."DC25a")
// marked Visible in Wasteland's persistent cell; skip them in player-facing marker lists.
bool is_internal_map_marker(const char* name);

// ---- Container doctor (see game/doctor.h) ----
// Game root from this DLL's path, which must be <root>\Data\NVSE\Plugins\<file>
// (case-insensitive, '\' or '/'). "A:\Data\NVSE\Plugins\x.dll" -> "A:". Empty if not.
std::string game_root_from_plugin_path(const std::string& dllPath);
// Registry "Installed Path" for a game root: the root plus exactly one trailing backslash.
std::string installed_path_value(const std::string& root);
// Same path ignoring ASCII case and '\' vs '/' (a trailing separator still counts).
bool same_path_ci(const std::string& a, const std::string& b);
// Raw first line (no EOL) holding `key` (key=value) inside [section]; empty if absent.
// Section and key are case-insensitive; ';' / '#' comment lines are skipped.
std::string ini_find_line(const std::string& text, const char* section, const char* key);
// `text` with the first `key` line of [section] replaced by `line`. A missing key is inserted
// right after the section header; a missing section is appended. Everything else is kept
// byte for byte, and new line breaks follow the file's own style (CRLF unless it is LF only).
std::string ini_set_line(const std::string& text, const char* section, const char* key, const std::string& line);
// 64-bit FNV-1a, as 16 lowercase hex digits (change stamp of a staged file).
std::string content_stamp(const std::string& data);

}  // namespace ttwds::game
