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
};
void read_world(void* ctx);  // WorldRead*; interiors leave worldspace empty
void read_door_worldspace(void* ctx);  // WorldRead*; low confidence, own fault bit

inline constexpr size_t kMaxInvItems = 48;

struct InvEntry {
    uint32_t formId = 0;
    char name[96] = {};
    int32_t count = 0;
    bool equipped = false;
};

struct InventoryRead {
    bool ok = false;
    uint32_t entries = 0, weaponTotal = 0, aidTotal = 0;
    InvEntry weapons[kMaxInvItems] = {};
    uint32_t weaponCount = 0;
    InvEntry aid[kMaxInvItems] = {};
    uint32_t aidCount = 0;
    int32_t caps = 0;
    bool capsSeen = false;
    char equippedWeapon[96] = {};
    uint32_t targetFormId = 0;  // optional lookup target
    bool targetFound = false;
    bool targetIsAid = false;
    char targetName[96] = {};
};
void read_inventory(void* ctx);  // InventoryRead*

struct ConsoleRun {
    NVSEConsoleInterface* console = nullptr;
    const char* line = nullptr;
    bool used2 = false;   // RunScriptLine2 (console kVersion >= 3) vs RunScriptLine
    bool result = false;
};
void run_console_line(void* ctx);  // ConsoleRun*

}  // namespace ttwds::game::engine
