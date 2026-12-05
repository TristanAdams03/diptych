#pragma once
// POD results of guarded engine reads, shared by readers.cpp and commands.cpp.
// Each read_* callback takes a pointer to its struct, is run through seh_call(), and touches
// only POD data, so a fault leaves the struct partially filled but never crashes.
#include <cstdint>

struct NVSEConsoleInterface;

namespace ttwds::game::engine {

struct WorldRead {
    bool ok = false;           // player and cell resolved
    bool interior = false;
    bool wsFromDoor = false;   // interior: worldspace taken from the last exterior door
    char worldspace[96] = {};  // EditorID
    char parentWorldspace[96] = {};
    char cell[160] = {};       // display name, else EditorID
    float pos[3] = {};
    float rotZ = 0.0f;
};
void read_world(void* ctx);  // WorldRead*; interiors leave worldspace empty
void read_door_worldspace(void* ctx);  // WorldRead*; low confidence, own fault bit

inline constexpr size_t kMaxMapMarkers = 96;

struct MapMarkerEntry {
    char name[96] = {};
    uint16_t type = 0;
    float x = 0.0f;
    float y = 0.0f;
    bool canTravel = false;
};

struct MapMarkersRead {
    bool ok = false;
    MapMarkerEntry markers[kMaxMapMarkers] = {};
    uint32_t count = 0;
};
void read_map_markers(void* ctx);  // MapMarkersRead*

struct RadioRead {
    bool ok = false;
    bool active = false;
    char name[96] = {};
    int32_t power = 0;
};
void read_radio(void* ctx);  // RadioRead*

// Lightweight 5Hz snapshot read (avoids full inventory list copy and sort on the main thread).
struct InvSummaryRead {
    bool ok = false;
    int32_t caps = 0;
    bool capsSeen = false;
    char equippedWeapon[96] = {};
    bool hasWeaponCond = false;
    float weaponCond = 0.0f;
    char weaponAmmo[96] = {};
    int32_t weaponAmmoCount = -1;
    int32_t weaponClip = -1;
};
void read_inv_summary(void* ctx);  // InvSummaryRead*

inline constexpr size_t kMaxInvItems = 48;

struct InvEntry {
    uint32_t formId = 0;
    char name[96] = {};
    int32_t count = 0;
    bool equipped = false;
    float dt = 0.0f;
    float condition = -1.0f;  // <0 when n/a
    int8_t hotkey = 0;        // 1..8 or 0
};

struct InventoryRead {
    bool ok = false;
    uint32_t entries = 0, weaponTotal = 0, armorTotal = 0, aidTotal = 0, ammoTotal = 0, miscTotal = 0;
    InvEntry weapons[kMaxInvItems] = {};
    uint32_t weaponCount = 0;
    InvEntry armor[kMaxInvItems] = {};
    uint32_t armorCount = 0;
    InvEntry aid[kMaxInvItems] = {};
    uint32_t aidCount = 0;
    InvEntry ammo[kMaxInvItems] = {};
    uint32_t ammoCount = 0;
    InvEntry misc[kMaxInvItems] = {};
    uint32_t miscCount = 0;
    int32_t caps = 0;
    bool capsSeen = false;
    char equippedWeapon[96] = {};
    uint32_t targetFormId = 0;  // optional lookup target
    bool targetFound = false;
    bool targetIsAid = false;
    bool targetIsArmor = false;
    bool targetEquipped = false;
    char targetName[96] = {};
};
void read_inventory(void* ctx);  // InventoryRead*

inline constexpr size_t kMaxPerks = 96;

struct CharStatEntry {
    const char* name = nullptr;
    float val = 0.0f;
    float base = 0.0f;
};

struct PerkEntry {
    char name[96] = {};
    uint8_t rank = 0;
    bool isTrait = false;
};

struct CharacterRead {
    bool ok = false;
    CharStatEntry special[7] = {};
    CharStatEntry skills[13] = {};
    PerkEntry perks[kMaxPerks] = {};
    uint32_t perkCount = 0;
};
void read_character(void* ctx);  // CharacterRead*

inline constexpr size_t kMaxReputations = 48;

struct ReputationEntry {
    char name[96] = {};
    float famePct = 0.0f;
    float infamyPct = 0.0f;
};

struct ReputationRead {
    bool ok = false;
    ReputationEntry entries[kMaxReputations] = {};
    uint32_t count = 0;
};
void read_reputations(void* ctx);  // ReputationRead*

inline constexpr size_t kMaxQuests = 64;
inline constexpr size_t kMaxQuestObjectives = 128;

struct ObjectiveEntry {
    uint32_t questFormId = 0;
    uint32_t objId = 0;
    char text[160] = {};
    bool completed = false;
};

struct QuestEntry {
    uint32_t formId = 0;
    char name[96] = {};
    bool running = false;
    bool completed = false;
    uint8_t stage = 0;
};

struct QuestsRead {
    bool ok = false;
    uint32_t activeQuestId = 0;
    QuestEntry quests[kMaxQuests] = {};
    uint32_t questCount = 0;
    ObjectiveEntry objectives[kMaxQuestObjectives] = {};
    uint32_t objectiveCount = 0;
};
void read_quests(void* ctx);  // QuestsRead*

struct ConsoleRun {
    NVSEConsoleInterface* console = nullptr;
    const char* line = nullptr;
    bool used2 = false;   // RunScriptLine2 (console kVersion >= 3) vs RunScriptLine
    bool result = false;
};
void run_console_line(void* ctx);  // ConsoleRun*

}  // namespace ttwds::game::engine
