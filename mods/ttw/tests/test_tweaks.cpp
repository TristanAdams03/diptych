// Portable core of the live tweaks (game/tweaks.h): names, the status reply, spike.setTweak's
// shared logic, the all-or-nothing patch plan and the exact bytes of each patch site.
#include <doctest/doctest.h>

#include <algorithm>
#include <cstdint>
#include <cstdlib>
#include <fstream>
#include <iterator>
#include <vector>
#include <cstring>
#include <string>

#include "fake_game.h"
#include "game/tweaks.h"

using namespace ttwds::game;

TEST_CASE("tweak names round-trip, case-insensitively, and nothing else parses") {
    for (Tweak t : kTweaks) {
        Tweak back = Tweak::DinputNoPump;
        CHECK(parse_tweak(tweak_name(t), back));
        CHECK(back == t);
    }
    Tweak t = Tweak::FastQpc;
    CHECK(parse_tweak("D3D9TEBTID", t));
    CHECK(t == Tweak::D3d9TebTid);
    CHECK_FALSE(parse_tweak("fastqpcx", t));
    CHECK_FALSE(parse_tweak("", t));
    CHECK(t == Tweak::D3d9TebTid);
    CHECK(kTweakCount == 5);
}

TEST_CASE("tweak status reply: on/available per tweak, a note only when there is one") {
    TweakStatus s;
    s[Tweak::FastQpc].on = true;
    s[Tweak::FastQpc].available = true;
    s[Tweak::DinputNoPump].available = true;
    s[Tweak::DinputNoPump].note = "armed: on at the first PostLoadGame";
    const nlohmann::json j = tweak_status_json(s);
    CHECK(j.size() == kTweakCount);
    CHECK(j["fastQpc"] == nlohmann::json{{"on", true}, {"available", true}});
    CHECK(j["dinputNoPump"]["note"] == "armed: on at the first PostLoadGame");
    CHECK(j["d3d9TebTid"] == nlohmann::json{{"on", false}, {"available", false}});
}

TEST_CASE("spike.setTweak: switches through the control and replies with every tweak") {
    FakeTweaks c;
    ttwds::proto::TweakArgs a;
    a.name = "dinputPollNop";
    a.on = true;
    auto r = tweak_command(&c, a);
    CHECK(r.ok);
    CHECK(r.data["dinputPollNop"]["on"] == true);
    CHECK(c.setCalls == 1);
    auto status = tweak_command(&c, ttwds::proto::TweakArgs{});
    CHECK(status.ok);
    CHECK(status.data["dinputPollNop"]["on"] == true);
    CHECK(c.setCalls == 1);
    a.name = "nope";
    CHECK(tweak_command(&c, a).error == "bad tweak");
    CHECK(c.setCalls == 1);  // an unknown name never reaches the control
}

TEST_CASE("patch plan: all sites original -> write, all patched -> nothing, any other mix -> refuse") {
    const uint8_t orig[3] = {1, 2, 3}, patched[3] = {9, 9, 9}, other[3] = {1, 2, 4};
    CHECK(classify_site(orig, orig, patched, 3) == PatchSite::Original);
    CHECK(classify_site(patched, orig, patched, 3) == PatchSite::Patched);
    CHECK(classify_site(other, orig, patched, 3) == PatchSite::Unknown);
    CHECK(classify_site(nullptr, orig, patched, 3) == PatchSite::Unknown);

    using P = PatchSite;
    const P allOrig[2] = {P::Original, P::Original}, allPatched[2] = {P::Patched, P::Patched};
    const P mixed[2] = {P::Original, P::Patched}, unknown[2] = {P::Original, P::Unknown};
    CHECK(patch_plan(allOrig, 2, true) == PatchPlan::Write);
    CHECK(patch_plan(allOrig, 2, false) == PatchPlan::Nothing);
    CHECK(patch_plan(allPatched, 2, true) == PatchPlan::Nothing);
    CHECK(patch_plan(allPatched, 2, false) == PatchPlan::Write);
    CHECK(patch_plan(mixed, 2, true) == PatchPlan::Refuse);   // never half-patch
    CHECK(patch_plan(mixed, 2, false) == PatchPlan::Refuse);
    CHECK(patch_plan(unknown, 2, true) == PatchPlan::Refuse);
    CHECK(patch_plan(allOrig, 0, true) == PatchPlan::Refuse);
    CHECK(patch_plan(nullptr, 2, true) == PatchPlan::Refuse);
}

