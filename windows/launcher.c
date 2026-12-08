/*
 * fatyzzz Launcher.exe: starts app\launcher.jar on the Java that ships with Bitwig Studio
 * (javaw.exe, so no console window), the way Patchbay's own bml-ui.cmd finds it. It passes its own
 * path as -Dlauncher.exe so the launcher can make Start menu and desktop shortcuts to it.
 * The Java's output goes to %LOCALAPPDATA%\PatchbayLauncher\logs\launcher.log.
 *
 * Java, in order: PATCHBAY_LAUNCHER_JAVA; the Bitwig chosen in Patchbay's settings
 * (%LOCALAPPDATA%\BML\bml.properties, bitwig.executable); the newest Bitwig Studio in Windows' list of
 * installed programs; %ProgramFiles%\Bitwig Studio; JAVA_HOME; javaw.exe on PATH; a private Java in
 * %LOCALAPPDATA%\PatchbayLauncher\jre, downloaded (Temurin 21 JRE) when none of the others fits. Except for
 * PATCHBAY_LAUNCHER_JAVA, a Java is used only if its release file lists java.desktop (Swing): Bitwig 6.2's has none.
 *
 * Build: x86_64-w64-mingw32-gcc -municode -mwindows -O2 -s launcher.c resources.o -o "fatyzzz Launcher.exe"
 */
#ifndef UNICODE
#define UNICODE
#endif
#ifndef _UNICODE
#define _UNICODE
#endif
#include <windows.h>
#include <stdio.h>
#include <wchar.h>

#define LONG_PATH 4096

static int is_file(const wchar_t *p) {
    DWORD a = GetFileAttributesW(p);
    return a != INVALID_FILE_ATTRIBUTES && !(a & FILE_ATTRIBUTE_DIRECTORY);
}

static int lang(void) { return PRIMARYLANGID(GetUserDefaultUILanguage()); }

static void fail(const wchar_t *pl, const wchar_t *de, const wchar_t *fr, const wchar_t *en) {
    const wchar_t *m = lang() == LANG_POLISH ? pl : lang() == LANG_GERMAN ? de : lang() == LANG_FRENCH ? fr : en;
    MessageBoxW(NULL, m, L"fatyzzz Launcher", MB_OK | MB_ICONERROR);
}

/* The folder part of a path, without the trailing backslash. */
static void parent(wchar_t *p) {
    wchar_t *s = wcsrchr(p, L'\\');
    if (s) *s = 0;
}

static int env(const wchar_t *name, wchar_t *out, DWORD size) {
    DWORD n = GetEnvironmentVariableW(name, out, size);
    return n > 0 && n < size;
}

/* bitwig.executable from a Java properties file (ISO-8859-1 with \ escapes); 1 when found. */
static int bitwig_from_properties(const wchar_t *file, wchar_t *out, size_t size) {
    FILE *f = _wfopen(file, L"rb");
    if (!f) return 0;
    char line[8192];
    int found = 0;
    while (!found && fgets(line, sizeof line, f)) {
        char *p = line;
        while (*p == ' ' || *p == '\t') p++;
        const char *key = "bitwig.executable";
        size_t k = strlen(key);
        if (strncmp(p, key, k) != 0) continue;
        p += k;
        while (*p == ' ' || *p == '\t') p++;
        if (*p != '=' && *p != ':') continue;
        p++;
        while (*p == ' ' || *p == '\t') p++;
        size_t o = 0;
        for (; *p && *p != '\r' && *p != '\n' && o + 1 < size; p++) {
            unsigned char c = (unsigned char) *p;
            if (c == '\\' && p[1]) {
                p++;
                if (*p == 'u' && p[1] && p[2] && p[3] && p[4]) {
                    char hex[5] = { p[1], p[2], p[3], p[4], 0 };
                    out[o++] = (wchar_t) strtol(hex, NULL, 16);
                    p += 4;
                } else if (*p == 't') out[o++] = L'\t';
                else out[o++] = (wchar_t) (unsigned char) *p;
            } else {
                out[o++] = (wchar_t) c;
            }
        }
        out[o] = 0;
        found = o > 0;
    }
    fclose(f);
    return found;
}

/* 1 when the Java of this javaw.exe has java.desktop: its <home>\release MODULES line lists it, or (when
 * missing_ok) there is no release file. */
