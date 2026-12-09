# Changelog

## 1.0.22

- **No false alarm after quitting Bitwig.** Closing Bitwig in its first minute showed "Bitwig closed right after starting" and named mods from errors they had logged earlier. The launcher now reads the end of Bitwig's log: when Bitwig shut down normally there is no message.

## 1.0.21

- **Starts with Bitwig 6.2 Beta 1 installed.** Bitwig 6.2's own Java has no desktop part, so the launcher's window couldn't open on it. The launcher now skips such a Java: on macOS it takes a Java 22 or newer from Bitwig, JAVA_HOME, the system or Homebrew, else downloads Eclipse Temurin 25 once (about 50 MB); on Windows the same with a downloaded Temurin 21.
- **Mods are prepared and Bitwig starts on 6.2 Beta 1.** Patchbay looks for a Java with a desktop part too and found none there ("Java 21+ not found"). The launcher now hands Patchbay the Java it runs on (macOS and Linux).

## 1.0.20

- **Pick which Bitwig the mods run with.** With more than one Bitwig Studio installed (for example 6.1.10 and a 6.2 beta), the menu beside Start Bitwig lists them, the one in use ticked. Picking another one switches Patchbay, the map and the mod list to it. On macOS the launcher looks for `Bitwig Studio*.app` in Applications (also one folder down), on Windows in the installed programs, on Linux in `/opt/bitwig-studio*`.
- **The mod list follows a changed Bitwig.** After "Change Bitwig location…" the list now shows at once which mods run on that Bitwig.

## 1.0.19

- **Ready map for Bitwig 6.2 Beta 1.** The launcher now finds the published 6.2 Beta 1 map pack (its version has spaces in the name, so the download was looked up under the wrong name and the map was built on your computer instead).
- **Mods with a build for a newer Bitwig.** A mod can ship extra builds in `variants/<build>/` (for example one for Bitwig 6.2 Beta 1 next to its 6.1 build). The list now counts them, so such a mod shows as available on 6.2 instead of "can't run", both installed and before install.
- **Better maps for new Bitwig versions.** The bundled automap is the current one: it also translates methods whose return type became a subtype and recovers more renamed members, so more mods work on a Bitwig without an official map yet. It also confirms a weak superclass match through its subclasses and tells apart members of the same shape by what they call, which lets Notifications and the mods that need it load on 6.2 Beta 1.

## 1.0.18

- **Clicks no longer need repeating.** The lists in the side panel (All, Favourites, the categories…), the stars, the switches and Install / Update keys in the rows and the repositories in Sources now take a click even when the pointer moves a few pixels between press and release, which a trackpad press often does. Before, such a click was silently dropped and had to be made again.

## 1.0.17

- **New versions of the launcher and of Patchbay show at once.** Their releases are always read straight from GitHub, not from the hourly index, so a new version no longer waits up to an hour to be offered.

## 1.0.16

- **Re-packed Bitwig jars get the official map.** A bitwig.jar that says the same version as an official release but was re-packed or patched (so its checksum differs) now uses that release's official map, laid over the jar, instead of a map built from scratch that lost symbols. On a re-packed 6.1 for Windows, 63 of 66 mods load again instead of 5. A map the launcher built earlier for such a jar is replaced, and it is only removed once the new one is in place.
- **Mods that can't load are shown in a tidy list.** In the launcher's own colours and scrollable when there are many: one line per mod with Patchbay's reason, the Bitwig version once at the top, and mods that only fail because a helper they need fails listed under that helper. Hover over a mod or click it for the full text. You can switch them off and start Bitwig, only switch them off, or leave them.

## 1.0.15

- **Lists no longer use up GitHub's hourly limit.** Mods, Devices, Themes and the Sources cards now come from one index file that fatyzzz tools rebuilds every hour and publishes as a release download, which GitHub doesn't count against its limit. A cold start made about 40 API requests before and makes none now, and Browse fills in about half the time. Sources you added that aren't in the index, and every source when the index can't be had or is more than six hours old, are read from GitHub as before.
- **Answers GitHub already gave are only checked again.** Each remaining GitHub request sends the kept answer's ETag and date, so an unchanged answer costs nothing against the limit.

## 1.0.14

