fatyzzz Launcher 1.0.14 for Linux (beta)
========================================

Installs, updates and starts Patchbay (the mod loader for Bitwig Studio) and
downloads mods and devices. Unofficial: not made by Bitwig GmbH or Patchbay's authors.

Linux support is new: Patchbay's own Linux build is a pre-release for testers
too. Please report what works and what doesn't (see Support below).

Requirements
- Linux x64
- Bitwig Studio (6.0 – 6.1.4, what Patchbay for Linux supports) installed from bitwig.com (.deb, in /opt/bitwig-studio).
  The launcher and Patchbay run on the Java that comes with it.
- Bitwig from Flathub keeps its Java inside the Flatpak, where the launcher can't
  reach it. Then install a Java 21 runtime with desktop support (for example
  openjdk-21-jre, not "headless"), or set PATCHBAY_LAUNCHER_JAVA to one.

Install
1. Unpack the archive anywhere, for example into your home folder:
     tar -xzf fatyzzz-Launcher-1.0.14-linux.tar.gz
2. Start it: double-click "fatyzzz-launcher" in the folder (choose "Run" if
   asked), or in a terminal:
     ./fatyzzz-Launcher/fatyzzz-launcher
3. The first time, the launcher offers to add itself to the applications menu.
4. In the Patchbay section pick a version and click "Install".

Icon
- The menu entry the launcher adds uses one 256 px picture. The folder icons/hicolor
  has the icon in every size (16 to 512 px, sharp small ones) and as SVG. To install
  them for your desktop, for example for a menu entry of your own with
  Icon=fatyzzz-launcher:
     cp -r fatyzzz-Launcher/icons/hicolor ~/.local/share/icons/
     gtk-update-icon-cache -f -t ~/.local/share/icons/hicolor   (if your desktop has it)

Where things are
- Patchbay, mods and devices: ~/.local/share/PatchbayLauncher
- The launcher's log: ~/.local/share/PatchbayLauncher/logs/launcher.log
- Patchbay's own settings: ~/.config/bml
- Menu entry: ~/.local/share/applications/fatyzzz-launcher.desktop

Uninstall
- Delete the fatyzzz-Launcher folder, ~/.local/share/PatchbayLauncher and the
  menu entry above.

Good to know
- Mods only work when Bitwig is started from the Patchbay window with Load.
  Bitwig opened the usual way starts without mods.
- Mods and devices are code that runs inside Bitwig. Only add sources you trust.

Support
- fatyzzz Launcher is fatyzzz's fork of Patchbay Launcher by Marius R,
  separate from Patchbay. Please report problems with the launcher at
  https://github.com/fatyzzz/fatyzzz-launcher/issues
  (or "Report a problem" in the app), not to the authors of Patchbay.