static int has_desktop(const wchar_t *javaw, int missing_ok) {
    wchar_t home[LONG_PATH];
    _snwprintf(home, LONG_PATH, L"%ls", javaw);
    home[LONG_PATH - 1] = 0;
    parent(home);
    parent(home);
    wcsncat(home, L"\\release", LONG_PATH - wcslen(home) - 1);
    FILE *f = _wfopen(home, L"rb");
    if (!f) return missing_ok;
    char line[8192];
    int found = 0;
    while (!found && fgets(line, sizeof line, f))
        found = strncmp(line, "MODULES", 7) == 0 && strstr(line, "java.desktop") != NULL;
    fclose(f);
    return found;
}

static int bitwig_seen; /* a Bitwig's Java was found, even one without java.desktop */

/* jre\bin\javaw.exe next to a Bitwig Studio.exe; 1 when it exists and has java.desktop. */
static int java_beside(const wchar_t *bitwig_exe, wchar_t *java, size_t size) {
    wchar_t dir[LONG_PATH];
    wcsncpy(dir, bitwig_exe, LONG_PATH - 1);
    dir[LONG_PATH - 1] = 0;
    parent(dir);
    _snwprintf(java, size, L"%ls\\jre\\bin\\javaw.exe", dir);
    java[size - 1] = 0;
    if (!is_file(java)) return 0;
    bitwig_seen = 1;
    return has_desktop(java, 0);
}

/* A registry string value, quotes and a trailing ",<icon index>" removed; 1 when non-empty. */
static int reg_text(HKEY key, const wchar_t *name, wchar_t *out, DWORD chars) {
    DWORD type, bytes = (chars - 1) * sizeof(wchar_t);
    if (RegQueryValueExW(key, name, NULL, &type, (BYTE *) out, &bytes) != ERROR_SUCCESS || (type != REG_SZ && type != REG_EXPAND_SZ)) return 0;
    out[bytes / sizeof(wchar_t)] = 0;
    wchar_t *comma = wcsrchr(out, L',');
    if (comma && comma > wcsrchr(out, L'\\')) *comma = 0;
    wchar_t *s = out;
    while (*s == L' ' || *s == L'"') s++;
    if (*s == 0) return 0;
    memmove(out, s, (wcslen(s) + 1) * sizeof(wchar_t));
    wchar_t *q = wcschr(out, L'"');
    if (q) *q = 0;
    size_t n = wcslen(out);
    while (n > 0 && (out[n - 1] == L' ' || out[n - 1] == L'\\')) out[--n] = 0;
    return n > 0;
}

/* Numbers of a version ("6.1.10") compared; >0 when a is newer. */
static int version_cmp(const wchar_t *a, const wchar_t *b) {
    while (*a || *b) {
        long x = wcstol(a, (wchar_t **) &a, 10), y = wcstol(b, (wchar_t **) &b, 10);
        if (x != y) return x > y ? 1 : -1;
        while (*a && !iswdigit(*a)) a++;
        while (*b && !iswdigit(*b)) b++;
    }
    return 0;
}

/* The newest Bitwig Studio in the Uninstall keys (machine and user, 64- and 32-bit views) with Java beside it. */
static int java_from_registry(wchar_t *java, size_t size) {
    static const wchar_t *path = L"SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\Uninstall";
    HKEY roots[2] = { HKEY_LOCAL_MACHINE, HKEY_CURRENT_USER };
    REGSAM views[2] = { KEY_WOW64_64KEY, KEY_WOW64_32KEY };
    wchar_t best[LONG_PATH] = L"", best_version[64] = L"";
    for (int r = 0; r < 2; r++) for (int v = 0; v < 2; v++) {
        HKEY list;
        if (RegOpenKeyExW(roots[r], path, 0, KEY_READ | views[v], &list) != ERROR_SUCCESS) continue;
        wchar_t sub[256];
        for (DWORD i = 0;; i++) {
            DWORD len = 256;
            if (RegEnumKeyExW(list, i, sub, &len, NULL, NULL, NULL, NULL) != ERROR_SUCCESS) break;
            HKEY entry;
            if (RegOpenKeyExW(list, sub, 0, KEY_READ | views[v], &entry) != ERROR_SUCCESS) continue;
            wchar_t name[256], dir[LONG_PATH], exe[LONG_PATH], found[LONG_PATH], version[64] = L"";
            if (reg_text(entry, L"DisplayName", name, 256) && _wcsnicmp(name, L"Bitwig Studio", 13) == 0) {
                exe[0] = 0;
                if (reg_text(entry, L"InstallLocation", dir, LONG_PATH)) _snwprintf(exe, LONG_PATH, L"%ls\\Bitwig Studio.exe", dir);
                else if (reg_text(entry, L"DisplayIcon", dir, LONG_PATH) || reg_text(entry, L"UninstallString", dir, LONG_PATH)) {
                    parent(dir);
                    _snwprintf(exe, LONG_PATH, L"%ls\\Bitwig Studio.exe", dir);
                }
                exe[LONG_PATH - 1] = 0;
                reg_text(entry, L"DisplayVersion", version, 64);
                if (exe[0] && java_beside(exe, found, LONG_PATH) && (!best[0] || version_cmp(version, best_version) > 0)) {
                    wcscpy(best, found);
                    wcscpy(best_version, version);
                }
            }
            RegCloseKey(entry);
        }
        RegCloseKey(list);
    }
    if (!best[0]) return 0;
    wcsncpy(java, best, size - 1);
    java[size - 1] = 0;
    return 1;
}