TEST_CASE("find_all counts every match and keeps the first offsets") {
    const uint8_t hay[] = {0xC3, 0x5D, 0xC3, 0x00, 0x5D, 0xC3, 0x5D, 0xC3};
    const uint8_t needle[] = {0x5D, 0xC3};
    size_t hits[2] = {};
    CHECK(find_all(hay, sizeof hay, needle, 2, hits, 2) == 3);
    CHECK(hits[0] == 1);
    CHECK(hits[1] == 4);
    CHECK(find_all(hay, sizeof hay, needle, 2, nullptr, 0) == 3);
    CHECK(find_all(hay, 1, needle, 2, hits, 2) == 0);
    CHECK(hex_string(needle, 2) == "5d c3");
    CHECK(hex_string(needle, 0).empty());
}

TEST_CASE("dinputPollNop: FNV's keyboard and mouse Poll() call sites") {
    CHECK(kPollSiteKeyboard == 0x00A231BBu);
    CHECK(kPollSiteMouse == 0x00A2326Fu);
    CHECK(hex_string(kPollCall, kPollSiteBytes) == "50 8b 51 64 ff d2");  // push eax; mov edx,[ecx+64]; call edx
    CHECK(hex_string(kPollNops, kPollSiteBytes) == "90 90 90 90 90 90");
    const PatchSite both[2] = {classify_site(kPollCall, kPollCall, kPollNops, 6), classify_site(kPollCall, kPollCall, kPollNops, 6)};
    CHECK(patch_plan(both, 2, true) == PatchPlan::Write);
}

