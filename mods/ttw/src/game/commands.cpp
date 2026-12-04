// Spike commands and read-only telemetry readers on the main thread from MainGameLoop.
// Equip / action commands go through xNVSE console RunScriptLine2 (X PluginAPI.h:96-110).
#include <nlohmann/json.hpp>

#include <algorithm>
#include <cctype>
#include <cmath>
#include <cstring>
#include <unordered_map>

#include "game/engine.h"
#include "game/format.h"
#include "game/log.h"
#include "game/readers.h"
#include "game/seh.h"

#include "nvse/GameAPI.h"
#include "nvse/GameBSExtraData.h"
#include "nvse/GameData.h"
#include "nvse/GameExtraData.h"
#include "nvse/GameForms.h"
#include "nvse/GameObjects.h"
#include "nvse/GameRTTI.h"
#include "nvse/PluginAPI.h"

namespace ttwds::game {

namespace engine {

namespace {
constexpr UInt32 kCapsFormId = 0x0000000F;

bool is_type(const TESForm* f, UInt8 type) { return f && f->typeID == type; }

bool entry_worn(ExtraContainerChanges::EntryData* e) {
    if (!e || !e->extendData) return false;
    uint32_t m = 0;
    for (auto x = e->extendData->Begin(); !x.End() && m < 4096; ++x, ++m) {
        ExtraDataList* xl = x.Get();
        if (xl && (xl->HasType(kExtraData_Worn) || xl->HasType(kExtraData_WornLeft))) return true;
    }
    return false;
}

SInt32 entry_count(ExtraContainerChanges::EntryData* e, TESContainer* base) {
    return e->countDelta + (base ? base->GetCountForForm(e->type) : 0);
}
}  // namespace

// Lightweight 5Hz snapshot path: reads caps and currently equipped weapon only.
void read_inv_summary(void* ctx) {
    auto* r = static_cast<InvSummaryRead*>(ctx);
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
        if (!e || !e->type) continue;
        if (e->type->refID == kCapsFormId) {
            const SInt32 count = entry_count(e, base);
            if (count > 0) {
                r->caps = count;
                r->capsSeen = true;
            }
            if (r->equippedWeapon[0]) break;
            continue;
        }
        if (r->equippedWeapon[0]) continue;
        if (e->type->typeID != kFormType_TESObjectWEAP) continue;
        if (static_cast<TESObjectWEAP*>(e->type)->IsNonPlayable()) continue;
        if (!entry_worn(e)) continue;
        if (entry_count(e, base) <= 0) continue;
        seh_copy_cstr(e->type->GetTheName(), r->equippedWeapon, sizeof r->equippedWeapon);
        if (r->capsSeen) break;
    }
}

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
        const SInt32 count = entry_count(e, base);
        if (count <= 0) continue;

        if (e->type->refID == kCapsFormId) {
            r->caps = count;
            r->capsSeen = true;
            continue;
        }
        const UInt8 tid = e->type->typeID;
        const bool isWeap = tid == kFormType_TESObjectWEAP;
        const bool isArmor = tid == kFormType_TESObjectARMO;
        const bool isAid = tid == kFormType_AlchemyItem;
        const bool isAmmo = tid == kFormType_TESAmmo;
        const bool isMisc = tid == kFormType_TESObjectMISC;
        if (!isWeap && !isArmor && !isAid && !isAmmo && !isMisc) continue;
        if (isWeap && static_cast<TESObjectWEAP*>(e->type)->IsNonPlayable()) continue;
        if (isArmor && static_cast<TESObjectARMO*>(e->type)->bipedModel.IsNonPlayable()) continue;
        if (isAmmo && static_cast<TESAmmo*>(e->type)->IsNonPlayable()) continue;

        char nameBuf[96] = {};
        if (!seh_copy_cstr(e->type->GetTheName(), nameBuf, sizeof nameBuf) || !nameBuf[0]) continue;
        const bool worn = (isWeap || isArmor) && entry_worn(e);
        if (isWeap && worn && !r->equippedWeapon[0])
            std::memcpy(r->equippedWeapon, nameBuf, sizeof r->equippedWeapon);