/* %LOCALAPPDATA%\PatchbayLauncher\jre\bin\javaw.exe (Platform.data() on the Java side); 1 when it exists. */
static int private_java(wchar_t *java, size_t size) {
    wchar_t base[LONG_PATH];
    if (!env(L"LOCALAPPDATA", base, LONG_PATH)) return 0;
    _snwprintf(java, size, L"%ls\\PatchbayLauncher\\jre\\bin\\javaw.exe", base);
    java[size - 1] = 0;
    return is_file(java);
}

static int find_java(wchar_t *java, size_t size) {
    wchar_t buf[LONG_PATH], file[LONG_PATH];
    if (env(L"PATCHBAY_LAUNCHER_JAVA", buf, LONG_PATH) && is_file(buf)) {
        wcsncpy(java, buf, size - 1);
        java[size - 1] = 0;
        return 1;
    }
    if (env(L"LOCALAPPDATA", buf, LONG_PATH)) {
        _snwprintf(file, LONG_PATH, L"%ls\\BML\\bml.properties", buf);
        file[LONG_PATH - 1] = 0;
        wchar_t chosen[LONG_PATH];
        if (bitwig_from_properties(file, chosen, LONG_PATH) && java_beside(chosen, java, size)) return 1;
    }
    if (java_from_registry(java, size)) return 1;
    if (env(L"ProgramFiles", buf, LONG_PATH)) {
        _snwprintf(file, LONG_PATH, L"%ls\\Bitwig Studio\\Bitwig Studio.exe", buf);
        file[LONG_PATH - 1] = 0;
        if (java_beside(file, java, size)) return 1;
    }
    if (env(L"JAVA_HOME", buf, LONG_PATH)) {
        _snwprintf(java, size, L"%ls\\bin\\javaw.exe", buf);
        java[size - 1] = 0;
        if (is_file(java) && has_desktop(java, 0)) return 1;
    }
    if (SearchPathW(NULL, L"javaw.exe", NULL, (DWORD) size, java, NULL) && has_desktop(java, 1)) return 1;
    return private_java(java, size);
}

/* An append-only handle to the launcher's log for the child's output; INVALID_HANDLE_VALUE when it can't be made. */
static HANDLE open_log(void) {
    wchar_t base[LONG_PATH], path[LONG_PATH];
    if (!env(L"LOCALAPPDATA", base, LONG_PATH)) return INVALID_HANDLE_VALUE;
    _snwprintf(path, LONG_PATH, L"%ls\\PatchbayLauncher", base);
    CreateDirectoryW(path, NULL);
    _snwprintf(path, LONG_PATH, L"%ls\\PatchbayLauncher\\logs", base);
    CreateDirectoryW(path, NULL);
    _snwprintf(path, LONG_PATH, L"%ls\\PatchbayLauncher\\logs\\launcher.log", base);
    path[LONG_PATH - 1] = 0;
    SECURITY_ATTRIBUTES sa = { sizeof sa, NULL, TRUE };
    return CreateFileW(path, FILE_APPEND_DATA, FILE_SHARE_READ | FILE_SHARE_WRITE, &sa, OPEN_ALWAYS, FILE_ATTRIBUTE_NORMAL, NULL);
}

/* Downloads the Temurin 21 JRE into %LOCALAPPDATA%\PatchbayLauncher\jre (via jre.part, then a rename) with
 * PowerShell, output to the log; 1 when it ran fine. The path comes from $env:LOCALAPPDATA, so no quoting issues. */