namespace {
// Carved from the two DXVK-Sarek x32 d3d9.dll builds (claude-2, sarek114 notes):
//   1.11.1: GameNative's dxvk-1.11.1-sarek syswow64/d3d9.dll, md5 57ebedb8be1759c88b3e9466d303fe78,
//           __imp_GetCurrentThreadId at VA 0x627724F8 (preferred base 0x62440000)
//   1.14.1: the v1.14.1 release build/x32/d3d9.dll, md5 6ca682e4f309520cb1e367e5449a7ff1,
//           __imp_GetCurrentThreadId at VA 0x6277C3FC (same base)
// Each row: 12 bytes before a site, the FF 15 <slot> site, 8 bytes after. Nothing else in either
// file encodes the slot address (15 and 20 occurrences in the whole file).
// kSarek111Sites: 15 sites; 12 bytes before, the 6-byte site, 8 after (file offset == RVA)
constexpr uint8_t kSarek111Sites[][26] = {
    {0x62, 0x83, 0xEC, 0x04, 0x85, 0xC0, 0x0F, 0x85, 0x08, 0xFE, 0xFF, 0xFF, 0xFF, 0x15, 0xF8, 0x24, 0x77, 0x62, 0xC7, 0x44, 0x24, 0x08, 0x01, 0x00, 0x00, 0x00},  // RVA 0x02E05E
    {0xC0, 0x0F, 0x84, 0x44, 0x0D, 0x13, 0x00, 0x8B, 0x70, 0x04, 0x89, 0xCB, 0xFF, 0x15, 0xF8, 0x24, 0x77, 0x62, 0x39, 0xF0, 0x0F, 0x84, 0xC1, 0x0D, 0x13, 0x00},  // RVA 0x0DFF37
    {0x5E, 0x5F, 0x5D, 0xC3, 0x90, 0x56, 0x53, 0x89, 0xCB, 0x83, 0xEC, 0x04, 0xFF, 0x15, 0xF8, 0x24, 0x77, 0x62, 0x89, 0xC2, 0x31, 0xC0, 0xF0, 0x0F, 0xB1, 0x13},  // RVA 0x0E9657
    {0xEB, 0xF0, 0xB9, 0xCF, 0x07, 0x00, 0x00, 0x89, 0x0C, 0x24, 0xF3, 0x90, 0xFF, 0x15, 0xF8, 0x24, 0x77, 0x62, 0x89, 0xC2, 0x31, 0xC0, 0xF0, 0x0F, 0xB1, 0x13},  // RVA 0x0E9681
    {0x90, 0x2E, 0x8D, 0xB4, 0x26, 0x00, 0x00, 0x00, 0x00, 0x53, 0x89, 0xCB, 0xFF, 0x15, 0xF8, 0x24, 0x77, 0x62, 0x89, 0xC2, 0x31, 0xC0, 0xF0, 0x0F, 0xB1, 0x13},  // RVA 0x0E96D3
    {0xC3, 0x8D, 0xB4, 0x26, 0x00, 0x00, 0x00, 0x00, 0x89, 0x54, 0x24, 0x1C, 0xFF, 0x15, 0xF8, 0x24, 0x77, 0x62, 0x8B, 0x54, 0x24, 0x1C, 0x89, 0x42, 0x10, 0xEB},  // RVA 0x11ABCC
    {0xFF, 0xFF, 0x90, 0x8B, 0x42, 0x10, 0x89, 0x54, 0x24, 0x1C, 0x89, 0xC6, 0xFF, 0x15, 0xF8, 0x24, 0x77, 0x62, 0x8B, 0x54, 0x24, 0x1C, 0x39, 0xC6, 0x75, 0xA0},  // RVA 0x11AC59
    {0xC3, 0x8D, 0xB4, 0x26, 0x00, 0x00, 0x00, 0x00, 0x89, 0x54, 0x24, 0x1C, 0xFF, 0x15, 0xF8, 0x24, 0x77, 0x62, 0x8B, 0x54, 0x24, 0x1C, 0x89, 0x42, 0x10, 0xEB},  // RVA 0x11ADAC
    {0x74, 0x26, 0x00, 0x8B, 0x42, 0x10, 0x89, 0x54, 0x24, 0x1C, 0x89, 0xC6, 0xFF, 0x15, 0xF8, 0x24, 0x77, 0x62, 0x8B, 0x54, 0x24, 0x1C, 0x39, 0xC6, 0x75, 0x98},  // RVA 0x11AE41
    {0xC9, 0x74, 0xB5, 0x8B, 0x42, 0x10, 0x89, 0x54, 0x24, 0x1C, 0x89, 0xC3, 0xFF, 0x15, 0xF8, 0x24, 0x77, 0x62, 0x89, 0xC1, 0xB8, 0x01, 0x00, 0x00, 0x00, 0x39},  // RVA 0x11B05C
    {0x00, 0x00, 0x90, 0x8B, 0x42, 0x10, 0x89, 0x54, 0x24, 0x0C, 0x89, 0xC3, 0xFF, 0x15, 0xF8, 0x24, 0x77, 0x62, 0x39, 0xC3, 0x75, 0xDA, 0x8B, 0x54, 0x24, 0x0C},  // RVA 0x11B0D9
    {0xC3, 0x8D, 0x76, 0x00, 0x85, 0xC9, 0x74, 0xD7, 0x89, 0x54, 0x24, 0x0C, 0xFF, 0x15, 0xF8, 0x24, 0x77, 0x62, 0x8B, 0x54, 0x24, 0x0C, 0x89, 0x42, 0x10, 0x31},  // RVA 0x11B118
    {0x44, 0x24, 0x4B, 0x00, 0x00, 0x00, 0x00, 0xC6, 0x44, 0x24, 0x4F, 0x00, 0xFF, 0x15, 0xF8, 0x24, 0x77, 0x62, 0xC7, 0x44, 0x24, 0x08, 0xD4, 0x3C, 0x6D, 0x62},  // RVA 0x11BD95
    {0x89, 0x04, 0x24, 0xFF, 0x15, 0x9C, 0x25, 0x77, 0x62, 0x83, 0xEC, 0x08, 0xFF, 0x15, 0xF8, 0x24, 0x77, 0x62, 0x89, 0x46, 0x3C, 0x89, 0x1C, 0x24, 0xE8, 0x53},  // RVA 0x11C37C
    {0x84, 0xFD, 0x00, 0x00, 0x00, 0xC7, 0x40, 0x24, 0x01, 0x00, 0x00, 0x00, 0xFF, 0x15, 0xF8, 0x24, 0x77, 0x62, 0x89, 0x43, 0x3C, 0xC7, 0x44, 0x24, 0x0C, 0x00},  // RVA 0x11C4DD
};
// kSarek1141Sites: 20 sites; 12 bytes before, the 6-byte site, 8 after (file offset == RVA)
constexpr uint8_t kSarek1141Sites[][26] = {
    {0x24, 0x30, 0x85, 0xC0, 0x74, 0x35, 0x8B, 0x03, 0x85, 0xC0, 0x75, 0x37, 0xFF, 0x15, 0xFC, 0xC3, 0x77, 0x62, 0x8B, 0x4C, 0x24, 0x34, 0x89, 0xC2, 0x8B, 0x03},  // RVA 0x01CF79
    {0xC4, 0x20, 0x5B, 0x5E, 0x5F, 0xC3, 0x90, 0x8B, 0x78, 0x08, 0x8B, 0x30, 0xFF, 0x15, 0xFC, 0xC3, 0x77, 0x62, 0x8B, 0x4C, 0x24, 0x34, 0x89, 0xC2, 0x8B, 0x03},  // RVA 0x01CFB5
    {0x5F, 0x5D, 0xC3, 0x2E, 0x8D, 0xB4, 0x26, 0x00, 0x00, 0x00, 0x00, 0x90, 0xFF, 0x15, 0xFC, 0xC3, 0x77, 0x62, 0x89, 0x43, 0x10, 0xEB, 0xE2, 0x2E, 0x8D, 0x74},  // RVA 0x01E370
    {0xFF, 0xFF, 0x8D, 0xB4, 0x26, 0x00, 0x00, 0x00, 0x00, 0x8B, 0x6B, 0x10, 0xFF, 0x15, 0xFC, 0xC3, 0x77, 0x62, 0x39, 0xC5, 0x75, 0xAA, 0x89, 0xF0, 0xF0, 0x0F},  // RVA 0x01E3F3
    {0x00, 0x00, 0x5B, 0x5E, 0x5F, 0x5D, 0xC3, 0x2E, 0x8D, 0x74, 0x26, 0x00, 0xFF, 0x15, 0xFC, 0xC3, 0x77, 0x62, 0x89, 0x43, 0x10, 0xEB, 0x9E, 0x2E, 0x8D, 0x74},  // RVA 0x01E540
    {0xFF, 0xFF, 0x8D, 0x76, 0x00, 0x8B, 0x7B, 0x10, 0x89, 0x4C, 0x24, 0x1C, 0xFF, 0x15, 0xFC, 0xC3, 0x77, 0x62, 0x8B, 0x4C, 0x24, 0x1C, 0x39, 0xC7, 0x75, 0x9A},  // RVA 0x01E5AF
    {0x00, 0x85, 0xC9, 0x74, 0xB5, 0x89, 0x54, 0x24, 0x1C, 0x8B, 0x5A, 0x10, 0xFF, 0x15, 0xFC, 0xC3, 0x77, 0x62, 0x89, 0xC1, 0xB8, 0x01, 0x00, 0x00, 0x00, 0x39},  // RVA 0x01E6DA
    {0xC0, 0x83, 0xC4, 0x04, 0x5B, 0x5E, 0xC3, 0x2E, 0x8D, 0x74, 0x26, 0x00, 0xFF, 0x15, 0xFC, 0xC3, 0x77, 0x62, 0x89, 0x43, 0x10, 0xEB, 0xE8, 0x2E, 0x8D, 0x74},  // RVA 0x01E748
    {0x00, 0x5B, 0x5E, 0xC3, 0x83, 0xF8, 0x02, 0x75, 0x13, 0x8B, 0x73, 0x10, 0xFF, 0x15, 0xFC, 0xC3, 0x77, 0x62, 0x39, 0xC6, 0x75, 0x06, 0x83, 0x43, 0x0C, 0x01},  // RVA 0x01E778
    {0x38, 0x61, 0x64, 0x20, 0x00, 0x66, 0x89, 0x07, 0xC6, 0x47, 0x02, 0x00, 0xFF, 0x15, 0xFC, 0xC3, 0x77, 0x62, 0x8D, 0x54, 0x24, 0x3B, 0xC7, 0x44, 0x24, 0x08},  // RVA 0x01ED0D
    {0x84, 0x04, 0x01, 0x00, 0x00, 0xC7, 0x40, 0x24, 0x01, 0x00, 0x00, 0x00, 0xFF, 0x15, 0xFC, 0xC3, 0x77, 0x62, 0x89, 0x43, 0x3C, 0xC7, 0x44, 0x24, 0x0C, 0x00},  // RVA 0x01F1DB
    {0x89, 0x04, 0x24, 0xFF, 0x15, 0xB0, 0xC4, 0x77, 0x62, 0x83, 0xEC, 0x08, 0xFF, 0x15, 0xFC, 0xC3, 0x77, 0x62, 0x89, 0x46, 0x3C, 0x89, 0x1C, 0x24, 0xE8, 0x93},  // RVA 0x01F4BC
    {0x62, 0x89, 0xC3, 0xE8, 0x63, 0xED, 0xFF, 0xFF, 0x8B, 0x33, 0x31, 0xDB, 0xFF, 0x15, 0xFC, 0xC3, 0x77, 0x62, 0x8B, 0x54, 0x24, 0x50, 0x89, 0xC5, 0x85, 0xD2},  // RVA 0x01F901
    {0x83, 0xC4, 0x3C, 0x5B, 0x5E, 0x5F, 0x5D, 0xC3, 0x8D, 0x74, 0x26, 0x00, 0xFF, 0x15, 0xFC, 0xC3, 0x77, 0x62, 0x8B, 0x4C, 0x24, 0x54, 0xC7, 0x44, 0x24, 0x04},  // RVA 0x01F968
    {0x24, 0x40, 0x85, 0xC0, 0x74, 0x2C, 0x8B, 0x03, 0x85, 0xC0, 0x75, 0x37, 0xFF, 0x15, 0xFC, 0xC3, 0x77, 0x62, 0x8B, 0x4C, 0x24, 0x44, 0x89, 0xC2, 0x8B, 0x03},  // RVA 0x021E79
    {0x26, 0x00, 0x00, 0x00, 0x00, 0x66, 0x90, 0x8B, 0x78, 0x04, 0x8B, 0x30, 0xFF, 0x15, 0xFC, 0xC3, 0x77, 0x62, 0x8B, 0x4C, 0x24, 0x44, 0x89, 0xC2, 0x8B, 0x03},  // RVA 0x021EB5
    {0x62, 0x83, 0xEC, 0x04, 0x85, 0xC0, 0x0F, 0x85, 0x85, 0xFE, 0xFF, 0xFF, 0xFF, 0x15, 0xFC, 0xC3, 0x77, 0x62, 0xC7, 0x44, 0x24, 0x08, 0x01, 0x00, 0x00, 0x00},  // RVA 0x09CFE6
    {0x90, 0x90, 0x55, 0x89, 0xE5, 0x57, 0x31, 0xFF, 0x56, 0x53, 0x89, 0xCB, 0xFF, 0x15, 0xFC, 0xC3, 0x77, 0x62, 0x89, 0xC2, 0x89, 0xF8, 0xF0, 0x0F, 0xB1, 0x13},  // RVA 0x0FA83A
    {0x00, 0x00, 0x2E, 0x8D, 0xB4, 0x26, 0x00, 0x00, 0x00, 0x00, 0xF3, 0x90, 0xFF, 0x15, 0xFC, 0xC3, 0x77, 0x62, 0x89, 0xC2, 0x31, 0xC0, 0xF0, 0x0F, 0xB1, 0x13},  // RVA 0x0FA862
    {0x90, 0x90, 0x90, 0x90, 0x90, 0x90, 0x55, 0x89, 0xE5, 0x53, 0x89, 0xCB, 0xFF, 0x15, 0xFC, 0xC3, 0x77, 0x62, 0x89, 0xC2, 0x31, 0xC0, 0xF0, 0x0F, 0xB1, 0x13},  // RVA 0x0FA8B6
};

constexpr uint32_t kSlot111 = 0x627724F8u, kSlot1141 = 0x6277C3FCu;

// A code blob: the carved rows back to back, separated by int3 filler (as between functions).
template <size_t N>
std::vector<uint8_t> code_of(const uint8_t (&rows)[N][26], size_t count = N) {
    std::vector<uint8_t> code;
    for (size_t i = 0; i < count; ++i) {
        code.insert(code.end(), 32, 0xCC);
        code.insert(code.end(), rows[i], rows[i] + 26);
    }
    code.insert(code.end(), 32, 0xCC);
    return code;
}

// The loader's relocation of every site's imm32 when the image lands at base + delta.
void rebase_sites(std::vector<uint8_t>& code, uint32_t slotVa, uint32_t delta) {
    uint8_t call[kTebTidSiteBytes];
    call_indirect_bytes(slotVa, call);
    for (size_t i = 0; i + kTebTidSiteBytes <= code.size(); ++i)
        if (std::memcmp(&code[i], call, kTebTidSiteBytes) == 0) {
            const uint32_t v = slotVa + delta;
            std::memcpy(&code[i + 2], &v, 4);
        }
}
}  // namespace