        if (r->targetFormId && e->type->refID == r->targetFormId && (isWeap || isArmor || isAid)) {
            r->targetFound = true;
            r->targetIsAid = isAid;
            r->targetIsArmor = isArmor;
            r->targetEquipped = worn;
            std::memcpy(r->targetName, nameBuf, sizeof r->targetName);
        }

        const float dtVal = isArmor ? static_cast<TESObjectARMO*>(e->type)->damageThreshold : 0.0f;
        auto append = [&](InvEntry* dst, uint32_t& len, uint32_t& total) {
            ++total;
            if (len >= kMaxInvItems) return;
            InvEntry& dstEntry = dst[len++];
            dstEntry.formId = e->type->refID;
            std::memcpy(dstEntry.name, nameBuf, sizeof dstEntry.name);
            dstEntry.count = count;
            dstEntry.equipped = worn;
            dstEntry.dt = std::isfinite(dtVal) && dtVal >= 0.0f ? dtVal : 0.0f;
        };
        if (isWeap) append(r->weapons, r->weaponCount, r->weaponTotal);
        else if (isArmor) append(r->armor, r->armorCount, r->armorTotal);
        else if (isAid) append(r->aid, r->aidCount, r->aidTotal);
        else if (isAmmo) append(r->ammo, r->ammoCount, r->ammoTotal);
        else append(r->misc, r->miscCount, r->miscTotal);
    }
}

void read_character(void* ctx) {
    auto* r = static_cast<CharacterRead*>(ctx);
    PlayerCharacter* p = g_thePlayer ? *g_thePlayer : nullptr;
    if (!p) return;

    struct AvDef {
        UInt32 code;
        const char* label;
    };
    static constexpr AvDef kSpecialDefs[7] = {
        {eActorVal_Strength, "Strength"},         {eActorVal_Perception, "Perception"},
        {eActorVal_Endurance, "Endurance"},       {eActorVal_Charisma, "Charisma"},
        {eActorVal_Intelligence, "Intelligence"}, {eActorVal_Agility, "Agility"},
        {eActorVal_Luck, "Luck"},
    };
    static constexpr AvDef kSkillDefs[13] = {
        {eActorVal_Barter, "Barter"},             {eActorVal_EnergyWeapons, "Energy Weapons"},
        {eActorVal_Explosives, "Explosives"},     {eActorVal_Guns, "Guns"},
        {eActorVal_Lockpick, "Lockpick"},         {eActorVal_Medicine, "Medicine"},
        {eActorVal_MeleeWeapons, "Melee Weapons"},{eActorVal_Repair, "Repair"},
        {eActorVal_Science, "Science"},           {eActorVal_Sneak, "Sneak"},
        {eActorVal_Speech, "Speech"},             {eActorVal_Survival, "Survival"},
        {eActorVal_Unarmed, "Unarmed"},
    };
    for (size_t i = 0; i < 7; ++i) {
        r->special[i].name = kSpecialDefs[i].label;
        r->special[i].val = p->avOwner.Fn_03(kSpecialDefs[i].code);
        r->special[i].base = p->avOwner.Fn_08(kSpecialDefs[i].code);
    }
    for (size_t i = 0; i < 13; ++i) {
        r->skills[i].name = kSkillDefs[i].label;
        r->skills[i].val = p->avOwner.Fn_03(kSkillDefs[i].code);
        r->skills[i].base = p->avOwner.Fn_08(kSkillDefs[i].code);
    }
    if (DataHandler* dh = DataHandler::Get()) {
        uint32_t n = 0;
        for (auto it = dh->perkList.Begin(); !it.End() && n < 8192; ++it, ++n) {
            BGSPerk* perk = it.Get();
            if (!is_type(perk, kFormType_BGSPerk) || perk->data.isHidden) continue;
            const UInt8 rank = p->GetPerkRank(perk, false);
            if (rank == 0) continue;
            char pName[96] = {};
            if (!seh_copy_cstr(perk->fullName.name.m_data, pName, sizeof pName) || !pName[0]) continue;
            if (r->perkCount < kMaxPerks) {
                PerkEntry& pe = r->perks[r->perkCount++];
                std::memcpy(pe.name, pName, sizeof pe.name);
                pe.rank = rank;
                pe.isTrait = perk->data.isTrait != 0;
            }
        }
    }
    r->ok = true;
}