static int download_java(void) {
    static wchar_t cmd[] = L"powershell.exe -NoProfile -NonInteractive -ExecutionPolicy Bypass -Command \""
        L"$ErrorActionPreference='Stop';$ProgressPreference='SilentlyContinue';"
        L"[Net.ServicePointManager]::SecurityProtocol='Tls12';"
        L"$d=Join-Path $env:LOCALAPPDATA 'PatchbayLauncher';$z=Join-Path $d 'jre.zip';$t=Join-Path $d 'jre.tmp';"
        L"$p=Join-Path $d 'jre.part';$j=Join-Path $d 'jre';New-Item -ItemType Directory -Force $d|Out-Null;"
        L"Remove-Item $t,$p -Recurse -Force -ErrorAction SilentlyContinue;"
        L"Invoke-WebRequest -UseBasicParsing 'https://api.adoptium.net/v3/binary/latest/21/ga/windows/x64/jre/hotspot/normal/eclipse' -OutFile $z;"
        L"Expand-Archive $z $t -Force;$s=@(Get-ChildItem $t -Directory);if($s.Count -ne 1){throw 'unexpected zip layout'};"
        L"Move-Item $s[0].FullName $p;Remove-Item $z,$t -Recurse -Force;"
        L"Remove-Item $j -Recurse -Force -ErrorAction SilentlyContinue;Rename-Item $p 'jre'\"";
    STARTUPINFOW si;
    PROCESS_INFORMATION pi;
    ZeroMemory(&si, sizeof si);
    si.cb = sizeof si;
    HANDLE log = open_log();
    if (log != INVALID_HANDLE_VALUE) {
        si.dwFlags = STARTF_USESTDHANDLES;
        si.hStdOutput = log;
        si.hStdError = log;
    }
    DWORD code = 1;
    if (CreateProcessW(NULL, cmd, NULL, NULL, log != INVALID_HANDLE_VALUE, CREATE_NO_WINDOW, NULL, NULL, &si, &pi)) {
        if (WaitForSingleObject(pi.hProcess, 15 * 60 * 1000) != WAIT_OBJECT_0) TerminateProcess(pi.hProcess, 1);
        GetExitCodeProcess(pi.hProcess, &code);
        CloseHandle(pi.hThread);
        CloseHandle(pi.hProcess);
    }
    if (log != INVALID_HANDLE_VALUE) CloseHandle(log);
    return code == 0;
}

