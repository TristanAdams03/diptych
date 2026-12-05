#include "core/process_gate.h"

namespace diptych::core {

namespace {
constexpr std::wstring_view kKh1Exe = L"KINGDOM HEARTS FINAL MIX.exe";
constexpr std::wstring_view kKh2Exe = L"KINGDOM HEARTS II FINAL MIX.exe";

wchar_t fold(wchar_t c) { return (c >= L'A' && c <= L'Z') ? static_cast<wchar_t>(c - L'A' + L'a') : c; }

bool eq_icase(std::wstring_view a, std::wstring_view b) {
    if (a.size() != b.size()) return false;
    for (size_t i = 0; i < a.size(); ++i)
        if (fold(a[i]) != fold(b[i])) return false;
    return true;
}
}  // namespace

RemixGame detect_remix_process(std::wstring_view exePath) {
    auto slash = exePath.find_last_of(L"\\/");
    std::wstring_view base = slash == std::wstring_view::npos ? exePath : exePath.substr(slash + 1);
    if (eq_icase(base, kKh1Exe)) return RemixGame::Kh1;
    if (eq_icase(base, kKh2Exe)) return RemixGame::Kh2;
    return RemixGame::None;
}

bool is_kh1_process(std::wstring_view exePath) { return detect_remix_process(exePath) == RemixGame::Kh1; }

}  // namespace diptych::core
