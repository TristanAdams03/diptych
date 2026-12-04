// Spike commands. Both run on the main thread from the MainGameLoop pump. Equip goes through
// the xNVSE console interface (X PluginAPI.h:96-110), never through engine calls or writes.
// Citation keys (X/J/NVWM) as in readers.cpp.
#include <nlohmann/json.hpp>

#include <algorithm>
#include <cctype>
#include <cstring>

#include "game/engine.h"
#include "game/format.h"
#include "game/log.h"
#include "game/readers.h"
#include "game/seh.h"

#include "nvse/GameBSExtraData.h"
#include "nvse/GameExtraData.h"
#include "nvse/GameForms.h"
#include "nvse/GameObjects.h"
#include "nvse/GameRTTI.h"
#include "nvse/PluginAPI.h"

namespace ttwds::game {

namespace engine {

namespace {
constexpr UInt32 kCapsFormId = 0x0000000F;

bool entry_worn(ExtraContainerChanges::EntryData* e) {
    if (!e || !e->extendData) return false;
    uint32_t m = 0;
    for (auto x = e->extendData->Begin(); !x.End() && m < 4096; ++x, ++m) {
        ExtraDataList* xl = x.Get();
        if (xl && (xl->HasType(kExtraData_Worn) || xl->HasType(kExtraData_WornLeft))) return true;
    }
    return false;
}
}  // namespace

// Inventory walk, read-only:
// - container changes via extraDataList.GetByType(kExtraData_ContainerChanges)
//   (X GameBSExtraData.h:30-33; X GameExtraData.h:166). Not ExtraContainerChanges::GetForRef,
//   which creates and attaches one when missing (X GameExtraData.cpp:517-525): a write.
// - EntryData{extendData, countDelta, type} (X GameExtraData.h:333-337); true count =
//   base container count + countDelta (J functions_jip/jip_fn_inventory.h:261-280;
//   X GameForms.cpp:924 TESContainer::GetCountForForm).
// - equipped = any stack carries kExtraData_Worn/WornLeft (X GameExtraData.h:167-168).
// - skip non-playable weapons (X GameForms.h:2902, weaponFlags1 0x80) and nameless forms.
void read_inventory(void* ctx) {
    auto* r = static_cast<InventoryRead*>(ctx);
    PlayerCharacter* p = g_thePlayer ? *g_thePlayer : nullptr;
    if (!p || !p->extraDataList.HasType(kExtraData_ContainerChanges)) return;
    auto* xc = static_cast<ExtraContainerChanges*>(p->extraDataList.GetByType(kExtraData_ContainerChanges));
    ExtraContainerChanges::EntryDataList* list = xc ? xc->GetEntryDataList() : nullptr;
    if (!list) return;
    TESContainer* base = p->baseForm ? DYNAMIC_CAST(p->baseForm, TESForm, TESContainer) : nullptr;
    r->ok = true;

    uint32_t n = 0;
    for (auto it = list->Begin(); !it.End() && n < 4096; ++it, ++n) {
        ExtraContainerChanges::EntryData* e = it.Get();
        ++r->entries;
        if (!e || !e->type) continue;
        const SInt32 count = e->countDelta + (base ? base->GetCountForForm(e->type) : 0);
        if (count <= 0) continue;

        if (e->type->refID == kCapsFormId) {
            r->caps = count;
            r->capsSeen = true;
            continue;
        }
        const UInt8 tid = e->type->typeID;
        const bool isWeap = tid == kFormType_TESObjectWEAP;
        const bool isAid = tid == kFormType_AlchemyItem;
        if (!isWeap && !isAid) continue;
        if (isWeap && static_cast<TESObjectWEAP*>(e->type)->IsNonPlayable()) continue;

        char nameBuf[96] = {};
        if (!seh_copy_cstr(e->type->GetTheName(), nameBuf, sizeof nameBuf) || !nameBuf[0]) continue;
        const bool worn = isWeap && entry_worn(e);
        if (worn && !r->equippedWeapon[0]) std::memcpy(r->equippedWeapon, nameBuf, sizeof r->equippedWeapon);

        if (r->targetFormId && e->type->refID == r->targetFormId) {
            r->targetFound = true;
            r->targetIsAid = isAid;
            std::memcpy(r->targetName, nameBuf, sizeof r->targetName);
        }

        auto append = [&](InvEntry* dst, uint32_t& len, uint32_t& total) {
            ++total;
            if (len >= kMaxInvItems) return;
            InvEntry& dstEntry = dst[len++];
            dstEntry.formId = e->type->refID;
            std::memcpy(dstEntry.name, nameBuf, sizeof dstEntry.name);
            dstEntry.count = count;
            dstEntry.equipped = worn;
        };
        if (isWeap) append(r->weapons, r->weaponCount, r->weaponTotal);
        else append(r->aid, r->aidCount, r->aidTotal);
    }
}

// X PluginAPI.h:96-110: RunScriptLine2(buf, callingRefr, suppressConsoleOutput) since
// console kVersion 3; RunScriptLine(buf, object) before. Both return success.
void run_console_line(void* ctx) {
    auto* r = static_cast<ConsoleRun*>(ctx);
    NVSEConsoleInterface* ci = r->console;
    if (!ci || !r->line) return;
    if (ci->version >= 3 && ci->RunScriptLine2) {
        r->used2 = true;
        r->result = ci->RunScriptLine2(r->line, nullptr, true);
    } else if (ci->RunScriptLine) {
        r->result = ci->RunScriptLine(r->line, nullptr);
    }
}

}  // namespace engine

namespace {
proto::CommandResult fail(const char* error) {
    proto::CommandResult r;
    r.error = error;
    return r;
}

bool ci_less(const char* a, const char* b) {
    while (*a && *b) {
        const unsigned char ca = static_cast<unsigned char>(std::tolower(static_cast<unsigned char>(*a)));
        const unsigned char cb = static_cast<unsigned char>(std::tolower(static_cast<unsigned char>(*b)));
        if (ca != cb) return ca < cb;
        ++a;
        ++b;
    }
    return static_cast<unsigned char>(*a) < static_cast<unsigned char>(*b);
}
}  // namespace

proto::CommandResult NvseGame::runEquipConsole(uint32_t formId, const char* name, const char* kind, bool includeKind) {
    if (disabled_ & kConsole) return fail("console disabled after fault");
    const std::string line = equip_line(formId);
    engine::ConsoleRun run;
    run.console = console_;
    run.line = line.c_str();
    if (!guarded(kConsole, "console", engine::run_console_line, &run)) {
        log_.info("equip: console faulted on '%s'; console commands disabled", line.c_str());
        return fail("console command faulted");
    }
    log_.info("equip: '%s' (%s) via %s -> %s", line.c_str(), name, run.used2 ? "RunScriptLine2" : "RunScriptLine",
              run.result ? "ok" : "failed");
    if (!run.result) return fail("console command failed");

    proto::CommandResult r;
    r.ok = true;
    r.data = nlohmann::json{{"formId", hex_form_id(formId)}, {"name", std::string(name)}};
    if (includeKind && kind) r.data["kind"] = kind;
    return r;
}

proto::CommandResult NvseGame::equipFirstWeapon() {
    if (!onMainThread()) return fail("not on main thread");
    if (!console_) return fail("console interface unavailable");

    engine::InventoryRead inv;
    if (!guarded(kInventory, "inventory", engine::read_inventory, &inv))
        return fail("inventory read failed");
    log_.debug("inventory: %u entries, %u weapons", inv.entries, inv.weaponTotal);
    for (uint32_t i = 0; i < inv.weaponCount; ++i) {
        if (!inv.weapons[i].equipped)
            return runEquipConsole(inv.weapons[i].formId, inv.weapons[i].name, "weapon", false);
    }
    return fail("no unequipped weapon");
}

proto::CommandResult NvseGame::getInventory() {
    if (!onMainThread()) return fail("not on main thread");
    engine::InventoryRead inv;
    if (!guarded(kInventory, "inventory", engine::read_inventory, &inv))
        return fail("inventory read failed");

    std::vector<const engine::InvEntry*> weapons, aid;
    for (uint32_t i = 0; i < inv.weaponCount; ++i) weapons.push_back(&inv.weapons[i]);
    for (uint32_t i = 0; i < inv.aidCount; ++i) aid.push_back(&inv.aid[i]);
    std::sort(weapons.begin(), weapons.end(), [](const auto* a, const auto* b) {
        if (a->equipped != b->equipped) return a->equipped > b->equipped;
        return ci_less(a->name, b->name);
    });
    std::sort(aid.begin(), aid.end(), [](const auto* a, const auto* b) { return ci_less(a->name, b->name); });

    nlohmann::json wArr = nlohmann::json::array();
    for (const auto* e : weapons) {
        wArr.push_back({{"formId", hex_form_id(e->formId)},
                        {"name", std::string(e->name)},
                        {"equipped", e->equipped},
                        {"count", e->count}});
    }
    nlohmann::json aArr = nlohmann::json::array();
    for (const auto* e : aid) {
        aArr.push_back({{"formId", hex_form_id(e->formId)},
                        {"name", std::string(e->name)},
                        {"count", e->count}});
    }
    proto::CommandResult r;
    r.ok = true;
    r.data = nlohmann::json{{"weapons", std::move(wArr)}, {"aid", std::move(aArr)}, {"caps", inv.caps}};
    return r;
}

proto::CommandResult NvseGame::equipItem(const std::string& formIdHex) {
    if (!onMainThread()) return fail("not on main thread");
    if (!console_) return fail("console interface unavailable");
    uint32_t formId = 0;
    if (!parse_form_id(formIdHex, formId)) return fail("bad command");

    engine::InventoryRead inv;
    inv.targetFormId = formId;
    if (!guarded(kInventory, "inventory", engine::read_inventory, &inv))
        return fail("inventory read failed");
    if (!inv.targetFound) return fail("item not in inventory");
    return runEquipConsole(formId, inv.targetName, inv.targetIsAid ? "aid" : "weapon", true);
}

proto::CommandResult NvseGame::dumpWorld() {
    if (!onMainThread()) return fail("not on main thread");
    engine::WorldRead w;
    if (!guarded(kWorld, "world", engine::read_world, &w) || !w.ok) return fail("world read failed");
    resolveInteriorWorldspace(w);  // own fault bit: a fault there keeps this command working

    auto str = [](const char* s) { return s[0] ? nlohmann::json(std::string(s)) : nlohmann::json(nullptr); };
    proto::CommandResult r;
    r.ok = true;
    r.data = nlohmann::json{{"worldspace", str(w.worldspace)},
                            {"parentWorldspace", str(w.parentWorldspace)},
                            {"cell", str(w.cell)},
                            {"interior", w.interior},
                            {"pos", nlohmann::json::array({w.pos[0], w.pos[1], w.pos[2]})}};
    log_.info("dumpWorld: %s", r.data.dump(-1, ' ', false, nlohmann::json::error_handler_t::replace).c_str());
    return r;
}

}  // namespace ttwds::game