TEST_CASE("d3d9TebTid: the generic scan finds 15 sites in Sarek 1.11.1 and 20 in 1.14.1") {
    uint8_t b[kTebTidSiteBytes];
    call_indirect_bytes(kSlot111, b);
    CHECK(hex_string(b, kTebTidSiteBytes) == "ff 15 f8 24 77 62");
    CHECK(hex_string(kTebTidLoad, kTebTidSiteBytes) == "64 a1 24 00 00 00");  // mov eax, fs:[0x24]

    const std::vector<uint8_t> c111 = code_of(kSarek111Sites), c1141 = code_of(kSarek1141Sites);
    const TebTidScan s111 = scan_teb_tid(c111.data(), c111.size(), &kSlot111, 1);
    CHECK(s111.error == nullptr);
    CHECK(s111.found == 15);
    CHECK(s111.sites.size() == 15);
    CHECK(s111.badFollow == 0);
    const TebTidScan s1141 = scan_teb_tid(c1141.data(), c1141.size(), &kSlot1141, 1);
    CHECK(s1141.error == nullptr);
    CHECK(s1141.found == 20);
    CHECK(s1141.sites.size() == 20);
    for (size_t i = 0; i < s1141.sites.size(); ++i) {  // each at its row's site, ascending
        CHECK(s1141.sites[i] == 32 + i * (32 + 26) + 12);
        CHECK(std::memcmp(&c1141[s1141.sites[i]], &kSarek1141Sites[i][12], kTebTidSiteBytes) == 0);
    }
    // Each build's slot finds nothing in the other's code.
    CHECK(scan_teb_tid(c111.data(), c111.size(), &kSlot1141, 1).found == 0);
    CHECK(scan_teb_tid(c1141.data(), c1141.size(), &kSlot111, 1).error != nullptr);
    // Two slots (a build importing it twice): the sites of both, still one all-or-nothing set.
    std::vector<uint8_t> both = c111;
    both.insert(both.end(), c1141.begin(), c1141.end());
    const uint32_t slots[2] = {kSlot111, kSlot1141};
    const TebTidScan s2 = scan_teb_tid(both.data(), both.size(), slots, 2);
    CHECK(s2.error == nullptr);
    CHECK(s2.sites.size() == 35);
    CHECK(std::is_sorted(s2.sites.begin(), s2.sites.end()));
}

