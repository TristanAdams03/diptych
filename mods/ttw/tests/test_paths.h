#pragma once
#include <string>

#ifdef _WIN32
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#include <cctype>

namespace ttwds_test {

// 32-bit (-A Win32) tests under act_runner's SYSTEM profile live under %SystemRoot%\System32\...,
// which WOW64 transparently redirects to SysWOW64. Rewrite that prefix to Sysnative and put
// scratch logs in %TEMP%.
inline std::string resolve_path(const std::string& p) {
    BOOL wow64 = FALSE;
    if (!IsWow64Process(GetCurrentProcess(), &wow64) || !wow64) return p;

    char winDir[MAX_PATH] = {};
    UINT len = GetSystemWindowsDirectoryA(winDir, MAX_PATH);
    if (len == 0 || len >= MAX_PATH) return p;

    auto norm = [](std::string s) {
        for (char& c : s) {
            if (c == '\\') c = '/';
            c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
        }
        return s;
    };

    std::string sys32 = std::string(winDir, len);
    if (!sys32.empty() && sys32.back() != '\\' && sys32.back() != '/') sys32.push_back('/');
    sys32 += "system32/";

    if (norm(p).rfind(norm(sys32), 0) == 0) {
        return std::string(winDir, len) + "/Sysnative/" + p.substr(sys32.size());
    }
    return p;
}

inline std::string temp_file(const char* name) {
    char tmp[MAX_PATH] = {};
    DWORD len = GetTempPathA(MAX_PATH, tmp);
    if (len == 0 || len >= MAX_PATH) return name;
    return std::string(tmp, len) + name;
}

}  // namespace ttwds_test
#else
namespace ttwds_test {

inline std::string resolve_path(const std::string& p) { return p; }
inline std::string temp_file(const char* name) { return name; }

}  // namespace ttwds_test
#endif
