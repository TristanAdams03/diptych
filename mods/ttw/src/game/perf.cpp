#include "game/perf.h"

#include <cmath>
#include <cstdio>
#include <cstring>

namespace ttwds::game {

bool PerfWindow::addFrame(uint64_t frameUs) {
    ++frames;
    totalFrameUs += frameUs;
    if (frameUs > maxFrameUs) maxFrameUs = frameUs;
    if (frameUs > kSlow20Us) ++slow20;
    if (frameUs > kSlow25Us) ++slow25;
    if (frameUs > kSlow33Us) ++slow33;
    if (frameUs > kSlow100Us) ++slow100;
    if (frameUs < kHitchUs) return false;
    ++hitches;
    if (hitchesLogged >= kMaxHitchLogs) return false;
    ++hitchesLogged;
    return true;
}

void PerfWindow::addTick(uint64_t tickUs) {
    ++ticks;
    totalTickUs += tickUs;
    if (tickUs > maxTickUs) maxTickUs = tickUs;
}

bool PerfWindow::troubled() const {
    return slow33 > 0 || maxTickUs >= 2000 || (frames > 0 && slow20 * 100 >= frames);
}

std::string PerfWindow::summary(const char* reason) const {
    const unsigned long long avgFrame10 = frames ? (totalFrameUs / frames + 50) / 100 : 0;  // 0.1 ms
    char b[320];
    std::snprintf(b, sizeof b,
                  "perf (%s): frames=%llu avgFrameMs=%llu.%llu slow20=%llu slow25=%llu slow33=%llu slow100=%llu "
                  "maxFrameMs=%llu hitches=%u (%u logged) | plugin avgTick=%lluus maxTick=%lluus",
                  reason, static_cast<unsigned long long>(frames), avgFrame10 / 10, avgFrame10 % 10,
                  static_cast<unsigned long long>(slow20), static_cast<unsigned long long>(slow25),
                  static_cast<unsigned long long>(slow33),
                  static_cast<unsigned long long>(slow100), static_cast<unsigned long long>(maxFrameUs / 1000),
                  hitches, hitchesLogged, static_cast<unsigned long long>(ticks ? totalTickUs / ticks : 0),
                  static_cast<unsigned long long>(maxTickUs));
    return b;
}

std::string hitch_line(uint64_t frameUs, uint64_t pluginUs, const char* cell) {
    const unsigned long long f10 = (frameUs + 50) / 100;
    char b[256];  // room for a 127-char location label
    std::snprintf(b, sizeof b, "hitch: frameMs=%llu.%llu pluginUs=%llu cell=%s", f10 / 10, f10 % 10,
                  static_cast<unsigned long long>(pluginUs), (cell && cell[0]) ? cell : "?");
    return b;
}

void location_label(char* out, size_t n, const char* cell, bool interior, const char* worldspace, float x,
                    float y) {
    if (!out || n == 0) return;
    out[0] = '\0';
    const bool haveCell = cell && cell[0];
    const bool haveWs = worldspace && worldspace[0];
    char tag[160];
    if (interior) {
        if (!haveCell) return;
        std::snprintf(tag, sizeof tag, "[int]");
    } else {
        char grid[32] = "";
        if (std::isfinite(x) && std::isfinite(y) && std::fabs(x) < 1e9f && std::fabs(y) < 1e9f)
            std::snprintf(grid, sizeof grid, "%d,%d", static_cast<int>(std::floor(x / 4096.0f)),
                          static_cast<int>(std::floor(y / 4096.0f)));
        if (!haveCell && !haveWs && !grid[0]) return;
        std::snprintf(tag, sizeof tag, "[ext%s%.96s%s%s]", haveWs ? " " : "", haveWs ? worldspace : "",
                      grid[0] ? " " : "", grid);
    }
    const size_t tagLen = std::strlen(tag);
    if (!haveCell || n < tagLen + 3) {  // no room for even one character of the name
        std::snprintf(out, n, "%s", tag);
        return;
    }
    const size_t room = n - tagLen - 2;  // the name, a space, the tag and the NUL
    const size_t cellLen = std::strlen(cell);
    std::snprintf(out, n, "%.*s %s", static_cast<int>(cellLen < room ? cellLen : room), cell, tag);
}

}  // namespace ttwds::game