void read_quests(void* ctx) {
    auto* r = static_cast<QuestsRead*>(ctx);
    PlayerCharacter* p = g_thePlayer ? *g_thePlayer : nullptr;
    if (!p) return;

    if (is_type(p->quest, kFormType_TESQuest)) r->activeQuestId = p->quest->refID;

    uint32_t on = 0;
    for (auto it = p->questObjectiveList.Begin(); !it.End() && on < 4096; ++it, ++on) {
        BGSQuestObjective* obj = it.Get();
        if (!obj || !is_type(obj->quest, kFormType_TESQuest)) continue;
        const UInt32 mask = BGSQuestObjective::eQObjStatus_displayed | BGSQuestObjective::eQObjStatus_completed;
        if ((obj->status & mask) == 0) continue;
        char txt[160] = {};
        if (!seh_copy_cstr(obj->displayText.m_data, txt, sizeof txt) || !txt[0]) continue;
        if (r->objectiveCount < kMaxQuestObjectives) {
            ObjectiveEntry& oe = r->objectives[r->objectiveCount++];
            oe.questFormId = obj->quest->refID;
            oe.objId = obj->objectiveId;
            std::memcpy(oe.text, txt, sizeof oe.text);
            oe.completed = (obj->status & BGSQuestObjective::eQObjStatus_completed) != 0;
        }
    }

    auto hasObj = [&](uint32_t qid) {
        for (uint32_t i = 0; i < r->objectiveCount; ++i)
            if (r->objectives[i].questFormId == qid) return true;
        return false;
    };

    if (DataHandler* dh = DataHandler::Get()) {
        uint32_t qn = 0;
        for (auto it = dh->questList.Begin(); !it.End() && qn < 8192; ++it, ++qn) {
            TESQuest* q = it.Get();
            if (!is_type(q, kFormType_TESQuest)) continue;
            // Background dialogue/DLC controller quests also keep bit 0 set without objectives; filter
            // to the active tracked quest and quests that have surfaced objectives for the player.
            if (q->refID != r->activeQuestId && !hasObj(q->refID)) continue;
            const bool running = (q->flags & 1) != 0;
            const bool done = (q->flags & 2) != 0;
            char qName[96] = {};
            if (!seh_copy_cstr(q->fullName.name.m_data, qName, sizeof qName) || !qName[0]) continue;
            if (r->questCount < kMaxQuests) {
                QuestEntry& qe = r->quests[r->questCount++];
                qe.formId = q->refID;
                std::memcpy(qe.name, qName, sizeof qe.name);
                qe.running = running;
                qe.completed = done;
                qe.stage = q->currentStage;
            }
        }
    }
    r->ok = true;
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

proto::CommandResult NvseGame::runEquipConsole(uint32_t formId, const char* name, const char* kind,
                                               bool includeKind, bool unequip, bool includeEquipped) {
    if (disabled_ & kConsole) return fail("console disabled after fault");
    const std::string line = unequip ? unequip_line(formId) : equip_line(formId);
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
    if (includeEquipped) r.data["equipped"] = !unequip;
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
            return runEquipConsole(inv.weapons[i].formId, inv.weapons[i].name, "weapon", false, false, false);
    }
    return fail("no unequipped weapon");
}

