#pragma once
#include <string_view>

namespace diptych::core {

enum class RemixGame { None, Kh1, Kh2 };

// Which supported HD 1.5+2.5 ReMIX executable is hosting this dinput8.dll (by basename, ignoring
// ASCII case). Other executables sharing the folder (launcher, BBS, ReCoM) return None.
RemixGame detect_remix_process(std::wstring_view exePath);

// True only when the basename of exePath equals "KINGDOM HEARTS FINAL MIX.exe".
bool is_kh1_process(std::wstring_view exePath);

}  // namespace diptych::core