- **Picking a repository in Sources is instant.** A click in Source list or Recommended only marks the row and fills the card beside it; before, both lists and both cards were built again on every click and once more when GitHub answered.
- **Repository cards are ready before you click.** What each card shows (author, description, last change, licence, stars, what it holds) is kept on disk, shown at once on the next start and refreshed in the background after a day or a Refresh, using at most half of GitHub's hourly requests.
- **Source switches flip at once.** The switch slides in place, Patchbay's other source slides off with it, and the other sections reload once, a moment after the last flip, so fast clicks are no longer lost.

## 1.0.13

- **Change Bitwig location… is always in the start menu.** The small arrow beside Start Bitwig now offers it on every system, with the current Bitwig path as its tooltip; Settings has the same entry. The chosen Bitwig is checked (its bitwig.jar must be there) and kept in Patchbay's settings and the launcher's own.
- **Windows: Bitwig is found through the installed programs list.** After the Bitwig you chose, the launcher and its starter look it up in Windows' list of installed programs, then in Program Files. If it isn't there, the launcher asks you to select it instead of stopping, and the starter's message names PATCHBAY_LAUNCHER_JAVA.

## 1.0.12

- **Works with stock Patchbay maps for a re-packed Bitwig.** Patchbay picks a map only by the exact hash of bitwig.jar, so a re-packed or patched jar of a mapped Bitwig found no map. When its classes are those of the mapped build, the launcher now makes a local copy of that build's map (official first) named for your jar, checks it the way Patchbay does and puts it next to the original; copies that no longer fit are removed. If the classes differ, the map is built from your jar as before.
- **The map check matches Patchbay's.** "Map available" now means a map names your jar's hash, as Patchbay itself checks, so the launcher works with stock Patchbay as well as ours.

## 1.0.11

- **Maps are built from official maps only.** A map built on your computer now always starts from the nearest official Patchbay map for your platform, never from one of the launcher's own maps: building on top of a built map added its mistakes to the new ones.
- **An official map replaces the launcher's.** When Patchbay has an official map for your Bitwig (imported on its Maps page, say), the launcher's own map for that Bitwig is removed and none is downloaded or built: Patchbay stops when two maps fit one Bitwig.

## 1.0.10