proto::CommandResult NvseGame::getInventory() {
    if (!onMainThread()) return fail("not on main thread");
    engine::InventoryRead inv;
    if (!guarded(kInventory, "inventory", engine::read_inventory, &inv))
        return fail("inventory read failed");

    auto sortEquip = [](const engine::InvEntry* items, uint32_t count) {
        std::vector<const engine::InvEntry*> out;
        out.reserve(count);
        for (uint32_t i = 0; i < count; ++i) out.push_back(&items[i]);
        std::sort(out.begin(), out.end(), [](const auto* a, const auto* b) {
            if (a->equipped != b->equipped) return a->equipped > b->equipped;
            return ci_less(a->name, b->name);
        });
        return out;
    };
    auto sortName = [](const engine::InvEntry* items, uint32_t count) {
        std::vector<const engine::InvEntry*> out;
        out.reserve(count);
        for (uint32_t i = 0; i < count; ++i) out.push_back(&items[i]);
        std::sort(out.begin(), out.end(), [](const auto* a, const auto* b) { return ci_less(a->name, b->name); });
        return out;
    };

    nlohmann::json wArr = nlohmann::json::array();
    for (const auto* e : sortEquip(inv.weapons, inv.weaponCount))
        wArr.push_back({{"formId", hex_form_id(e->formId)}, {"name", std::string(e->name)},
                        {"equipped", e->equipped}, {"count", e->count}});
    nlohmann::json arArr = nlohmann::json::array();
    for (const auto* e : sortEquip(inv.armor, inv.armorCount))
        arArr.push_back({{"formId", hex_form_id(e->formId)}, {"name", std::string(e->name)},
                         {"equipped", e->equipped}, {"count", e->count}, {"dt", e->dt}});
    nlohmann::json aArr = nlohmann::json::array();
    for (const auto* e : sortName(inv.aid, inv.aidCount))
        aArr.push_back({{"formId", hex_form_id(e->formId)}, {"name", std::string(e->name)}, {"count", e->count}});
    nlohmann::json amArr = nlohmann::json::array();
    for (const auto* e : sortName(inv.ammo, inv.ammoCount))
        amArr.push_back({{"formId", hex_form_id(e->formId)}, {"name", std::string(e->name)}, {"count", e->count}});
    nlohmann::json mArr = nlohmann::json::array();
    for (const auto* e : sortName(inv.misc, inv.miscCount))
        mArr.push_back({{"formId", hex_form_id(e->formId)}, {"name", std::string(e->name)}, {"count", e->count}});

    proto::CommandResult r;
    r.ok = true;
    r.data = nlohmann::json{{"weapons", std::move(wArr)}, {"armor", std::move(arArr)},
                            {"aid", std::move(aArr)},    {"ammo", std::move(amArr)},
                            {"misc", std::move(mArr)},   {"caps", inv.caps}};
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
    if (inv.targetIsAid)
        return runEquipConsole(formId, inv.targetName, "aid", true, false, false);
    if (inv.targetIsArmor)
        return runEquipConsole(formId, inv.targetName, "armor", true, inv.targetEquipped, true);
    return runEquipConsole(formId, inv.targetName, "weapon", true, false, true);
}

proto::CommandResult NvseGame::getCharacter() {
    if (!onMainThread()) return fail("not on main thread");
    engine::CharacterRead ch;
    if (!guarded(kChar, "character", engine::read_character, &ch) || !ch.ok)
        return fail("character read failed");

    auto arrOfStats = [](const engine::CharStatEntry* xs, size_t n) {
        nlohmann::json out = nlohmann::json::array();
        for (size_t i = 0; i < n; ++i) {
            const int v = std::isfinite(xs[i].val) ? static_cast<int>(std::lround(xs[i].val)) : 0;
            const int b = std::isfinite(xs[i].base) ? static_cast<int>(std::lround(xs[i].base)) : v;
            out.push_back({{"name", xs[i].name}, {"val", v}, {"base", b}});
        }
        return out;
    };
    std::vector<const engine::PerkEntry*> perks;
    perks.reserve(ch.perkCount);
    for (uint32_t i = 0; i < ch.perkCount; ++i) perks.push_back(&ch.perks[i]);
    std::sort(perks.begin(), perks.end(), [](const auto* a, const auto* b) {
        if (a->isTrait != b->isTrait) return a->isTrait < b->isTrait;
        return ci_less(a->name, b->name);
    });
    nlohmann::json pArr = nlohmann::json::array();
    for (const auto* pe : perks) {
        pArr.push_back({{"name", std::string(pe->name)},
                        {"rank", static_cast<int>(pe->rank)},
                        {"trait", pe->isTrait}});
    }

    proto::CommandResult r;
    r.ok = true;
    r.data = nlohmann::json{{"special", arrOfStats(ch.special, 7)},
                            {"skills", arrOfStats(ch.skills, 13)},
                            {"perks", std::move(pArr)}};
    return r;
}

