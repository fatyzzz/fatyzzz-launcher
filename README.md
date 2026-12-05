<p align="center"><img src="icon/fatyzzz-launcher.svg" width="128" alt="fatyzzz Launcher icon"></p>

# fatyzzz Launcher

A desktop app for macOS, Windows and Linux that installs and updates [Patchbay](https://github.com/shaboogen-dev/Patchbay) (BML, the mod loader for Bitwig Studio), gets mods, devices and themes from GitHub, and starts Bitwig with your mods, with no Terminal.

It is a fork of [Patchbay Launcher](https://github.com/arius77R/patchbay-launcher) by Marius R. It is not made by the authors of Patchbay, of the mods it downloads, or by Bitwig GmbH. Questions and problems go to this repository's [Issues](https://github.com/fatyzzz/fatyzzz-launcher/issues). Found a bug? Please [report it](https://github.com/fatyzzz/fatyzzz-launcher/issues); [pull requests](https://github.com/fatyzzz/fatyzzz-launcher/pulls) are welcome.

<p align="center"><img src="docs/screenshots/my-gear.png" width="820" alt="My gear, Mods: installed mods in a table with on/off switches, category, version, source and requirements; details of the selected mod on the right"></p>

## Download

**[Latest release](https://github.com/fatyzzz/fatyzzz-launcher/releases/latest)**

Bitwig Studio must be installed: the launcher runs on the Java that comes with Bitwig.

| System | File | Install |
|---|---|---|
| macOS | `fatyzzz-Launcher-<version>-macos.zip` | Unzip and drag `fatyzzz Launcher.app` to Applications. |
| Windows 10 / 11, 64-bit | `fatyzzz-Launcher-<version>-windows.zip` | Unzip and start `fatyzzz Launcher\fatyzzz Launcher.exe`. |
| Linux x64 (beta) | `fatyzzz-Launcher-<version>-linux.tar.gz` | `tar -xzf` it and run `fatyzzz-Launcher/fatyzzz-launcher`. Needs Bitwig from bitwig.com (`/opt/bitwig-studio`); with Bitwig from Flathub, install a Java 21 runtime. On ARM Linux the launcher downloads published maps; building maps there isn't supported yet. |

The app is not signed, so the system asks once:

- **macOS:** if it says the app can't be opened, go to **System Settings → Privacy & Security** and click **Open Anyway**.
- **Windows:** on the SmartScreen window click **More info → Run anyway**. If Windows Security quarantines the launcher or Patchbay (a false positive), restore it in **Virus & threat protection → Protection history → Actions → Restore**, and add the `fatyzzz Launcher` folder and `%LOCALAPPDATA%\PatchbayLauncher` under **Manage settings → Exclusions**.

## Features

- **My gear:** what you have installed (mods, devices, themes): switch on and off, update, uninstall, see problems and requirements.
- **Browse:** everything your sources offer as a store, with categories, author, status and search filters, sorting, and one-click install with a SHA-256 check and the mods it needs.
- **Compatibility:** each mod is checked against your Bitwig version the way Patchbay does it.
- **Devices and themes:** `.bwdevice`, `.bwmodulator` and `.bwmodule` files picked for your Bitwig, and `.bte` colour themes for Patchbay with a preview.
- **Patchbay (BML):** install, update and switch versions in Settings; your mods move to the new version.
- **Start Bitwig** from the launcher, with mods prepared ahead for a faster start, and a mod check (Doctor) that finds the mod behind a problem.
- **Updates itself** with one click when a new release is out.
- **Dark and light look,** English, Deutsch and Français, and a built-in [guide](docs/GUIDE.md).

| Browse | Devices |
|---|---|
| ![Browse, Mods: mod cards filtered by the Arranger category and Not installed, with details of the selected mod](docs/screenshots/browse.png) | ![Browse, Devices: device cards with pictures, a Recommended strip and details of the selected device](docs/screenshots/devices.png) |
| **Themes** | **Sources** |
| ![Browse, Themes: colour themes with previews](docs/screenshots/themes.png) | ![Sources: active GitHub repositories for Patchbay, mods and devices, with on/off switches](docs/screenshots/sources.png) |
| **Settings** | **Light look** |
| ![Settings, Patchbay (BML): version picker and what's new in the installed Patchbay](docs/screenshots/settings.png) | ![Browse, Mods in the light look, searching for fatyzzz mods](docs/screenshots/light.png) |

## Sources

The launcher reads GitHub releases and repositories. Built in:

- Patchbay: [fatyzzz/Patchbay](https://github.com/fatyzzz/Patchbay) (a faster build of [shaboogen-dev/Patchbay](https://github.com/shaboogen-dev/Patchbay))
- Mods: [fatyzzz/fatyzzz-tools](https://github.com/fatyzzz/fatyzzz-tools), [shaboogen-dev/Mods](https://github.com/shaboogen-dev/Mods), [polarity/bitwig-mods](https://github.com/polarity/bitwig-mods)
- Devices: [polarity/bitwig-devices](https://github.com/polarity/bitwig-devices)
- Themes: [csabacsaba/bw6themes](https://github.com/csabacsaba/bw6themes)

In **Sources** you can switch them off and add your own repositories, find more by topic (`patchbay-mod`, `patchbay-devices`, `patchbay-themes`) or from the recommended list [arius77R/bitwig-mods-list](https://github.com/arius77R/bitwig-mods-list). Mod authors: see [Publishing mods](docs/PUBLISHING.md) for the layout the launcher expects.

Without a token GitHub's API allows 60 requests an hour; most lists are read from GitHub's pages, which have no limit. An optional token (Settings, `GITHUB_TOKEN` / `GH_TOKEN`, or a signed-in `gh`) raises it to 5000 and is sent only to api.github.com.

Data is kept in `~/Library/Application Support/PatchbayLauncher/` (macOS), `%LOCALAPPDATA%\PatchbayLauncher\` (Windows) or `~/.local/share/PatchbayLauncher/` (Linux).

## Building from source

Requires JDK 21; a JDK 22 or newer, if found, also builds the macOS title bar code. MinGW-w64 (`x86_64-w64-mingw32-gcc`) is optional, for the Windows `.exe`.

```sh
./build.sh                               # build/launcher.jar and the macOS, Windows and Linux packages
macos/build-dmg.command                  # on a Mac, after build.sh: the .dmg
java -jar build/launcher.jar --selftest  # prints SELFTEST_OK
test/shots.sh                            # screenshots of every page to build/shots/
```

The app is plain Java Swing (`src/`); `Platform.java` holds what differs between systems. `macos/`, `windows/` and `linux/` hold the app bundle, the `.exe` starter and the start script.

## Credits

- [Patchbay Launcher](https://github.com/arius77R/patchbay-launcher) by Marius R (arius77R), which this app is forked from.
- [Patchbay / BML](https://github.com/shaboogen-dev/Patchbay) by shaboogen, the mod loader it installs.
- Fonts: [Lato](https://www.latofonts.com/) and [JetBrains Mono](https://www.jetbrains.com/lp/mono/), SIL Open Font License 1.1.

Bitwig and Bitwig Studio are trademarks of Bitwig GmbH.

## License

[MIT](LICENSE)