TEST_CASE("d3d9TebTid: a rebased image (relocated imm32) scans the same with the live slot address") {
    std::vector<uint8_t> c = code_of(kSarek1141Sites);
    const uint32_t delta = 0x10000000u - 0x62440000u;  // loaded at 0x10000000
    rebase_sites(c, kSlot1141, delta);
    CHECK(scan_teb_tid(c.data(), c.size(), &kSlot1141, 1).found == 0);
    const uint32_t live = kSlot1141 + delta;
    const TebTidScan s = scan_teb_tid(c.data(), c.size(), &live, 1);
    CHECK(s.error == nullptr);
    CHECK(s.sites.size() == 20);
}

TEST_CASE("d3d9TebTid: refuses (patches nothing) on too few, too many, implausible or overlapping sites") {
    const std::vector<uint8_t> seven = code_of(kSarek111Sites, 7);
    TebTidScan s = scan_teb_tid(seven.data(), seven.size(), &kSlot111, 1);
    CHECK(s.found == 7);
    CHECK(s.error != nullptr);
    CHECK(s.sites.empty());
    const std::vector<uint8_t> eight = code_of(kSarek111Sites, 8);
    CHECK(scan_teb_tid(eight.data(), eight.size(), &kSlot111, 1).error == nullptr);

    std::vector<uint8_t> many;  // 45 sites: 3 x the 1.11.1 rows
    for (int k = 0; k < 3; ++k) {
        const std::vector<uint8_t> c = code_of(kSarek111Sites);
        many.insert(many.end(), c.begin(), c.end());
    }
    s = scan_teb_tid(many.data(), many.size(), &kSlot111, 1);
    CHECK(s.found == 45);
    CHECK(s.error != nullptr);
    CHECK(s.sites.empty());

    // One site followed by something that is not code using eax (here: the address used as data).
    std::vector<uint8_t> odd = code_of(kSarek1141Sites);
    odd[32 + 12 + kTebTidSiteBytes] = 0x00;
    s = scan_teb_tid(odd.data(), odd.size(), &kSlot1141, 1);
    CHECK(s.found == 20);
    CHECK(s.badFollow == 1);
    CHECK(s.error != nullptr);
    CHECK(s.sites.empty());
    // A site whose follow-up byte would lie past the end of the code.
    std::vector<uint8_t> cut = code_of(kSarek1141Sites);
    cut.resize(cut.size() - 32 - 8);
    CHECK(scan_teb_tid(cut.data(), cut.size(), &kSlot1141, 1).badFollow == 1);

    // Overlap needs a slot address whose own bytes contain FF 15 <slot>-like data: two slots where
    // the second's site starts inside the first's.
    std::vector<uint8_t> ov = code_of(kSarek111Sites);
    const uint8_t two[] = {0xFF, 0x15, 0xFF, 0x15, 0x11, 0x22, 0x33, 0x44, 0x89};
    ov.insert(ov.end(), two, two + sizeof two);
    const uint32_t a = 0x2211'15FFu, bslot = 0x4433'2211u;
    const uint32_t slots[3] = {kSlot111, a, bslot};
    CHECK(std::string(scan_teb_tid(ov.data(), ov.size(), slots, 3).error) == "overlapping sites");
    CHECK(scan_teb_tid(nullptr, 0, &kSlot111, 1).error != nullptr);
    CHECK(scan_teb_tid(ov.data(), ov.size(), nullptr, 0).error != nullptr);
}

