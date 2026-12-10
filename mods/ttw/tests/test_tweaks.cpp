// Portable core of the live tweaks (game/tweaks.h): names, the status reply, spike.setTweak's
// shared logic, the all-or-nothing patch plan and the exact bytes of each patch site.
#include <doctest/doctest.h>

#include <cstdint>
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

TEST_CASE("d3d9TebTid: 15 call [GetCurrentThreadId] sites in DXVK-Sarek 1.11.1, relocated to the base") {
    uint8_t b[6];
    call_indirect_bytes(0x62440000u, kD3d9TidSlotRva, b);  // the file's preferred base
    CHECK(hex_string(b, 6) == "ff 15 f8 24 77 62");             // as in the file (claude-2's table)
    call_indirect_bytes(0x10000000u, kD3d9TidSlotRva, b);  // rebased: the imm32 follows the base
    CHECK(hex_string(b, 6) == "ff 15 f8 24 33 10");
    CHECK(hex_string(kTebTidLoad, kD3d9TidSiteBytes) == "64 a1 24 00 00 00");  // mov eax, fs:[0x24]
    CHECK(kD3d9TidSites == 15);
    for (size_t i = 1; i < kD3d9TidSites; ++i) {
        CHECK(kD3d9TidSiteRvas[i] > kD3d9TidSiteRvas[i - 1]);                     // sorted, distinct
        CHECK(kD3d9TidSiteRvas[i] - kD3d9TidSiteRvas[i - 1] >= kD3d9TidSiteBytes);  // no overlap
    }
    CHECK(kD3d9TidSiteRvas[2] == 0x0E9657u);  // the device lock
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
