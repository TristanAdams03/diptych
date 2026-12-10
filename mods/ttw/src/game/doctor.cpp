#include "game/doctor.h"

#include <cctype>
#include <cstdint>
#include <exception>
#include <filesystem>
#include <fstream>
#include <iterator>
#include <system_error>

#include "game/format.h"

namespace ttwds::game {

namespace {

namespace fs = std::filesystem;

bool read_all(const fs::path& p, std::string& out) {
    std::ifstream f(p, std::ios::binary);
    if (!f) return false;
    out.assign(std::istreambuf_iterator<char>(f), std::istreambuf_iterator<char>());
    return !f.bad();
}

// Clears the read-only attribute (MSVC maps owner_write to FILE_ATTRIBUTE_READONLY).
void make_writable(const fs::path& p) {
    std::error_code ec;
    const fs::file_status st = fs::status(p, ec);
    if (ec || !fs::is_regular_file(st)) return;
    if ((st.permissions() & fs::perms::owner_write) == fs::perms::none)
        fs::permissions(p, fs::perms::owner_write, fs::perm_options::add, ec);
}

bool write_all(const fs::path& p, const std::string& data) {
    std::ofstream f(p, std::ios::binary | std::ios::trunc);
    if (!f) return false;
    f.write(data.data(), static_cast<std::streamsize>(data.size()));
    f.close();
    return !f.fail();
}

bool ensure_dir(const fs::path& dir, DoctorResult& r) {
    std::error_code ec;
    if (fs::is_directory(dir, ec)) return true;
    fs::create_directories(dir, ec);
    if (fs::is_directory(dir, ec)) return true;
    ++r.failed;
    r.notes.push_back("cannot create " + dir.string());
    return false;
}

// Staged copy wins; identical destinations (size, then bytes) are left alone.
void sync_file(const fs::path& src, const fs::path& dst, DoctorResult& r) {
    const std::string name = src.filename().string();
    std::string s;
    if (!read_all(src, s)) {
        ++r.failed;
        r.notes.push_back(name + ": cannot read staged copy");
        return;
    }
    make_writable(dst);
    std::error_code ec;
    const uintmax_t dstSize = fs::file_size(dst, ec);
    if (!ec && dstSize == s.size()) {
        std::string d;
        if (read_all(dst, d) && d == s) {
            ++r.same;
            return;
        }
    }
    if (write_all(dst, s)) {
        ++r.written;
        r.notes.push_back(name + ": synced");
    } else {
        ++r.failed;
        r.notes.push_back(name + ": write failed");
    }
}

// Applies every `key=value` line of `staged` to `live` with ini_set_line (staged line verbatim;
// missing keys and sections are added). Comments and blank lines of `staged` are ignored.
// [Display] sD3DDevice is skipped when `keepDevice`. `count` = staged key lines applied.
std::string merge_ini_keys(const std::string& live, const std::string& staged, bool keepDevice, int& count) {
    auto trim = [](std::string v) {
        const size_t b = v.find_first_not_of(" \t");
        if (b == std::string::npos) return std::string();
        const size_t e = v.find_last_not_of(" \t");
        return v.substr(b, e - b + 1);
    };
    auto iequals = [](const std::string& a, const char* b) {
        size_t i = 0;
        for (; i < a.size() && b[i]; ++i)
            if (std::tolower(static_cast<unsigned char>(a[i])) != std::tolower(static_cast<unsigned char>(b[i])))
                return false;
        return i == a.size() && !b[i];
    };
    std::string out = live;
    std::string section;
    count = 0;
    size_t pos = 0;
    const std::string body = staged.rfind("\xEF\xBB\xBF", 0) == 0 ? staged.substr(3) : staged;
    while (pos <= body.size()) {
        size_t eol = body.find('\n', pos);
        if (eol == std::string::npos) eol = body.size();
        std::string raw = body.substr(pos, eol - pos);
        pos = eol + 1;
        if (!raw.empty() && raw.back() == '\r') raw.pop_back();
        const std::string t = trim(raw);
        if (t.empty() || t[0] == ';' || t[0] == '#') continue;
        if (t.front() == '[') {
            const size_t close = t.find(']');
            section = close == std::string::npos ? std::string() : trim(t.substr(1, close - 1));
            continue;
        }
        const size_t eq = t.find('=');
        if (section.empty() || eq == std::string::npos) continue;
        const std::string key = trim(t.substr(0, eq));
        if (key.empty()) continue;
        if (keepDevice && iequals(section, "Display") && iequals(key, "sD3DDevice")) continue;
        out = ini_set_line(out, section.c_str(), key.c_str(), raw);
        ++count;
    }
    return out;
}

void sync_prefs(const fs::path& src, const fs::path& dst, const fs::path& stampPath, DoctorResult& r) {
    std::string s;
    if (!read_all(src, s)) {
        ++r.failed;
        r.notes.push_back("FalloutPrefs.ini: cannot read staged copy");
        return;
    }
    const std::string stamp = "prefs=" + content_stamp(s);
    make_writable(dst);
    std::error_code ec;
    const bool dstExists = fs::is_regular_file(dst, ec);
    std::string oldStamp;
    if (dstExists && read_all(stampPath, oldStamp) && oldStamp.find(stamp) != std::string::npos) {
        r.prefsKept = true;
        ++r.same;
        return;
    }

    std::string d;
    const bool haveDst = dstExists && read_all(dst, d);
    std::string want;
    int merged = 0;
    if (haveDst) {
        // Merge per key: the live file keeps the game's own settings (menu choices, [Audio],
        // [Controls], ...) and every staged key wins. The live sD3DDevice is never replaced, so
        // the launcher does not see a new GPU and reset settings.
        r.deviceKept = !ini_find_line(d, "Display", "sD3DDevice").empty();
        want = merge_ini_keys(d, s, r.deviceKept, merged);
    } else {
        want = s;  // first sync: nothing live to keep
    }
    if (haveDst && d == want) {
        ++r.same;
    } else if (write_all(dst, want)) {
        ++r.written;
        r.notes.push_back(std::string("FalloutPrefs.ini: ") +
                          (haveDst ? "merged " + std::to_string(merged) + " staged keys" : std::string("synced")) +
                          (r.deviceKept ? " (kept live sD3DDevice)" : ""));
    } else {
        ++r.failed;
        r.notes.push_back("FalloutPrefs.ini: write failed");
        return;  // no stamp: retry next boot
    }
    make_writable(stampPath);
    if (!write_all(stampPath, stamp + "\r\n")) r.notes.push_back("FalloutPrefs.ini: stamp write failed (resyncs next boot)");
}

}  // namespace

namespace {

// Value of a `key = value` line: after '=', blanks trimmed, one pair of surrounding quotes removed.
std::string ini_line_value(const std::string& line) {
    const size_t eq = line.find('=');
    if (eq == std::string::npos) return {};
    size_t b = eq + 1, e = line.size();
    while (b < e && (line[b] == ' ' || line[b] == '\t')) ++b;
    while (e > b && (line[e - 1] == ' ' || line[e - 1] == '\t' || line[e - 1] == '\r')) --e;
    if (e - b >= 2 && line[b] == '"' && line[e - 1] == '"') ++b, --e;
    return line.substr(b, e - b);
}

bool usable_device_name(const std::string& desc) {
    if (desc.empty() || desc.size() > 255) return false;
    bool blank = true;
    for (const char c : desc) {
        const auto u = static_cast<unsigned char>(c);
        if (u < 0x20 || u == 0x7F || c == '"') return false;
        if (c != ' ') blank = false;
    }
    return !blank;
}

void align_device(const fs::path& prefsPath, const std::string& desc, DoctorResult& r) {
    std::error_code ec;
    if (!fs::is_regular_file(prefsPath, ec)) return;  // the game never ran: nothing to correct
    std::string live;
    if (!read_all(prefsPath, live)) {
        ++r.failed;
        r.notes.push_back("FalloutPrefs.ini: cannot read live copy for sD3DDevice");
        return;
    }
    std::string was;
    const std::string want = align_prefs_device(live, desc, &was);
    if (want == live) return;
    make_writable(prefsPath);
    if (!write_all(prefsPath, want)) {
        ++r.failed;
        r.notes.push_back("FalloutPrefs.ini: sD3DDevice write failed");
        return;
    }
    ++r.written;
    r.deviceAligned = true;
    r.deviceWas = was;
    r.notes.push_back("FalloutPrefs.ini: sD3DDevice \"" + was + "\" -> \"" + desc + "\" (current adapter)");
}

}  // namespace

std::string align_prefs_device(const std::string& prefs, const std::string& desc, std::string* was) {
    const std::string line = ini_find_line(prefs, "Display", "sD3DDevice");
    const std::string old = line.empty() ? std::string() : ini_line_value(line);
    if (was) *was = old;
    if (!usable_device_name(desc) || (!line.empty() && old == desc)) return prefs;
    return ini_set_line(prefs, "Display", "sD3DDevice", "sD3DDevice=\"" + desc + "\"");
}

std::string DoctorResult::summary() const {
    std::string s;
    if (!stagedConfig && !stagedAppdata)
        return deviceAligned ? "no staged config\\ or appdata\\; sD3DDevice set to the current adapter"
                             : "no staged config\\ or appdata\\; nothing to sync";
    s = std::string(stagedAppdata ? "appdata" : "") + (stagedAppdata && stagedConfig ? "+" : "") +
        (stagedConfig ? "config" : "");
    s += ": " + std::to_string(written) + " written, " + std::to_string(same) + " same, " +
         std::to_string(failed) + " failed";
    if (prefsKept) s += "; prefs kept (staged copy unchanged since last sync)";
    else if (deviceKept) s += "; prefs kept live sD3DDevice";
    if (deviceAligned) s += "; sD3DDevice set to the current adapter";
    return s;
}

DoctorResult sync_container_files(const DoctorPaths& paths) {
    DoctorResult r;
    if (paths.root.empty()) return r;
    try {
        const fs::path root(paths.root + "/");
        std::error_code ec;

        const fs::path appSrc = root / "appdata";
        r.stagedAppdata = fs::is_directory(appSrc, ec);
        if (r.stagedAppdata && !paths.appDir.empty() && ensure_dir(paths.appDir, r)) {
            const fs::path appDst(paths.appDir);
            fs::directory_iterator it(appSrc, ec);
            for (; !ec && it != fs::directory_iterator(); it.increment(ec)) {
                std::error_code fec;
                if (!it->is_regular_file(fec)) continue;
                sync_file(it->path(), appDst / it->path().filename(), r);
            }
            if (ec) {
                ++r.failed;
                r.notes.push_back("appdata: listing failed: " + ec.message());
            }
        }

        const fs::path cfgSrc = root / "config";
        r.stagedConfig = fs::is_directory(cfgSrc, ec);
        if (r.stagedConfig && !paths.docsDir.empty() && ensure_dir(paths.docsDir, r)) {
            const fs::path docs(paths.docsDir);
            for (const char* name : {"Fallout.ini", "FalloutCustom.ini"}) {
                if (fs::is_regular_file(cfgSrc / name, ec)) sync_file(cfgSrc / name, docs / name, r);
            }
            if (fs::is_regular_file(cfgSrc / "FalloutPrefs.ini", ec))
                sync_prefs(cfgSrc / "FalloutPrefs.ini", docs / "FalloutPrefs.ini", docs / kDoctorStampName, r);
        }
        // After the merge (which keeps the live line): the game must find the adapter it runs on.
        if (!paths.docsDir.empty() && !paths.adapterDesc.empty())
            align_device(fs::path(paths.docsDir) / "FalloutPrefs.ini", paths.adapterDesc, r);
    } catch (const std::exception& e) {  // bad_alloc or a path conversion error: never fatal
        ++r.failed;
        r.notes.push_back(std::string("exception: ") + e.what());
    }
    return r;
}

}  // namespace ttwds::game