TEST_CASE("d3d9TebTid: plausible follow-up opcodes") {
    // Typed arrays: a braced list of ints narrowed to uint8_t is C4244 (an error under /WX) on MSVC.
    static constexpr uint8_t kGood[] = {0x89, 0x8B, 0x39, 0x3B, 0x85, 0x8D, 0xC7, 0xA3, 0x50, 0x3D};
    static constexpr uint8_t kBad[] = {0x00, 0xCC, 0xC3, 0xFF, 0xE8, 0x90, 0x62};
    for (uint8_t op : kGood) CHECK(teb_tid_follow_ok(op));
    for (uint8_t op : kBad) CHECK_FALSE(teb_tid_follow_ok(op));
    for (const auto& row : kSarek111Sites) CHECK(teb_tid_follow_ok(row[18]));
    for (const auto& row : kSarek1141Sites) CHECK(teb_tid_follow_ok(row[18]));
}

std::string env_or_empty(const char* name) {
#ifdef _MSC_VER  // getenv is "deprecated" under /W4 /WX
    char* v = nullptr;
    size_t n = 0;
    if (_dupenv_s(&v, &n, name) != 0 || !v) return {};
    std::string s(v);
    std::free(v);
    return s;
#else
    const char* v = std::getenv(name);
    return v ? v : "";
#endif
}

