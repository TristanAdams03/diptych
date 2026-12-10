#pragma once
// First-boot container doctor (portable, never throws; the Win32 caller in nvse_main.cpp adds
// the registry step and decides whether to run at all).
//
// A TTW tree built on a PC carries its staged settings in <root>\config (Fallout.ini,
// FalloutCustom.ini, FalloutPrefs.ini) and <root>\appdata (plugins.txt, ...). FNV reads them
// from Documents\My Games\FalloutNV and AppData\Local\FalloutNV, so the doctor copies them
// there before the game loads its INIs:
// - appdata\* (top level only), Fallout.ini and FalloutCustom.ini: the staged copy wins. A file
//   whose size and bytes already match is not rewritten.
// - FalloutPrefs.ini: the game and its launcher write this file (menu settings, sD3DDevice), so
//   it is synced only when the staged copy changed since the last sync (content stamp in
//   kDoctorStampName next to it) or the live copy is missing. A missing live copy is replaced
//   by the staged file; otherwise each staged key is merged into the live file (ini_set_line),
//   so the game's own keys survive, and the live [Display] sD3DDevice line is never replaced
//   so the launcher does not see a new GPU and reset settings.
// - FalloutPrefs.ini [Display] sD3DDevice: FNV compares it with the D3D9 adapter Description at
//   startup and, on a mismatch, runs FalloutNVLauncher.exe, which re-detects the hardware and
//   resets the graphics settings. A container's DXVK build or driver switch changes that name
//   (DXVK Sarek vs 2.x), and a tree staged on a PC carries the PC's GPU. When the caller passes
//   the current adapter name (DoctorPaths::adapterDesc), the live line is set to it.
// - Read-only attributes on every destination file are cleared.
#include <string>
#include <vector>

namespace ttwds::game {

inline constexpr const char* kDoctorStampName = "ttw_dualscreen_doctor.stamp";

struct DoctorPaths {
    std::string root;     // game root (staging: <root>\config, <root>\appdata)
    std::string docsDir;  // ...\Documents\My Games\FalloutNV
    std::string appDir;   // ...\AppData\Local\FalloutNV
    std::string adapterDesc;  // current D3D9 default adapter Description; empty: not known
};

struct DoctorResult {
    bool stagedConfig = false;   // <root>\config exists
    bool stagedAppdata = false;  // <root>\appdata exists
    int written = 0;             // destination files (re)written
    int same = 0;                // destination already identical
    int failed = 0;
    bool prefsKept = false;      // FalloutPrefs.ini left alone: staged copy unchanged since last sync
    bool deviceKept = false;     // live sD3DDevice carried into the synced FalloutPrefs.ini
    bool deviceAligned = false;  // live sD3DDevice rewritten to adapterDesc
    std::string deviceWas;       // its value before (unquoted; empty if the key was missing)
    std::vector<std::string> notes;  // one per write or failure, for the log

    // "appdata+config: 2 written, 3 same, 0 failed; prefs kept (staged copy unchanged)"
    std::string summary() const;
};

DoctorResult sync_container_files(const DoctorPaths& paths);

// `prefs` with [Display] sD3DDevice set to "desc" (the key or section is added when missing).
// Returned unchanged when the line already names desc (key case, spacing and quotes aside) or
// when desc is unusable on an INI line: empty or blank, longer than 255 bytes, or holding a
// quote or control character. *was (if given) receives the previous unquoted value.
std::string align_prefs_device(const std::string& prefs, const std::string& desc, std::string* was);

}  // namespace ttwds::game
