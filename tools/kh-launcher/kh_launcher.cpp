#include <windows.h>

#include <cstdio>
#include <cwchar>
#include <string>
#include <vector>

namespace {

struct XInputGamepad {
    WORD wButtons;
    BYTE bLeftTrigger;
    BYTE bRightTrigger;
    SHORT sThumbLX;
    SHORT sThumbLY;
    SHORT sThumbRX;
    SHORT sThumbRY;
};

struct XInputState {
    DWORD dwPacketNumber;
    XInputGamepad Gamepad;
};

using XInputGetStateFn = DWORD(WINAPI*)(DWORD dwUserIndex, XInputState* pState);

constexpr WORD kPadUp = 0x0001;
constexpr WORD kPadDown = 0x0002;
constexpr WORD kPadBack = 0x0020;
constexpr WORD kPadA = 0x1000;
constexpr WORD kPadB = 0x2000;

struct GameDef {
    const wchar_t* flag;
    const wchar_t* title;
    const wchar_t* subtitle;
    const wchar_t* badge;
    const wchar_t* exe;
    bool companion;
    bool optional;
};

const GameDef kAllGames[] = {
    {L"-kh1", L"KINGDOM HEARTS FINAL MIX", L"Sora · Donald · Goofy", L"DIPTYCH · 7970", L"KINGDOM HEARTS FINAL MIX.exe", true, false},
    {L"-recom", L"KINGDOM HEARTS Re:Chain of Memories", L"Castle Oblivion", L"STANDALONE", L"KINGDOM HEARTS Re_Chain of Memories.exe", false, false},
    {L"-kh2", L"KINGDOM HEARTS II FINAL MIX", L"Roxas · Sora · Organization XIII", L"DIPTYCH · 7980", L"KINGDOM HEARTS II FINAL MIX.exe", true, false},
    {L"-bbs", L"KINGDOM HEARTS Birth by Sleep FINAL MIX", L"Terra · Ventus · Aqua", L"STANDALONE", L"KINGDOM HEARTS Birth by Sleep FINAL MIX.exe", false, false},
    {L"-days", L"KINGDOM HEARTS 358/2 Days", L"Melon Mix / Custom", L"CUSTOM", L"KINGDOM HEARTS 358_2 Days.exe", false, true},
    {L"-recoded", L"KINGDOM HEARTS Re:coded", L"Melon Mix / Custom", L"CUSTOM", L"KINGDOM HEARTS Re_coded.exe", false, true},
};

struct GameItem {
    const GameDef* def = nullptr;
    bool exists = false;
    RECT rect{};
};

struct AppState {
    std::wstring gameDir;
    std::vector<GameItem> items;
    int selected = 0;
    std::wstring status;
    XInputGetStateFn xinputGet = nullptr;
    HMODULE xinputMod = nullptr;
    WORD prevButtons = 0;
    int prevStickDir = 0;
    ULONGLONG lastMoveMs = 0;
    ULONGLONG startMs = 0;
    bool padPrimed = false;
    UINT_PTR timerId = 0;
};

AppState g_app;

bool file_exists(const std::wstring& path) {
    DWORD attr = GetFileAttributesW(path.c_str());
    return attr != INVALID_FILE_ATTRIBUTES && (attr & FILE_ATTRIBUTE_DIRECTORY) == 0;
}

std::wstring get_exe_dir() {
    wchar_t buf[MAX_PATH * 4]{};
    DWORD n = GetModuleFileNameW(nullptr, buf, static_cast<DWORD>(std::size(buf)));
    std::wstring s(buf, n);
    size_t pos = s.find_last_of(L"\\/");
    return pos == std::wstring::npos ? L"." : s.substr(0, pos);
}

std::wstring last_file_path() { return g_app.gameDir + L"\\kh_launcher_last.txt"; }

int read_last_index() {
    HANDLE f = CreateFileW(last_file_path().c_str(), GENERIC_READ, FILE_SHARE_READ, nullptr, OPEN_EXISTING,
                           FILE_ATTRIBUTE_NORMAL, nullptr);
    if (f == INVALID_HANDLE_VALUE) return 0;
    char buf[16]{};
    DWORD rd = 0;
    BOOL ok = ReadFile(f, buf, sizeof(buf) - 1, &rd, nullptr);
    CloseHandle(f);
    if (!ok || rd == 0) return 0;
    int idx = std::atoi(buf);
    return (idx >= 0 && idx < static_cast<int>(g_app.items.size())) ? idx : 0;
}

void write_last_index(int idx) {
    HANDLE f = CreateFileW(last_file_path().c_str(), GENERIC_WRITE, 0, nullptr, CREATE_ALWAYS,
                           FILE_ATTRIBUTE_NORMAL, nullptr);
    if (f == INVALID_HANDLE_VALUE) return;
    char buf[16]{};
    int n = std::snprintf(buf, sizeof(buf), "%d\n", idx);
    DWORD wr = 0;
    if (n > 0) WriteFile(f, buf, static_cast<DWORD>(n), &wr, nullptr);
    CloseHandle(f);
}

void load_xinput() {
    const wchar_t* dlls[] = {L"xinput1_4.dll", L"xinput9_1_0.dll", L"xinput1_3.dll"};
    for (const wchar_t* name : dlls) {
        HMODULE m = LoadLibraryW(name);
        if (m) {
            auto fn = reinterpret_cast<XInputGetStateFn>(GetProcAddress(m, "XInputGetState"));
            if (fn) {
                g_app.xinputMod = m;
                g_app.xinputGet = fn;
                return;
            }
            FreeLibrary(m);
        }
    }
}

bool launch_and_wait(int idx, HWND hwnd, DWORD& outExit) {
    outExit = 1;
    if (idx < 0 || idx >= static_cast<int>(g_app.items.size())) return false;
    const GameItem& item = g_app.items[idx];
    std::wstring exePath = g_app.gameDir + L"\\" + item.def->exe;
    if (!file_exists(exePath)) {
        g_app.status = std::wstring(L"Missing executable: ") + item.def->exe;
        return false;
    }

    write_last_index(idx);

    STARTUPINFOW si{};
    si.cb = sizeof(si);
    PROCESS_INFORMATION pi{};
    std::wstring cmdLine = L"\"" + exePath + L"\"";
    if (!CreateProcessW(exePath.c_str(), cmdLine.data(), nullptr, nullptr, FALSE, 0, nullptr,
                        g_app.gameDir.c_str(), &si, &pi)) {
        DWORD err = GetLastError();
        wchar_t msg[128]{};
        std::swprintf(msg, std::size(msg), L"CreateProcess failed (error %lu)", static_cast<unsigned long>(err));
        g_app.status = msg;
        return false;
    }

    if (hwnd) ShowWindow(hwnd, SW_HIDE);
    WaitForSingleObject(pi.hProcess, INFINITE);
    GetExitCodeProcess(pi.hProcess, &outExit);
    CloseHandle(pi.hThread);
    CloseHandle(pi.hProcess);
    return true;
}

void move_selection(int delta, HWND hwnd) {
    if (g_app.items.empty()) return;
    int n = static_cast<int>(g_app.items.size());
    g_app.selected = (g_app.selected + delta + n) % n;
    g_app.status.clear();
    InvalidateRect(hwnd, nullptr, FALSE);
}

void trigger_launch(HWND hwnd) {
    DWORD code = 0;
    if (launch_and_wait(g_app.selected, hwnd, code)) {
        PostQuitMessage(static_cast<int>(code));
    } else {
        InvalidateRect(hwnd, nullptr, FALSE);
    }
}

void paint_window(HWND hwnd) {
    PAINTSTRUCT ps{};
    HDC hdc = BeginPaint(hwnd, &ps);
    RECT rc{};
    GetClientRect(hwnd, &rc);
    int w = rc.right - rc.left;
    int h = rc.bottom - rc.top;
    if (w <= 0 || h <= 0) {
        EndPaint(hwnd, &ps);
        return;
    }

    HDC mem = CreateCompatibleDC(hdc);
    HBITMAP bmp = CreateCompatibleBitmap(hdc, w, h);
    HGDIOBJ oldBmp = SelectObject(mem, bmp);

    // Deep Kingdom Hearts midnight background
    HBRUSH bgBrush = CreateSolidBrush(RGB(9, 13, 30));
    FillRect(mem, &rc, bgBrush);
    DeleteObject(bgBrush);

    // Subtle top accent band
    RECT topBand{0, 0, w, 4};
    HBRUSH bandBrush = CreateSolidBrush(RGB(235, 190, 92));
    FillRect(mem, &topBand, bandBrush);
    DeleteObject(bandBrush);

    // Outer frame accent + gold corner ticks
    RECT frame{28, 22, w - 28, h - 22};
    HPEN borderPen = CreatePen(PS_SOLID, 1, RGB(52, 86, 170));
    HGDIOBJ oldPen = SelectObject(mem, borderPen);
    HGDIOBJ oldBrush = SelectObject(mem, GetStockObject(HOLLOW_BRUSH));
    Rectangle(mem, frame.left, frame.top, frame.right, frame.bottom);
    SelectObject(mem, oldBrush);
    SelectObject(mem, oldPen);
    DeleteObject(borderPen);

    HBRUSH cornerBrush = CreateSolidBrush(RGB(235, 190, 92));
    auto drawCorner = [&](int x, int y, int dx, int dy) {
        int hx0 = dx > 0 ? x : x - 18;
        int hx1 = dx > 0 ? x + 18 : x;
        int hy0 = dy > 0 ? y : y - 2;
        int hy1 = dy > 0 ? y + 2 : y;
        RECT hBar{hx0, hy0, hx1, hy1};
        int vx0 = dx > 0 ? x : x - 2;
        int vx1 = dx > 0 ? x + 2 : x;
        int vy0 = dy > 0 ? y : y - 18;
        int vy1 = dy > 0 ? y + 18 : y;
        RECT vBar{vx0, vy0, vx1, vy1};
        FillRect(mem, &hBar, cornerBrush);
        FillRect(mem, &vBar, cornerBrush);
    };
    drawCorner(frame.left, frame.top, 1, 1);
    drawCorner(frame.right, frame.top, -1, 1);
    drawCorner(frame.left, frame.bottom, 1, -1);
    drawCorner(frame.right, frame.bottom, -1, -1);
    DeleteObject(cornerBrush);

    SetBkMode(mem, TRANSPARENT);

    auto makeFont = [](int px, int weight) {
        return CreateFontW(px, 0, 0, 0, weight, FALSE, FALSE, FALSE, DEFAULT_CHARSET,
                           OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS, CLEARTYPE_QUALITY,
                           DEFAULT_PITCH | FF_SWISS, L"Tahoma");
    };
    HFONT titleFont = makeFont(30, FW_BOLD);
    HFONT itemFont = makeFont(23, FW_BOLD);
    HFONT subFont = makeFont(16, FW_NORMAL);
    HFONT badgeFont = makeFont(14, FW_BOLD);

    HGDIOBJ oldFont = SelectObject(mem, titleFont);
    SetTextColor(mem, RGB(244, 247, 255));
    RECT titleRc{56, 36, w - 56, 76};
    DrawTextW(mem, L"KINGDOM HEARTS  HD 1.5+2.5 ReMIX", -1, &titleRc, DT_LEFT | DT_VCENTER | DT_SINGLELINE);

    SelectObject(mem, subFont);
    SetTextColor(mem, RGB(145, 178, 245));
    RECT subHdrRc{56, 74, w - 56, 98};
    DrawTextW(mem, L"Select a title to launch", -1, &subHdrRc, DT_LEFT | DT_VCENTER | DT_SINGLELINE);

    // Header divider line
    RECT divRc{56, 106, w - 56, 107};
    HBRUSH divBrush = CreateSolidBrush(RGB(42, 68, 134));
    FillRect(mem, &divRc, divBrush);
    DeleteObject(divBrush);

    int n = static_cast<int>(g_app.items.size());
    int topY = 122;
    int bottomY = h - 76;
    int gap = 12;
    int cardH = n > 0 ? (bottomY - topY - gap * (n - 1)) / n : 80;
    if (cardH > 106) cardH = 106;
    if (cardH < 58) cardH = 58;

    for (int i = 0; i < n; ++i) {
        int y0 = topY + i * (cardH + gap);
        RECT card{56, y0, w - 56, y0 + cardH};
        g_app.items[i].rect = card;

        bool sel = (i == g_app.selected);
        bool ok = g_app.items[i].exists;
        bool comp = g_app.items[i].def->companion;
        COLORREF fill = sel ? RGB(24, 46, 104) : RGB(14, 20, 46);
        COLORREF rim = sel ? RGB(245, 200, 95) : (ok ? RGB(44, 72, 138) : RGB(76, 48, 56));

        HBRUSH cBrush = CreateSolidBrush(fill);
        FillRect(mem, &card, cBrush);
        DeleteObject(cBrush);

        HPEN cPen = CreatePen(PS_SOLID, sel ? 2 : 1, rim);
        SelectObject(mem, cPen);
        SelectObject(mem, GetStockObject(HOLLOW_BRUSH));
        Rectangle(mem, card.left, card.top, card.right, card.bottom);
        DeleteObject(cPen);

        // Selected gold left accent bar
        if (sel) {
            RECT bar{card.left + 1, card.top + 1, card.left + 7, card.bottom - 1};
            HBRUSH barBrush = CreateSolidBrush(RGB(245, 200, 95));
            FillRect(mem, &bar, barBrush);
            DeleteObject(barBrush);
        }

        // Right-side status pill badge
        int badgeW = 166;
        int badgeH = 28;
        int badgeX1 = card.right - 22;
        int badgeX0 = badgeX1 - badgeW;
        int badgeY0 = card.top + (cardH - badgeH) / 2;
        RECT badgeRc{badgeX0, badgeY0, badgeX1, badgeY0 + badgeH};

        COLORREF badgeBg = !ok ? RGB(58, 26, 32) : (comp ? RGB(20, 62, 58) : RGB(28, 38, 72));
        COLORREF badgeRim = !ok ? RGB(170, 75, 85) : (comp ? RGB(68, 210, 168) : RGB(78, 106, 170));
        COLORREF badgeTxt = !ok ? RGB(240, 135, 140) : (comp ? RGB(110, 240, 198) : RGB(175, 195, 238));

        HBRUSH bBrush = CreateSolidBrush(badgeBg);
        FillRect(mem, &badgeRc, bBrush);
        DeleteObject(bBrush);

        HPEN bPen = CreatePen(PS_SOLID, 1, badgeRim);
        SelectObject(mem, bPen);
        SelectObject(mem, GetStockObject(HOLLOW_BRUSH));
        Rectangle(mem, badgeRc.left, badgeRc.top, badgeRc.right, badgeRc.bottom);
        DeleteObject(bPen);

        SelectObject(mem, badgeFont);
        SetTextColor(mem, badgeTxt);
        DrawTextW(mem, ok ? g_app.items[i].def->badge : L"MISSING EXE", -1, &badgeRc,
                  DT_CENTER | DT_VCENTER | DT_SINGLELINE);

        int textRight = badgeX0 - 18;
        SelectObject(mem, itemFont);
        SetTextColor(mem, ok ? (sel ? RGB(255, 224, 130) : RGB(236, 240, 255)) : RGB(130, 134, 152));
        RECT tRc{card.left + 22, card.top + 10, textRight, card.top + cardH / 2 + 8};
        std::wstring label = (sel ? L">  " : L"   ") + std::wstring(g_app.items[i].def->title);
        DrawTextW(mem, label.c_str(), -1, &tRc, DT_LEFT | DT_VCENTER | DT_SINGLELINE | DT_END_ELLIPSIS);

        SelectObject(mem, subFont);
        SetTextColor(mem, ok ? RGB(162, 186, 235) : RGB(220, 115, 120));
        RECT sRc{card.left + 44, card.top + cardH / 2 + 2, textRight, card.bottom - 10};
        std::wstring sub = ok ? g_app.items[i].def->subtitle
                              : (std::wstring(L"Expected: ") + g_app.items[i].def->exe);
        DrawTextW(mem, sub.c_str(), -1, &sRc, DT_LEFT | DT_VCENTER | DT_SINGLELINE | DT_END_ELLIPSIS);
    }

    SelectObject(mem, subFont);
    RECT footRc{56, h - 60, w - 56, h - 30};
    if (!g_app.status.empty()) {
        SetTextColor(mem, RGB(255, 125, 125));
        DrawTextW(mem, g_app.status.c_str(), -1, &footRc, DT_LEFT | DT_VCENTER | DT_SINGLELINE);
    } else {
        SetTextColor(mem, RGB(155, 178, 224));
        DrawTextW(mem, L"[D-PAD] Select     [A / ENTER] Launch     [B / ESC] Exit", -1, &footRc,
                  DT_LEFT | DT_VCENTER | DT_SINGLELINE);
        SetTextColor(mem, RGB(105, 130, 185));
        DrawTextW(mem, L"Diptych Lightweight Launcher", -1, &footRc,
                  DT_RIGHT | DT_VCENTER | DT_SINGLELINE);
    }

    SelectObject(mem, oldFont);
    DeleteObject(titleFont);
    DeleteObject(itemFont);
    DeleteObject(subFont);
    DeleteObject(badgeFont);

    BitBlt(hdc, 0, 0, w, h, mem, 0, 0, SRCCOPY);
    SelectObject(mem, oldBmp);
    DeleteObject(bmp);
    DeleteDC(mem);
    EndPaint(hwnd, &ps);
}

void poll_gamepad(HWND hwnd) {
    if (!g_app.xinputGet) return;
    XInputState st{};
    DWORD res = ERROR_DEVICE_NOT_CONNECTED;
    for (DWORD i = 0; i < 4; ++i) {
        res = g_app.xinputGet(i, &st);
        if (res == ERROR_SUCCESS) break;
    }
    if (res != ERROR_SUCCESS) return;

    ULONGLONG now = GetTickCount64();
    WORD btn = st.Gamepad.wButtons;
    if (!g_app.padPrimed) {
        g_app.prevButtons = btn;
        g_app.padPrimed = true;
        return;
    }
    if (now - g_app.startMs < 300) {
        g_app.prevButtons = btn;
        return;
    }

    WORD pressed = static_cast<WORD>(btn & ~g_app.prevButtons);
    g_app.prevButtons = btn;

    int stickDir = 0;
    if (st.Gamepad.sThumbLY > 16000) stickDir = -1;
    else if (st.Gamepad.sThumbLY < -16000) stickDir = 1;

    if (pressed & kPadUp) {
        move_selection(-1, hwnd);
        g_app.lastMoveMs = now;
    } else if (pressed & kPadDown) {
        move_selection(1, hwnd);
        g_app.lastMoveMs = now;
    } else if (stickDir != 0 && (stickDir != g_app.prevStickDir || now - g_app.lastMoveMs >= 200)) {
        move_selection(stickDir, hwnd);
        g_app.lastMoveMs = now;
    }
    g_app.prevStickDir = stickDir;

    if (pressed & kPadA) {
        trigger_launch(hwnd);
    } else if (pressed & (kPadB | kPadBack)) {
        PostQuitMessage(0);
    }
}

LRESULT CALLBACK wnd_proc(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp) {
    switch (msg) {
        case WM_CREATE:
            g_app.timerId = SetTimer(hwnd, 1, 16, nullptr);
            return 0;
        case WM_TIMER:
            if (wp == 1) poll_gamepad(hwnd);
            return 0;
        case WM_KEYDOWN:
            switch (wp) {
                case VK_UP:
                case 'W':
                    move_selection(-1, hwnd);
                    return 0;
                case VK_DOWN:
                case 'S':
                    move_selection(1, hwnd);
                    return 0;
                case VK_RETURN:
                case VK_SPACE:
                    trigger_launch(hwnd);
                    return 0;
                case VK_ESCAPE:
                    PostQuitMessage(0);
                    return 0;
                default:
                    if (wp >= '1' && wp <= '9') {
                        int idx = static_cast<int>(wp - '1');
                        if (idx < static_cast<int>(g_app.items.size())) {
                            g_app.selected = idx;
                            trigger_launch(hwnd);
                        }
                        return 0;
                    }
            }
            break;
        case WM_LBUTTONUP: {
            POINT pt{static_cast<short>(LOWORD(lp)), static_cast<short>(HIWORD(lp))};
            for (int i = 0; i < static_cast<int>(g_app.items.size()); ++i) {
                if (PtInRect(&g_app.items[i].rect, pt)) {
                    g_app.selected = i;
                    trigger_launch(hwnd);
                    return 0;
                }
            }
            return 0;
        }
        case WM_PAINT:
            paint_window(hwnd);
            return 0;
        case WM_DESTROY:
            if (g_app.timerId) KillTimer(hwnd, g_app.timerId);
            PostQuitMessage(0);
            return 0;
    }
    return DefWindowProcW(hwnd, msg, wp, lp);
}

int parse_cli_index(const wchar_t* cmdLine) {
    if (!cmdLine) return -1;
    if (wcsstr(cmdLine, L"-skipLauncher")) return read_last_index();
    for (int i = 0; i < static_cast<int>(g_app.items.size()); ++i) {
        if (wcsstr(cmdLine, g_app.items[i].def->flag)) return i;
    }
    return -1;
}

}  // namespace

