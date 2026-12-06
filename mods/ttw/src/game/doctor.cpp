#include "game/doctor.h"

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
    std::string want = s;
    if (haveDst) {
        const std::string device = ini_find_line(d, "Display", "sD3DDevice");
        if (!device.empty()) {
            want = ini_set_line(s, "Display", "sD3DDevice", device);
            r.deviceKept = true;
        }
    }
    if (haveDst && d == want) {
        ++r.same;
    } else if (write_all(dst, want)) {
        ++r.written;
        r.notes.push_back(std::string("FalloutPrefs.ini: synced") + (r.deviceKept ? " (kept live sD3DDevice)" : ""));
    } else {
        ++r.failed;
        r.notes.push_back("FalloutPrefs.ini: write failed");
        return;  // no stamp: retry next boot
    }
    make_writable(stampPath);
    if (!write_all(stampPath, stamp + "\r\n")) r.notes.push_back("FalloutPrefs.ini: stamp write failed (resyncs next boot)");
}

}  // namespace

std::string DoctorResult::summary() const {
    std::string s;
    if (!stagedConfig && !stagedAppdata) return "no staged config\\ or appdata\\; nothing to sync";
    s = std::string(stagedAppdata ? "appdata" : "") + (stagedAppdata && stagedConfig ? "+" : "") +
        (stagedConfig ? "config" : "");
    s += ": " + std::to_string(written) + " written, " + std::to_string(same) + " same, " +
         std::to_string(failed) + " failed";
    if (prefsKept) s += "; prefs kept (staged copy unchanged since last sync)";
    else if (deviceKept) s += "; prefs kept live sD3DDevice";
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
    } catch (const std::exception& e) {  // bad_alloc or a path conversion error: never fatal
        ++r.failed;
        r.notes.push_back(std::string("exception: ") + e.what());
    }
    return r;
}

}  // namespace ttwds::game