- **Find the faulty mod starts without mods first.** If Bitwig closes even then, a mod isn't the cause: the search stops and shows the line of Bitwig's log that says why, with Copy details and Open the log. If Bitwig still closes after the found mod is switched off, the launcher says the problem may be in more than one mod or outside the mods instead of starting over.
- **README:** ARM Linux downloads published maps (building them there isn't supported yet), and a pointer to Issues and pull requests.

## 1.0.9

- **Fixed: Find the faulty mod started over instead of going on.** When Bitwig closed right after a step's start, the launcher offered a new search; now that counts as the problem showing up in that half, and the search goes on with it.

## 1.0.8

- **Mod check on Windows:** the check of your switched-on mods (after the launcher gets a map by itself, from the Start menu's Check mods with this Bitwig, and the preparing ahead that makes Start faster) now runs on Windows too, the way BML's own Windows scripts run its preparer. A mod that can't load with your Bitwig shows as such before you press Start.
- **Windows: no false "Patchbay is open"** while the launcher's own check runs: only Patchbay's window counts, as on macOS and Linux.

## 1.0.7

- **Mods checked against a new map:** after the launcher gets a map by itself, BML prepares your switched-on mods with it in the background, so a mod that can't load with your Bitwig shows as such before you press Start (macOS and Linux). Start doesn't wait for it.
- **Map progress on every page:** a thin line under the top bar runs while a map is got or checked, wherever you are.
- **Readable map errors:** long paths in the error are cut in the middle, the full text is in the tooltip, and Copy details puts it on the clipboard.
- **Windows and Linux:** the new map folder is renamed again if Windows holds it for a moment; on Linux other than x86-64 the launcher says it can only download a published map, not build one.

## 1.0.6

- **No more false "Not compatible" on a new Bitwig:** when Patchbay has no map for the installed Bitwig (6.1.10, say), the launcher now gets one right away in the background, our published map or one built here from your Bitwig, instead of waiting for Start. Meanwhile the mod details say the map is being got rather than "Not compatible, update Patchbay or Bitwig", and a missing map no longer counts as a problem or hides mods in Browse. If getting it fails, the details show why, with a Get a map key.

## 1.0.5

- **Theme card picture offline:** when a theme's picture can't be downloaded, the details card shows none instead of the previous theme's picture.

## 1.0.4

- **Menu hover no longer sticks:** a menu line the pointer left kept its lit box, and a drop-down list kept the line under the pointer marked. Both clear now. The click that closes a menu no longer opens it again, and the Start, Status and Category menus use the launcher's menu look.
- **No false "Patchbay is open":** only Patchbay's own window counts, not BML's preparer that uses the same jar. Start no longer waits on the Patchbay release check, mod changes made while a start prepares stay counted, and a cancelled save dialog stops the restart.
- **Steadier lists:** My gear keeps its selection and scroll while the list refreshes in the background; row and card hover follows a scroll or a refilter; Browse keeps a ticked category during a search and retries pictures that failed offline.
- **Devices and Themes:** the problems banner counts what the list shows, the card switch no longer flickers or stays wrong when a change is refused, the offline note stays after Refresh, and devices that did download are registered when a batch install fails.
- **German and French:** about 60 texts that were still English (Start Bitwig, the tabs, the start menu, the start and crash messages) are translated, and the words are the same throughout. Messages and the guide no longer mention the removed Patchbay tab and Load button.
- **Smaller fixes:** a window rebuilt for a new language or look keeps pending changes and the fetched releases; Cmd+Q saves the window size; restoring a backup confirms it; clicked keys don't keep the focus ring; the light scroll bar and empty check boxes are easier to see.

## 1.0.3

- **Maps for any Bitwig, built in seconds:** when Patchbay has no map for your Bitwig, Start Bitwig offers to get one. The launcher downloads a ready map from github.com/fatyzzz/fatyzzz-tools (release "maps": macOS 6.1.5, 6.1.6, 6.1.8 to 6.1.10, Windows and Linux 6.1 to 6.1.10); if there is none for your build, it builds one on your computer from your own bitwig.jar with automap, which now ships inside the launcher (about 10 seconds). Names automap isn't sure of are left out, so a mod piece is reported missing instead of loading wrong code. The new map is checked with Patchbay's own preparation before Bitwig starts.
- **Better maps from the kept jar:** the launcher keeps Bitwig's jar of each version you had; when the map's own Bitwig is among them, the new map is built from both versions' code.
- **Build a map for this Bitwig** in Settings → Patchbay (BML).
- **The map is picked from Bitwig's jar, as Patchbay does:** by the jar's SHA-256, then its revision, then the exact version when it has a patch number (6.1.7, not 6.1). An early-access build with a released version's number is no longer taken as supported. Settings shows what was matched, e.g. "Bitwig 6.1.7 (revision f60090b5), map macos-6.1.7-map1".
- **The maps release is not read as mods** in the mod lists.

## 1.0.2

- **Lists from the last run at once:** Browse and My gear show the mods, devices and themes fetched last time right away and refresh them from GitHub in the background, keeping the selection, scroll, filters and sort. Offline, the kept list stays with a note saying when it is from. A kept list is dropped when the sources change.
- **App mark in the top bar** on Windows and Linux, where the system draws its own window buttons, and in the README screenshots.
- **Messages point at Settings → Patchbay (BML)** instead of the old Patchbay tab.

## 1.0.1

- **fatyzzz tools built in as a mod source:** mods from github.com/fatyzzz/fatyzzz-tools show in Browse without adding the source by hand, also for existing installs. Each mod is taken at its newest version across all of a source's releases, not only the latest one, with its SHA-256 from the release's SHA256SUMS file.
- **README screenshots:** new screenshots of the current app and a shorter README.

## 1.0.0

The first public release of fatyzzz Launcher, a fork of Patchbay Launcher by Marius R. It installs, updates and starts Bitwig mods, and updates itself from github.com/fatyzzz/fatyzzz-launcher.

- **Browse as a store:** mods, devices and themes as cards, with sorting (date added, updated, popular, name) and filters (categories, authors, installed or not).
- **My gear:** what you have in a compact table, with switches, updates, problems and requirements.
- **Start Bitwig** from the launcher, with mods prepared ahead for a faster start.
- **Automap:** for a Bitwig version Patchbay has no map for yet, the launcher downloads a map made by automap, so Patchbay still starts.
- **Doctor:** a mod check that finds the mod behind a problem, from Patchbay's own check and Bitwig's log.
- **Fast BML by default:** on open the launcher offers our Patchbay build (fatyzzz/Patchbay, about 5 times faster mod preparation). Not now is remembered until a newer build is out.
- **Bitwig-style dark and light themes**, with animations and a new icon.
- **New name:** fatyzzz Launcher. Settings, Patchbay versions and mods from Patchbay Launcher stay where they are.

## 0.9.11

This build is fatyzzz's fork of Patchbay Launcher 0.9.11 by Marius R (github.com/fatyzzz/fatyzzz-launcher). It updates itself from that repository and takes Patchbay from fatyzzz/Patchbay.

- **New name, fatyzzz Launcher:** the app, the macOS bundle (io.github.fatyzzz.launcher), the Windows and Linux files and the release downloads are now called fatyzzz Launcher, so it no longer looks like the original Patchbay Launcher. The data folder keeps its old name, so sources, Patchbay versions, mods and settings stay as they are, and backups saved under the old name still restore. An install still called Patchbay Launcher.app updates itself to the new name.
- **Browse as a store:** mods, devices and themes as a grid of cards (picture or a tile in the category's colour, category, author, a short line about it, downloads, last release, Install / Update / Installed), a Recommended strip on top, category chips over the grid. The number of columns follows the window; arrow keys move between cards and Enter installs or updates the chosen one.
- **My gear as a compact table:** one line a row with the switch on the left; for mods also Category, Version with Update, Source, Problems (with what the mod loader refused at the last start or mod check) and Requirements (needs / needed by). Stars, Select all, batch actions and right-click menus stay.
- Thanks to the community member who suggested the store-style Browse and the compact My gear.
- **Browse shows everything, My gear what you have:** My gear lists installed mods, downloaded devices and installed themes, also while GitHub is offline or at its limit, so they can still be switched on, off or uninstalled.
- **Patchbay (in Settings):** what's new in the picked Patchbay version in its own frame, which scrolls on its own. After switching to an older Patchbay, the Update key to the newest one is there at once.
- **Sources:** a source's author comes from its mods' and devices' own files.
- **Windows: dark title bar:** the window's title bar and frame follow the launcher's colours (dark on Windows 10, the exact colours on Windows 11).
- **Languages:** English, Deutsch and Français (a launcher set to Polish starts in English). The guide is in English.
- **Fork:** Bitwig-style look with a tall macOS title bar, My gear / Browse tabs with Mods, Devices and Themes, status in the top bar, Settings as a page, Start Bitwig, a mod check (Doctor) and mods prepared ahead for a faster start.

## 0.9.10

- **Mods tab reworked:** one switch per row (or Install), two-line rows with the description, one Version column with an inline Update, all filters in the left sidebar (Installed, Updates, Problems, Not installed, Favourites, then the categories), a banner for mods that need attention, a fuller details card, batch actions in a bar when two or more mods are selected, Select all (Cmd/Ctrl+A), Cmd/Ctrl+F for search, Space for the switch.
- **Start button shows pending changes** ("Restart Bitwig · 3 changes" when Bitwig is running).
- **Dark mode in the Minimal Dark look** with the Lato font (replaces the rack look); light mode gets the same layout.
- **No more GitHub hourly limit for release lists:** they are read from GitHub's pages (releases feed and each release's file list) instead of the API, with the API as a fallback. Sources are asked eight at a time and mods appear as each source answers; an answer less than five minutes old is reused unless Refresh is pressed.
- **Optional GitHub token** (Settings, `GITHUB_TOKEN` / `GH_TOKEN`, or the `gh` tool) for the API requests that remain; sent to api.github.com only.
- **The connection lamp is gone:** the status line says when GitHub can't be reached or the limit is used up.
- **Mods list columns:** click a column head to sort (also by Released and Updated), right-click it to choose the columns; order and widths are remembered. Rows show a neutral placeholder until their state is known.
- **Compact header:** no page titles or count lines; your Bitwig and the active Patchbay sit beside the Start button, in the window's title bar on macOS.
- **Own right-click menus** in the launcher's look, with the row's actions in Mods, Devices, Themes and Sources.
- **Settings in parts** (Patchbay (BML), General, Appearance, Sources and GitHub, Backup, Advanced). The Patchbay tab moved there as the first part; a new Patchbay shows beside the Start button and on Settings.
- **Devices and Themes** follow the Mods tab: a switch per row, sidebar lists, batch bar.

## 0.9.9

- **Author filter shows the real author:** in Mods, the author comes from the mod itself (the `author` field of its `mod.json`); in Devices, from the device file (its maker, read from the first kilobyte, which doesn't count against GitHub's limit, and remembered). The GitHub account of the source is used only when the mod or device doesn't name an author. Details and Search use the same author.

## 0.9.8

- **New look in dark mode:** the launcher looks like a rack unit — a brushed black faceplate, aluminium ears with screws, keys with capital lettering and status lamps. Category colours stay. Light mode is unchanged.
- **ON and OFF keys** under the list in Mods and Devices: ON shows only the switched-on ones, OFF only the switched-off ones, both together every installed one, neither shows everything. They work together with Show, Author and Search, and the launcher remembers your choice. A switched-on mod has a green lamp in the list.
- **Author filter** in Mods and Devices: a list of authors (the GitHub account of the source), remembered. Thanks to Zacchino for the idea (#6).
- **GitHub connection lamp** on the bottom bar: Online, Offline or GitHub limit with the time requests come back. A click checks right away (without using up the limit). While GitHub holds requests back, the launcher shows the lists it kept.
- **A progress meter of small squares** in the row of keys: it runs while lists load, and counts how far it got when you install several mods or devices (for example 3 / 8).
- **Mods that came with Patchbay** (its frameworks) no longer take up room in Mods. Show them with a switch in the Patchbay tab.
- **Devices:** a Show list (All, New, Removed).
- **Themes:** choosing a theme switches Framework: Themes back on if it was set aside with Patchbay's "Disable Mod" — otherwise Patchbay cleared the theme's tick on start. System information names the chosen theme. Thanks to Zacchino for the report (#4).
- **If Windows Security blocks the launcher:** a new section in the README and a note in the guide (restore from quarantine, exclusions, Ransomware protection). Thanks to itjhowe and Zacchino (#5, #7).
- **Fix:** in a narrow window the lists over the table (Status, Search) are no longer squeezed.

## 0.9.7

- **Fixed: the launcher couldn't update itself on Windows.** It closed, reopened and was still the old version: Windows wouldn't rename the launcher's folder while the update script was working inside it. The script now works from the folder above, tries again for a few seconds if something holds the folder, and if the update still fails the launcher says why on its next start and links the release page. Thanks to Alban1806 for the report (#2).
- **Ticks add up across categories:** in Mods and Devices, ticks stay when you change the category, Show or Search, so you can pick from several categories and install them together. Tick all adds the visible ones to the ticked; Untick all removes only those. Thanks to rjsmith for the idea (#1).

**On Windows with 0.9.4–0.9.6:** please update by hand this once (download the Windows ZIP and replace the launcher's folder; settings, Patchbay and mods stay). From 0.9.7 on, updates work from the launcher.

## 0.9.6

- **Guide in the launcher:** a Guide button on the bottom bar; in English, Polish, German and French, works offline and always fits the version.
- **Sources in three tabs:** **Active** (the sources you use), **Source list** (GitHub repositories with the topic `patchbay-mod`, `patchbay-devices` or `patchbay-themes`) and **Recommended** (the list kept in `arius77R/bitwig-mods-list`).
- **Repository card:** a click on a repository shows its author, what it holds, last change, licence and stars, with **Add to active** and **Repository page**. A red count on the Sources tab says how many recommended ones are new.
- **Refresh on every Sources tab:** reads the sources again.
- **A source that no longer exists** on GitHub is marked "doesn't exist", with a button to the author's page. Nothing disappears by itself.
- **Mods and devices removed from their repository:** installed ones are marked "removed" (with a one-time notice) and are no longer offered for install.
- **Withdrawn by the author** (a `withdrawn.json` file): marked "withdrawn" with the reason, and the launcher offers once to switch them off.
- **Installed mods not in any source** show in the list as "not in sources". Show → Not in sources, Tick all and Uninstall remove them in three clicks.
- **Mods that came with Patchbay** (its frameworks) are marked "from Patchbay": kept out of Not in sources and Tick all, with a clear warning before switching one off or uninstalling it. **Restore Patchbay's mods** in the Patchbay tab puts back the missing ones from the same version; nothing is overwritten.
- **Side panel in Mods and Devices:** All, Favourites and the categories with icons and counts; a star marks favourites; favourites are kept in the settings backup.
- **Device type icons:** Audio FX, Instrument, Note FX, Note generator, Modulator, Grid module.
- **Switch off and uninstall several at once:** tick mods, devices or themes and use the buttons under the list; they stay grey until something is ticked. Confirmations list what changes and stay narrow, however many items there are.
- **Launcher page in the main window:** version, update, what's new, and system information with Copy. "Report a problem" adds the system information. A warning before starting Patchbay on a Bitwig its maps don't cover.
- **Settings → Clear the GitHub memory:** a last resort when the launcher still shows something a repository no longer has after Refresh; it fetches everything again, installed things stay.
- **The window** opens scaled to the screen, and after that where and as big as it was closed.
- **Fix:** a mod that is no longer in its repository isn't shown again from an old kept copy.
- **Fix:** a repository that keeps its mods' files elsewhere (no `<mod-id>/mod.json` folders) no longer makes all its mods look removed.

## 0.9.5

- **Search in Mods and Devices:** type part of a name to narrow the list; the type and the author are searched too ("audio fx", "polarity").
- **Settings:** a Settings button in the bottom bar (where the language choice was) opens a page with the language, the settings backup, the data folder and whose project this is. The Patchbay section keeps only Patchbay's versions.
- **Settings backup:** in Settings, "Save a backup…" writes the mods switched on, the chosen theme with the theme files, and the sources into one file; "Restore from a backup…" brings them back, for example on another computer.
- **Type column:** Mods and Devices both start with a Type column, then the name. A mod's type is the part of its name before the colon ("Arranger"), shown apart from the name. Each type has its own colour; neighbouring types never share one. In Mods the sort by category is now called Type, as in Devices.
- **Device author:** a device's details name its author (the owner of its repository).
- **Themes without a screenshot** (such as one added from a file) show a picture of their own colours.
- **After updating, Mods goes back to the list:** when Show was on Updates and nothing is left to update, it returns to the choice before (All by default) instead of an empty list.
- **Enter no longer starts Patchbay:** pressing Enter, for example in Search, did the same as clicking Start Patchbay. Now Patchbay starts only with a click.
- **When the launcher can't open its window** it says so, keeps the details in `logs/start-error.log`, and offers to copy them or show the folder, instead of closing without a word.

## 0.9.4

- **List repositories:** a theme source whose repository has no `.bte` themes but links to theme repositories in its README (like `Berikai/awesome-bitwig-themes`) brings in the `.bte` themes of every repository it links to. Only `.bte` files are themes: older Theme Editor `.json` themes were made for Bitwig 5 and change little in Bitwig 6, so they are not listed.
- **Themes from a file:** "Add a file…" in Themes adds a `.bte` file from this computer. It is added only when it has Bitwig 6's main colours; a theme for an older Bitwig or a file that isn't a theme is refused with the reason. Themes already in Patchbay's `components/` folder that come from no repository are listed as "local file".
- **Sorting:** Mods can be sorted by status, by category (the part of a mod's name before the colon) or newest first, and show when the available version was released; Devices by status, type or name. The choice is remembered.
- **One layout for Mods, Devices and Themes:** the title with the counts at the right of its line, then one row of controls that follows the divider: what to show and how to sort over the list, Tick all at the list's right edge, Refresh at the window's.
- **macOS, the launcher didn't open and said nothing** when Bitwig Studio wasn't at `/Applications/Bitwig Studio.app` and the Mac had an old Java: it started on that Java and closed at once. Now Bitwig Studio is found under any name and in any folder, only a Java 21 or later is used, and when there is none a window says so.
- **Bottom bar:** on the left a **sun / moon** switch for the light or dark look (light colours on warm off-white), on the right a button to the launcher's channel on the Bitwig Discord.
- Changing the look or the language keeps the window where it was, at the same size and on the same tab.
- **Copy and paste on macOS:** ⌘V, ⌘C, ⌘X and ⌘A work in every text field (pasting a repository link into Sources didn't); a right-click menu with Cut, Copy, Paste and Select all in every text field.
- Themes: a theme source that can't be read (GitHub limiting requests, a moved or private repository) is named under the list instead of being left out silently. A repository typed as `github.com/owner/name` without `https://` is accepted too.
- A bigger app icon in the top bar, with the version under the name. "Report a problem" (with a bug icon) and "Project page" moved to the bottom bar; hovering them says whose project this is. "Show the data folder" sits in the version line, and the language choice in the bottom bar beside the dark / light switch.
- Theme and device details scroll when they are taller than the window, so the buttons stay in view.

## 0.9.3

- **New look:** the sections are tabs in a bar across the top (more room for the lists), Bitwig's orange for what you can do, a teal "Start Patchbay", Inter and JetBrains Mono (bundled, SIL Open Font License), thin frames, status as coloured text with a mark.
- **List and details side by side, resizable:** the details take about a third of the window (more room for descriptions and previews in a bigger window); drag the divider between them to change it, double-click it to reset. The launcher remembers it for Mods, Devices and Themes.
- **The launcher updates itself:** when a newer Patchbay Launcher release is out, the Patchbay section shows it (with a red count on the tab and a notification); "Update the launcher" downloads this system's package from the release, checks its SHA-256, puts it in place of the installed copy and starts it again. Patchbay, mods and settings are not touched. Releases must keep the `Patchbay-Launcher-<version>-macos.zip`, `-windows.zip` and `-linux.tar.gz` files.
- **Sources:** built-in sources can now be changed and removed too (marked "built-in · changed"); "Restore default" undoes changes to one, "Restore built-in" brings them all back. Removing asks first; Patchbay always keeps at least one source. Nothing is picked when the section opens.
- **Updates as macOS shows them:** a red count on the Patchbay and Mods tabs, and an "Update available" bar; in Mods it lists what changed and a click shows only the mods with updates.
- **Linux (beta):** `Patchbay-Launcher-<version>-linux.tar.gz` with a start script that finds Bitwig's Java (`/opt/bitwig-studio/lib/jre`, or the Bitwig chosen in Patchbay), Patchbay's Linux build (`BML-*-linux.zip`), settings in `~/.config/bml`, data in `~/.local/share/PatchbayLauncher`, Bitwig's version from dpkg / rpm / Flatpak, notifications with `notify-send`, and an "Add to the applications menu" entry.
- Folders and web pages open with `xdg-open` where Java can't open them.
- **Mods work on your Bitwig?** The launcher checks each mod's `built_against` against the map packs in the installed Patchbay, the way Patchbay does: mods that can't run are marked "incompatible", can't be ticked, sit at the end of the list and say why; mods built for another Bitwig say Patchbay translates them. A **Show** filter: All, Compatible, Installed, Updates, Incompatible. "Install anyway" for a mod that won't run.
- The Bitwig chosen in Patchbay's settings is the one the launcher reads the version of (macOS and Windows); when the version can't be read, the Mods section asks for it.
- "Start Patchbay" is orange.
- **Themes section:** `.bte` themes for Patchbay's Framework: Themes, from [csabacsaba/bw6themes](https://github.com/csabacsaba/bw6themes) and any repository you add under Sources → Themes. Preview, install (checked against GitHub's file hashes) into `components/` of the active Patchbay, update, remove, and "Use this theme", which picks it in Patchbay's settings and switches Framework: Themes on. The active theme is shown at the top of the list.

## 0.9.2

- Mods: the list no longer stays empty after installing Patchbay for the first time.
- GitHub answers are cached with their ETag: unchanged lists don't count against GitHub's hourly limit, and when GitHub can't be reached or is rate-limiting, the last list is shown instead of an empty one. A failed request is retried once.
- Mods: up to 500 releases per source are read (100 per page) instead of 30, so older mods no longer drop out of the catalogue.
- Mod details show which Bitwig version the mod was built for (`built_against` in its manifest).
- About card in the Patchbay section: the launcher is an unofficial project made and supported by Marius R; "Report a problem" opens this repository's Issues. The same note is in the README and the install notes.
- A refresh asked for while the list is loading (after changing sources, say) now runs when the first one ends.

## 0.9.1

- New app icon (patch panel with two cables).

## 0.9.0

- First version for Windows 10 / 11: `Patchbay Launcher.exe`, no console window, Start menu and desktop shortcuts.
- macOS disk image.

## 0.8.x

- New look in Patchbay's colours, sidebar, Sources section (Patchbay, Mods, Devices), app icon.

## 0.3 – 0.7

- Mods section with checkboxes, "Select all", details; English, Polish, German, French; Devices section (polarity/bitwig-devices); "Add to Dock".

## 0.2

- First version for macOS: installs, updates and starts Patchbay without Terminal.
