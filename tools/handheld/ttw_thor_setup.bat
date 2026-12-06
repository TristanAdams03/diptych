@echo off
setlocal EnableDelayedExpansion
rem One-shot GameNative/Winlator container setup for Fallout: New Vegas / TTW on AYN Thor.
rem Run once from inside the Wine container (drive A:\ is the copied Fallout: New Vegas root).

set "GAME_ROOT=%~dp0"
if "%GAME_ROOT:~-1%"=="\" set "GAME_ROOT=%GAME_ROOT:~0,-1%"
set "NV_DOCS=%USERPROFILE%\Documents\My Games\FalloutNV"
set "NV_APPDATA=%USERPROFILE%\AppData\Local\FalloutNV"

echo [1/4] Registering FalloutNV install path (%GAME_ROOT%\) ...
reg add "HKLM\SOFTWARE\WOW6432Node\Bethesda Softworks\FalloutNV" /v "Installed Path" /t REG_SZ /d "%GAME_ROOT%\\" /f >nul
if errorlevel 1 (
    reg add "HKLM\SOFTWARE\Bethesda Softworks\FalloutNV" /v "Installed Path" /t REG_SZ /d "%GAME_ROOT%\\" /f >nul
)

echo [2/4] Copying TTW load order into %NV_APPDATA% ...
if not exist "%NV_APPDATA%" mkdir "%NV_APPDATA%"
attrib -R "%NV_APPDATA%\*" >nul 2>&1
if exist "%GAME_ROOT%\appdata" (
    xcopy /Y /Q /R "%GAME_ROOT%\appdata\*" "%NV_APPDATA%\" >nul
)

echo [3/4] Copying handheld-tuned INIs into %NV_DOCS% ...
if not exist "%NV_DOCS%" mkdir "%NV_DOCS%"
attrib -R "%NV_DOCS%\*.ini" >nul 2>&1

set "DEV_LINE="
if exist "%NV_DOCS%\FalloutPrefs.ini" (
    for /f "usebackq delims=" %%D in (`findstr /B /I "sD3DDevice=" "%NV_DOCS%\FalloutPrefs.ini" 2^>nul`) do (
        set "DEV_LINE=%%D"
    )
)

if exist "%GAME_ROOT%\config" (
    for %%F in (Fallout.ini FalloutCustom.ini) do (
        if exist "%GAME_ROOT%\config\%%F" copy /Y "%GAME_ROOT%\config\%%F" "%NV_DOCS%\%%F"
    )
    if exist "%GAME_ROOT%\config\FalloutPrefs.ini" (
        if defined DEV_LINE (
            (
                for /f "usebackq delims=" %%L in (`findstr /N "^" "%GAME_ROOT%\config\FalloutPrefs.ini"`) do (
                    set "LINE=%%L"
                    set "LINE=!LINE:*:=!"
                    if /i "!LINE:~0,11!"=="sD3DDevice=" (
                        echo !DEV_LINE!
                    ) else (
                        echo(!LINE!
                    )
                )
            ) > "%NV_DOCS%\FalloutPrefs.ini"
        ) else (
            copy /Y "%GAME_ROOT%\config\FalloutPrefs.ini" "%NV_DOCS%\FalloutPrefs.ini"
        )
    )
)

echo [4/4] Done. Active INIs now live in:
echo   %NV_DOCS%
echo Launch via nvse_loader.exe (or FalloutNV.exe if 4GB patched).
pause