proto::CommandResult NvseGame::getQuests() {
    if (!onMainThread()) return fail("not on main thread");
    engine::QuestsRead qr;
    if (!guarded(kQuests, "quests", engine::read_quests, &qr) || !qr.ok)
        return fail("quest read failed");

    std::unordered_map<uint32_t, std::vector<const engine::ObjectiveEntry*>> byQuest;
    for (uint32_t i = 0; i < qr.objectiveCount; ++i)
        byQuest[qr.objectives[i].questFormId].push_back(&qr.objectives[i]);

    std::vector<const engine::QuestEntry*> qs;
    qs.reserve(qr.questCount);
    for (uint32_t i = 0; i < qr.questCount; ++i) qs.push_back(&qr.quests[i]);
    std::sort(qs.begin(), qs.end(), [&](const auto* a, const auto* b) {
        const bool aCur = a->formId == qr.activeQuestId;
        const bool bCur = b->formId == qr.activeQuestId;
        if (aCur != bCur) return aCur > bCur;
        const bool aActive = a->running && !a->completed;
        const bool bActive = b->running && !b->completed;
        if (aActive != bActive) return aActive > bActive;
        return ci_less(a->name, b->name);
    });

    nlohmann::json qArr = nlohmann::json::array();
    for (const auto* q : qs) {
        nlohmann::json oArr = nlohmann::json::array();
        auto found = byQuest.find(q->formId);
        if (found != byQuest.end()) {
            for (const auto* oe : found->second) {
                oArr.push_back({{"id", oe->objId},
                                {"text", std::string(oe->text)},
                                {"completed", oe->completed}});
            }
        }
        qArr.push_back({{"formId", hex_form_id(q->formId)},
                        {"name", std::string(q->name)},
                        {"active", q->running && !q->completed},
                        {"completed", q->completed},
                        {"stage", static_cast<int>(q->stage)},
                        {"objectives", std::move(oArr)}});
    }

    proto::CommandResult r;
    r.ok = true;
    r.data = nlohmann::json{{"activeQuestId", qr.activeQuestId ? nlohmann::json(hex_form_id(qr.activeQuestId)) : nlohmann::json(nullptr)},
                            {"quests", std::move(qArr)}};
    return r;
}

proto::CommandResult NvseGame::runAction(const std::string& action) {
    if (!onMainThread()) return fail("not on main thread");
    if (!console_) return fail("console interface unavailable");
    if (disabled_ & kConsole) return fail("console disabled after fault");
    if (action != "quicksave") return fail("unknown action");

    engine::ConsoleRun run;
    run.console = console_;
    run.line = "Save DiptychQuick";
    if (!guarded(kConsole, "console", engine::run_console_line, &run)) {
        log_.info("action: console faulted on '%s'; console commands disabled", run.line);
        return fail("console command faulted");
    }
    log_.info("action: '%s' -> %s", run.line, run.result ? "ok" : "failed");
    if (!run.result) return fail("console command failed");

    proto::CommandResult r;
    r.ok = true;
    r.data = nlohmann::json{{"action", action}};
    return r;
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