int WINAPI wWinMain(HINSTANCE h, HINSTANCE prev, PWSTR args, int show) {
    (void) h; (void) prev; (void) args; (void) show;
    wchar_t exe[LONG_PATH], dir[LONG_PATH], jar[LONG_PATH], java[LONG_PATH];
    DWORD n = GetModuleFileNameW(NULL, exe, LONG_PATH);
    if (n == 0 || n >= LONG_PATH) return 1;
    wcscpy(dir, exe);
    parent(dir);
    _snwprintf(jar, LONG_PATH, L"%ls\\app\\launcher.jar", dir);
    jar[LONG_PATH - 1] = 0;
    if (!is_file(jar)) {
        fail(L"Brakuje pliku app\\launcher.jar obok programu.\n\nRozpakuj cały plik ZIP do jednego folderu i uruchom fatyzzz Launcher.exe stamtąd (nie z podglądu ZIP).",
             L"Die Datei app\\launcher.jar fehlt neben dem Programm.\n\nEntpacke die ganze ZIP-Datei in einen Ordner und starte fatyzzz Launcher.exe von dort (nicht aus der ZIP-Vorschau).",
             L"Le fichier app\\launcher.jar est absent à côté du programme.\n\nDécompressez tout le fichier ZIP dans un dossier et lancez fatyzzz Launcher.exe depuis celui-ci (pas depuis l'aperçu du ZIP).",
             L"app\\launcher.jar is missing next to the program.\n\nUnpack the whole ZIP file into one folder and start fatyzzz Launcher.exe from there (not from the ZIP preview).");
        return 2;
    }
    if (!find_java(java, LONG_PATH) && !(download_java() && private_java(java, LONG_PATH))) {
        if (bitwig_seen) {
            fail(L"Java dołączona do Bitwig Studio 6.2 nie obsługuje okien (brak modułu java.desktop), więc fatyzzz Launcher spróbował pobrać Javę 21 i to się nie udało.\n\nZainstaluj Javę 21 (np. Eclipse Temurin z adoptium.net) albo ustaw zmienną środowiskową PATCHBAY_LAUNCHER_JAVA na pełną ścieżkę do javaw.exe. Potem uruchom launcher ponownie.",
                 L"Die Java von Bitwig Studio 6.2 hat keine Fensterunterstützung (Modul java.desktop fehlt). fatyzzz Launcher hat versucht, Java 21 herunterzuladen, das ist fehlgeschlagen.\n\nInstalliere Java 21 (z. B. Eclipse Temurin von adoptium.net) oder setze die Umgebungsvariable PATCHBAY_LAUNCHER_JAVA auf den vollen Pfad von javaw.exe. Starte den Launcher dann neu.",
                 L"Le Java fourni avec Bitwig Studio 6.2 ne gère pas les fenêtres (module java.desktop absent). fatyzzz Launcher a essayé de télécharger Java 21, sans succès.\n\nInstallez Java 21 (par ex. Eclipse Temurin sur adoptium.net) ou définissez la variable d'environnement PATCHBAY_LAUNCHER_JAVA sur le chemin complet de javaw.exe. Relancez ensuite le launcher.",
                 L"The Java that comes with Bitwig Studio 6.2 has no desktop support (no java.desktop module), so fatyzzz Launcher tried to download Java 21, and that failed.\n\nInstall Java 21 (for example Eclipse Temurin from adoptium.net), or set the environment variable PATCHBAY_LAUNCHER_JAVA to the full path of javaw.exe. Then start the launcher again.");
            return 3;
        }
        fail(L"Nie znaleziono Bitwig Studio.\n\nfatyzzz Launcher działa na Javie wbudowanej w Bitwig Studio. Zainstaluj Bitwig Studio w zwykłym miejscu (np. C:\\Program Files\\Bitwig Studio) albo ustaw zmienną środowiskową PATCHBAY_LAUNCHER_JAVA na pełną ścieżkę do javaw.exe, np. D:\\Bitwig Studio\\jre\\bin\\javaw.exe. Potem uruchom launcher ponownie.",
             L"Bitwig Studio wurde nicht gefunden.\n\nfatyzzz Launcher läuft mit der Java von Bitwig Studio. Installiere Bitwig Studio am üblichen Ort (z. B. C:\\Program Files\\Bitwig Studio) oder setze die Umgebungsvariable PATCHBAY_LAUNCHER_JAVA auf den vollen Pfad von javaw.exe, z. B. D:\\Bitwig Studio\\jre\\bin\\javaw.exe. Starte den Launcher dann neu.",
             L"Bitwig Studio est introuvable.\n\nfatyzzz Launcher utilise le Java fourni avec Bitwig Studio. Installez Bitwig Studio à l'emplacement habituel (par ex. C:\\Program Files\\Bitwig Studio) ou définissez la variable d'environnement PATCHBAY_LAUNCHER_JAVA sur le chemin complet de javaw.exe, par ex. D:\\Bitwig Studio\\jre\\bin\\javaw.exe. Relancez ensuite le launcher.",
             L"Bitwig Studio wasn't found.\n\nfatyzzz Launcher runs on the Java that comes with Bitwig Studio. Install Bitwig Studio in the usual place (for example C:\\Program Files\\Bitwig Studio), or set the environment variable PATCHBAY_LAUNCHER_JAVA to the full path of javaw.exe, for example D:\\Bitwig Studio\\jre\\bin\\javaw.exe. Then start the launcher again.");
        return 3;
    }
    static wchar_t cmd[3 * LONG_PATH + 128];
    _snwprintf(cmd, sizeof cmd / sizeof cmd[0], L"\"%ls\" \"-Dlauncher.exe=%ls\" -jar \"%ls\"", java, exe, jar);
    cmd[sizeof cmd / sizeof cmd[0] - 1] = 0;

    STARTUPINFOW si;
    PROCESS_INFORMATION pi;
    ZeroMemory(&si, sizeof si);
    ZeroMemory(&pi, sizeof pi);
    si.cb = sizeof si;
    HANDLE log = open_log();
    BOOL inherit = FALSE;
    if (log != INVALID_HANDLE_VALUE) {
        si.dwFlags = STARTF_USESTDHANDLES;
        si.hStdInput = NULL;
        si.hStdOutput = log;
        si.hStdError = log;
        inherit = TRUE;
    }
    if (!CreateProcessW(java, cmd, NULL, NULL, inherit, CREATE_NO_WINDOW, NULL, dir, &si, &pi)) {
        wchar_t msg[LONG_PATH + 256];
        _snwprintf(msg, sizeof msg / sizeof msg[0], L"Java could not be started (error %lu):\n%ls", GetLastError(), java);
        msg[sizeof msg / sizeof msg[0] - 1] = 0;
        MessageBoxW(NULL, msg, L"fatyzzz Launcher", MB_OK | MB_ICONERROR);
        if (log != INVALID_HANDLE_VALUE) CloseHandle(log);
        return 4;
    }
    CloseHandle(pi.hThread);
    CloseHandle(pi.hProcess);
    if (log != INVALID_HANDLE_VALUE) CloseHandle(log);
    return 0;
}