int WINAPI wWinMain(HINSTANCE hInst, HINSTANCE, LPWSTR cmdLine, int showCmd) {
    g_app.gameDir = get_exe_dir();
    for (const GameDef& def : kAllGames) {
        bool exists = file_exists(g_app.gameDir + L"\\" + def.exe);
        if (!def.optional || exists) {
            g_app.items.push_back({&def, exists, {}});
        }
    }
    g_app.selected = read_last_index();

    int cliIdx = parse_cli_index(cmdLine);
    if (cliIdx >= 0) {
        DWORD code = 0;
        if (launch_and_wait(cliIdx, nullptr, code)) return static_cast<int>(code);
        g_app.selected = cliIdx;
    }

    g_app.startMs = GetTickCount64();
    load_xinput();

    WNDCLASSEXW wc{};
    wc.cbSize = sizeof(wc);
    wc.lpfnWndProc = wnd_proc;
    wc.hInstance = hInst;
    wc.hCursor = LoadCursorW(nullptr, IDC_ARROW);
    wc.lpszClassName = L"DiptychKhLauncher";
    RegisterClassExW(&wc);

    int screenW = GetSystemMetrics(SM_CXSCREEN);
    int screenH = GetSystemMetrics(SM_CYSCREEN);
    if (screenW <= 0) screenW = 1280;
    if (screenH <= 0) screenH = 720;

    HWND hwnd = CreateWindowExW(0, wc.lpszClassName, L"KINGDOM HEARTS HD 1.5+2.5 ReMIX",
                                WS_POPUP | WS_VISIBLE, 0, 0, screenW, screenH,
                                nullptr, nullptr, hInst, nullptr);
    if (!hwnd) return 1;
    ShowWindow(hwnd, showCmd ? showCmd : SW_SHOW);
    UpdateWindow(hwnd);

    MSG msg{};
    while (GetMessageW(&msg, nullptr, 0, 0) > 0) {
        TranslateMessage(&msg);
        DispatchMessageW(&msg);
    }
    if (g_app.xinputMod) FreeLibrary(g_app.xinputMod);
    return static_cast<int>(msg.wParam);
}