// Optional: the whole files. TTWDS_D3D9_111 / TTWDS_D3D9_1141 = paths to the two d3d9.dll (file
// offset == RVA in both, so the scan runs on the raw .text). Skipped when unset.
TEST_CASE("d3d9TebTid: whole-file scan of the real DLLs (when TTWDS_D3D9_111 / _1141 are set)") {
    struct F { const char* env; uint32_t slot; size_t want; };
    for (const F& f : {F{"TTWDS_D3D9_111", kSlot111, 15}, F{"TTWDS_D3D9_1141", kSlot1141, 20}}) {
        const std::string path = env_or_empty(f.env);
        if (path.empty()) continue;
        std::ifstream in(path, std::ios::binary);
        REQUIRE(in.good());
        const std::vector<uint8_t> d((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
        uint32_t pe = 0;
        REQUIRE(d.size() > 0x40);
        std::memcpy(&pe, &d[0x3C], 4);
        uint16_t nsec = 0, optsz = 0;
        std::memcpy(&nsec, &d[pe + 6], 2);
        std::memcpy(&optsz, &d[pe + 20], 2);
        bool scanned = false;
        for (uint16_t i = 0; i < nsec; ++i) {
            const size_t sh = pe + 24 + optsz + i * 40u;
            if (std::memcmp(&d[sh], ".text", 5) != 0) continue;
            uint32_t rawSize = 0, rawPtr = 0;
            std::memcpy(&rawSize, &d[sh + 16], 4);
            std::memcpy(&rawPtr, &d[sh + 20], 4);
            REQUIRE(rawPtr + static_cast<size_t>(rawSize) <= d.size());
            const TebTidScan s = scan_teb_tid(&d[rawPtr], rawSize, &f.slot, 1);
            INFO(f.env);
            CHECK(s.error == nullptr);
            CHECK(s.sites.size() == f.want);
            scanned = true;
        }
        CHECK(scanned);
    }
}

TEST_CASE("clock hook checks: a bracket that a preempted check still passes") {
    // QPC ticks (100 ns). The hooked answer within 1 ms of [before, after].
    CHECK(hook_ticks_ok(1000, 1003, 1010, 10000));
    CHECK(hook_ticks_ok(1000, 1000 - 10000, 1010, 10000));
    CHECK_FALSE(hook_ticks_ok(1000, 1000 - 10001, 1010, 10000));
    CHECK_FALSE(hook_ticks_ok(1000, 1010 + 10001, 1010, 10000));
    CHECK_FALSE(hook_ticks_ok(1010, 1005, 1000, 10000));  // a real clock going back: not a reading
    // The Thor case: the thread lost the CPU for 5 ms between the hooked call and the next real
    // read. The old point check (|hooked - after| <= 1 ms) failed it; the bracket does not.
    const int64_t before = 5'000'000, via = before + 3, after = via + 50'000;
    CHECK(via - after < -10000);  // what the old check saw
    CHECK(hook_ticks_ok(before, via, after, 10000));
    // timeGetTime ms, with the 49.7-day DWORD wrap in the middle of the bracket.
    CHECK(hook_ms_ok(100, 101, 105, 1));
    CHECK(hook_ms_ok(100, 99, 105, 1));
    CHECK_FALSE(hook_ms_ok(100, 98, 105, 1));
    CHECK_FALSE(hook_ms_ok(100, 107, 105, 1));
    CHECK(hook_ms_ok(0xFFFFFFFEu, 0xFFFFFFFFu, 3, 1));
    CHECK(hook_ms_ok(0xFFFFFFFEu, 1, 3, 1));
    CHECK_FALSE(hook_ms_ok(5, 6, 3, 1));  // after before before
    CHECK(kHookCheckTries >= 2);
}

TEST_CASE("dinputNoPump: check_dinput_events' unique tail and one-byte ret") {
    uint8_t tail[kNoPumpTailBytes];
    no_pump_tail_bytes(0x10000000u, tail);
    CHECK(hex_string(tail, kNoPumpTailBytes) == "c7 44 24 10 00 00 00 00 ff 15 90 d5 02 10 5d c3");
    // The function as claude-2 dumped it (35 bytes from RVA 0xD420): prologue, then the tail at +0x13.
    const uint8_t fn[35] = {0x66, 0x90, 0x55, 0x89, 0xE5, 0x83, 0xEC, 0x14, 0x0F, 0x28, 0x05, 0x80,
                            0xCD, 0x01, 0x10, 0x0F, 0x11, 0x04, 0x24, 0xC7, 0x44, 0x24, 0x10, 0x00,
                            0x00, 0x00, 0x00, 0xFF, 0x15, 0x90, 0xD5, 0x02, 0x10, 0x5D, 0xC3};
    CHECK(std::memcmp(fn, kNoPumpPrologue, sizeof kNoPumpPrologue) == 0);
    size_t hit = 0;
    CHECK(find_all(fn, sizeof fn, tail, kNoPumpTailBytes, &hit, 1) == 1);
    CHECK(kNoPumpFuncRva + hit == kNoPumpTailRva);
    CHECK(std::string(kWineBuiltinMarker) == "Wine builtin DLL");
}
