<p align="center"><img src="icon/fatyzzz-launcher.svg" width="128" alt="fatyzzz Launcher icon"></p>

# fatyzzz Launcher

A small desktop app for macOS, Windows and Linux that installs, updates and starts [Patchbay](https://github.com/shaboogen-dev/Patchbay), the mod loader for Bitwig Studio, without Terminal or a console window. It also downloads and updates mods, devices and themes from GitHub.

> **fatyzzz Launcher is fatyzzz's fork of [Patchbay Launcher](https://github.com/arius77R/patchbay-launcher), an unofficial project by [Marius R (arius77R)](https://github.com/arius77R).** It is a separate project from Patchbay: it is not made by the authors of Patchbay, the mods or the devices it downloads, nor by Bitwig GmbH. **Questions and problems with the launcher go to this repository's [Issues](../../issues)**, not to Patchbay. Bitwig and Bitwig Studio are trademarks of Bitwig GmbH.
>
> **Beta.** Patchbay itself is not at 1.0 yet and some of what the launcher relies on (release file names, the mods folder layout) may still change. The launcher will follow those changes.

<p align="center"><img src="docs/screenshots/mods.png" width="820" alt="Browse, Mods: categories, catalogue with checkboxes, status and details"></p>

## Download

Get the latest version from [Releases](../../releases):

| System | File | First start |
|---|---|---|
| macOS (tested on macOS 27.2 on Apple M6 and macOS 26 Tahoe on Intel) | `fatyzzz-Launcher-<version>-macos.dmg` | Drag the app to Applications. If macOS blocks it, open **System Settings → Privacy & Security** and click **Open Anyway**. |
| Windows 10 / 11, 64-bit (tested on Windows 10) | `fatyzzz-Launcher-<version>-windows.zip` | Unzip, open the `fatyzzz Launcher` folder and start `fatyzzz Launcher.exe`. If SmartScreen appears, click **More info → Run anyway**. |
| Linux x64 (**beta, testers wanted**) | `fatyzzz-Launcher-<version>-linux.tar.gz` | `tar -xzf` it, then run `fatyzzz-Launcher/fatyzzz-launcher`. The launcher offers to add itself to the applications menu. Needs Bitwig from bitwig.com (`/opt/bitwig-studio`); with Bitwig from Flathub, install a Java 21 runtime (not "headless"). |

The app is not signed (no Apple Developer ID, no Windows code-signing certificate), which is why the system asks once.

### If Windows Security blocks it

Windows Security (Defender) may wrongly flag the launcher or Patchbay: neither is signed, and both start Java and change program files when they update. If it quarantines or blocks them:

1. **Get it back:** Windows Security → **Virus & threat protection → Protection history**, open the entry and choose **Actions → Restore** (or **Allow on device**).
2. **Keep it from happening again:** Virus & threat protection → **Manage settings → Exclusions → Add or remove exclusions → Add an exclusion → Folder**, and add the `fatyzzz Launcher` folder and `%LOCALAPPDATA%\PatchbayLauncher` (where the launcher keeps Patchbay).
3. **If Ransomware protection is on** (Controlled folder access) and blocks saving: Virus & threat protection → **Ransomware protection → Allow an app through Controlled folder access**, and add `fatyzzz Launcher.exe` and Bitwig's `javaw.exe`.
4. **Smart App Control** (Windows 11) can also block an unsigned app. Turning it off (App & browser control → Smart App Control) is a last resort: on a Windows 11 without recent updates it can only be turned back on by reinstalling Windows.
5. **Report the false positive** to Microsoft at [microsoft.com/wdsi/filesubmission](https://www.microsoft.com/en-us/wdsi/filesubmission), so the next update stops flagging it.

**Requirement:** Bitwig Studio must be installed. The launcher runs on the Java that comes with Bitwig, so nothing else is needed.

## What it does

- **Patchbay:** lists Patchbay releases, downloads and unpacks the one for your system, carries your mods and themes over to the new version, keeps the previous version, and starts Patchbay. It notifies you when a new version is out. **Restore Patchbay's mods** puts back the frameworks that came with Patchbay if one was uninstalled.
- **My gear and Browse:** My gear lists what you have installed (mods, devices, themes) to switch on and off, update and uninstall; Browse lists everything your sources offer, with "+ get" on what you don't have yet. Both have the categories at the left and Show, Author, Sort and Search over the list.
- **Mods:** a catalogue from the mod repositories with checkboxes, "Tick all", "Update all" and details. Filter by Show, Author and Search; the **ON** and **OFF** keys under the list show only the switched-on or only the switched-off mods. It checks each mod against your Bitwig the way Patchbay does (with the map packs in the installed Patchbay), shows which mods won't run on your Bitwig and why, and lets you show only the ones that work. Mods are installed the same way as Patchbay's own **Add Mod…**, with a SHA-256 check and their required mods. The details show the mod's picture, its guide and the author's links.
- **Devices:** `.bwdevice`, `.bwmodulator` and `.bwmodule` files, picked for your Bitwig version, checked against GitHub and added to Patchbay's Device Folders. The same Show, Author, Search, ON and OFF as in Mods.
- **Themes:** `.bte` colour themes for Patchbay's **Framework: Themes**, with a preview, installed into the active Patchbay's `components/` folder. "Use this theme" picks it in Patchbay's settings (Patchbay must be closed); restart Bitwig from Patchbay to see it.
- **Sources:** built-in and your own GitHub repositories for Patchbay, mods, devices and themes; switch them on and off, add, edit, remove. **Source list** finds repositories by topic (`patchbay-mod`, `patchbay-devices`, `patchbay-themes`), **Recommended** shows the list in [arius77R/bitwig-mods-list](https://github.com/arius77R/bitwig-mods-list).
- **Updates itself:** shows when a new fatyzzz Launcher release is out and installs it with one click (from 0.9.3 on).
- **Connection and progress:** the status line under the list shows whether GitHub answers, is offline or holds requests back (with the time they come back); a thin line under it shows loading and how far an install got.
- **Look:** a dark graphite look with one orange accent, and a light one (Settings → Appearance).
- **Languages:** English, Deutsch, Français. Other system languages use English.
- **Guide:** the book icon on the top bar opens the guide in the app, offline. Read it here too: [Guide](docs/GUIDE.md).

| Patchbay | Devices |
|---|---|
| ![Patchbay section](docs/screenshots/patchbay.png) | ![Devices section](docs/screenshots/devices.png) |
| **Themes** | **Sources** |
| ![Themes section](docs/screenshots/themes.png) | ![Sources section](docs/screenshots/sources.png) |

Built-in sources: [shaboogen-dev/Patchbay](https://github.com/shaboogen-dev/Patchbay), [shaboogen-dev/Mods](https://github.com/shaboogen-dev/Mods), [polarity/bitwig-mods](https://github.com/polarity/bitwig-mods), [polarity/bitwig-devices](https://github.com/polarity/bitwig-devices), [csabacsaba/bw6themes](https://github.com/csabacsaba/bw6themes). The theme source is borrowed for now, mainly to test the Themes section (MIT licence; its author hasn't been asked yet, so thanks to csabacsaba), and may change.

Release lists are read from GitHub's own pages (the releases feed and each release's file list), which have no hourly limit; the few questions left for GitHub's API (a repository's file list, the topic search) are limited to 60 an hour without a token. An optional GitHub token (Settings, or `GITHUB_TOKEN` / `GH_TOKEN`, or the `gh` tool when signed in) raises that to 5000; it is sent to api.github.com only. The status line says when GitHub can't be reached or the limit is used up.

## For mod authors

The launcher finds mods in GitHub releases on its own, but only in repositories that follow one layout: one `<mod-id>-<version>.zip` per mod for every system, the same `mod.json` in the repository at `<mod-id>/mod.json`, and a mod name that starts with a category from a fixed list, for example `Arranger: Add Automation Points`. [shaboogen-dev/Mods](https://github.com/shaboogen-dev/Mods) and [polarity/bitwig-mods](https://github.com/polarity/bitwig-mods) already work this way.

Full rules, the list of categories, a checklist and a ready-made prompt for an AI agent: [Publishing mods](docs/PUBLISHING.md).

## Where it keeps things

| | macOS | Windows | Linux |
|---|---|---|---|
| Patchbay versions, devices, cache, settings | `~/Library/Application Support/PatchbayLauncher/` | `%LOCALAPPDATA%\PatchbayLauncher\` | `~/.local/share/PatchbayLauncher/` |
| Patchbay's own settings (read and updated) | `~/Library/Application Support/BML/` | `%LOCALAPPDATA%\BML\` | `~/.config/bml/` |

## Fonts

The launcher bundles [Lato](https://www.latofonts.com/) and [JetBrains Mono](https://www.jetbrains.com/lp/mono/), both under the SIL Open Font License 1.1 (`res/fonts/`).

## Building

Requires JDK 21. MinGW-w64 (`x86_64-w64-mingw32-gcc`) is optional, for the Windows `.exe`.

```sh
./build.sh                    # build/launcher.jar, macOS .zip, Linux .tar.gz, Windows .zip
macos/build-dmg.command       # on a Mac, after build.sh: build/…-macos.dmg
```

| Folder | Contents |
|---|---|
| `src/` | The app (Java Swing, only `java.base` and `java.desktop`). `Platform.java` holds everything that differs between macOS and Windows. |
| `macos/app/` | The `.app` bundle without `launcher.jar`; its start script finds Java inside `Bitwig Studio.app`. |
| `macos/dmg/` | Disk image background and install note. |
| `linux/` | The Linux start script (finds Java the way Patchbay's `loader/platform.sh` does, Bitwig's own first) and its README. |
| `windows/` | `fatyzzz Launcher.exe` source (C): finds `javaw.exe` from Bitwig the way Patchbay's `find-java.cmd` does, then starts `app\launcher.jar` without a console. |
| `icon/` | The app icon (SVG). |
| `test/fixtures/` | Sample GitHub API responses for the offline self-test. |

Offline self-test (also needs a Patchbay release ZIP and a few mod ZIPs in the fixtures folder):

```sh
java -Dlauncher.data=<empty dir> -Dlauncher.bmlsettings=<empty dir> \
     -jar build/launcher.jar --selftest <BML zip> <version> test/fixtures
```

Add `-Dlauncher.os=mac`, `windows` or `linux` (with that system's Patchbay ZIP) to test each system's code paths on any system.

## License

[MIT](LICENSE)
