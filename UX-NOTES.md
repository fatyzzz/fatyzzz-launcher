# UX rework notes (branch ux-rework, 0.9.9)

Working log, newest state at the bottom. Spec: see the task (Mods tab rework, Minimal Dark look, Lato).

## Revert the installed app

    cp "/Applications/Patchbay Launcher.app/Contents/Resources/launcher.jar.skin-backup" "/Applications/Patchbay Launcher.app/Contents/Resources/launcher.jar"

## Build / test

    export PATH=/Users/fatyzzz/Projects/fatyzzz-tools/.cache/jdk25/Contents/Home/bin:$PATH && ./build.sh
    selftest: java -Dlauncher.data=<empty tmp dir> -jar build/launcher.jar --selftest <BML zip> <version> test/fixtures  (SelfTest in src/PatchbayLauncher.java ~1725)

## Code map (facts found while reading, so they need not be re-read)

- I18n: `PatchbayLauncher.t(pl, en)`; de/fr come from `I18n.TEXTS` keyed by the English text: `add(en, de, fr)` in the static block of src/I18n.java (~line 101+). Missing key falls back to English. Languages: pl, en, de, fr. Already present keys: "Install", "Installed", "Update", "Updates", "Switch on", "Switch off", "Uninstall", "Favourites", "Needs", "missing", "Version", "Start Patchbay", "Categories" (renamed from "CATEGORIES"), "Category", "Search", "Refresh".
- Settings: `I18n.setting(key)` / `I18n.remember(key, value)`. Keys used by Mods: modsSide(Pick/Narrow), modsAuthor, modsSort (0 status, 1 category+name, 2 newest), modsBitwig, modsGoneSeen, favouriteMods, showPatchbayMods; old modsShow and modsOnOff are no longer read (not rewritten either).
- Theme (src/Theme.java): colours TITLE FRAME HEAD WELL LINE HAIR TEXT STRONG SOFT MUTED DIM FAULT FAULT_TEXT DANGER_HOVER DISABLED ACCENT ACCENT_INK ACCENT_SEL ACCENT_SOFT START START_INK BADGE UPDATE CONTROL CONTROL_HOVER EDGE NAV_ON; `light()`; fonts `text/medium/bold/mono(float)`; `button(text, kind)` kinds primary/secondary/start/nav/danger/plain, client props "small" (h 28), "badge" (Integer), "current"; `Card(layout, fill)`; `Column` (BoxLayout Y, scrollable); `Switch(on, label, Consumer<Boolean>)`; `UpdateBar(Runnable)` + `show(count, detail)` + new field `head` (IntFunction<String>); `label(text, font, colour)`; `wrapped(text, width, colour, size)`; `toolbar(gap, parts...)` (last part = search gives way); `row(gap, parts...)`; `listPage(title, statsLabel, strip, body, footLeft, footRight)`; `split(tools, atListEdge, list, besideRefresh, atEdge, details, status, listActions, detailsActions, listKeys)` (atListEdge must be non-null); `HintField(hint)`; `Leds` (run/stop/count(n,total)); `OnOff(settingsKey, changed)` (.keys(), .accepts(installed, on), .set); `AuthorBox(key, changed)` (.refill(list), .accepts(owner)); `styleTable(table)`; `starCells()`, `pillCells()` ("kind|label"), `nameCells()`, `monoCells(colour)`, `typeColumn(col, colours)`; `paintMark(g2, kind, x, cy, colour)` kinds update/active/installed/off/bundled/outside/removed/withdrawn/default(plus); `message(text)`; `framed(table)`; `scrolling(col)`; `facts(String[][])` (third element "mono"); `goneNote(withdrawn, reason, thisOne, width)`, `outsideNote(width)`, `bundledNote(width)`; `twoTone(name)`; `owner(repo)`; `hex(colour)`.
- SidePanel (src/SidePanel.java): `new SidePanel(settingPrefix, Consumer<String> picked)`, `selected()`, `show(List<Entry> top, List<Entry> categories)` (a vanished choice falls back to ALL), `Entry(key, label, Icon, count)`, constants ALL "all", FAVOURITES "favourites", `categoryKey(name)`, `top(all, favourites)`, `beside(side, list)`, `favourites(setting)`, `starClicks(table, column, keyOf, starred, setting, changed)`; private `pick(key)`.
- Categories: `of(name)`, `colour(name)`, `find(name).icon()`, `icon(iconName, colour, size)`, `ALL` (list of Category(name, icon)). Icons in res/icons: all, favorites, favorites-filled + one per category (no icons for installed/updates/problems: draw them).
- Compat: `State { NATIVE, TRANSLATED, UNAVAILABLE, UNKNOWN }`, `Verdict(state, reason)`, `check(target, bitwig, platform, builtFor, builtPlatform, builtArch)`, `target(root, bitwig, platform)`, `versions(root, platform)`, `platformName`, `norm`.
- PatchbayLauncher: `startButton` (kind "start", line ~379), `new Mods.Panel(this::modUpdatesFound)` (line ~390), `start()` ~1610 (says "already running" when patchbayRunning, else launches and exits after 2.5 s), `bitwigRunning()` = Platform pgrep (not for the EDT in a loop), `Count` badge class ~890 (fillRoundRect already a pill), root built ~1115 with `Theme.rack()` branches (now always false).
- Real mod.json: manifest_version, mod{id,name,version,author,description}, built_against{bitwig_version,platform,architecture}, helper, targets (often an EMPTY object in sound mods, so only a missing/non-object targets counts as a fault), hooks, requires[{id,min_version}], resources, registrations.
- The launcher does not fetch READMEs (only mod.json via raw.githubusercontent.com/<repo>/HEAD/<id>/mod.json), so the details card shows the description and a Readme link (https://github.com/<repo>/tree/HEAD/<id>#readme).
- Mods need Bitwig and Patchbay closed to switch/install/uninstall (`patchbayClosed()` guard) - kept.

## Done so far

1. Look (src/Theme.java): dark palette = Minimal Dark values from BitwigSkin.java; `rack()` returns false (rack drawing code left unused); helpers `pill(height, lightArc)`, `soft(lightArc)`, `caps(s)`; buttons/combos/tab strip pills without outlines in dark, cards radius 14 without edge in dark, UpdateBar soft; table header sentence case in dark; Lato (res/fonts/Lato-*.ttf + Lato-OFL.txt) replaces Inter in loadFonts. SidePanel item highlight is a pill; heading "Categories" via Theme.caps. I18n key "CATEGORIES" renamed to "Categories".
   TODO look: `Round` border arc expression is clumsy (should be `soft(radius * 2)`); remove res/fonts/Inter-* (git rm) and fix README line 75 (fonts); check text fields (square opaque fill under a rounded border).
2. Mods (src/Mods.java): new static `manifestFault(manifest, folder)` and `met(requirement, have)`; Panel head rewritten up to `installable(Row)` (fields, Problem record, problemOf, noteOf, versionLine, the `Cells` renderer with two-line rows / chip / version + Update key / switch or Install key, constructor with the new layout, mouse + Space + header-sort handlers, selectedRows, fix(column, width)).

## Still to do in src/Mods.java (old code below the new head still refers to removed things)

- Needs in Theme: `paintSwitch(g2, x, y, on, enabled)` (36x20, share with Switch), `focusSearch(panel, field)` (Cmd/Ctrl+F, WHEN_IN_FOCUSED_WINDOW), a drawn icon for the smart lists (`glyph(kind, colour)` via paintMark).
- Needs in SidePanel: public `choose(key)` (= pick).
- Delete `checkAll()`; rewrite `showSelected()` (lead selected row; header chip, name, author, version line + Switch, action row Update/Install/Install anyway/Uninstall, problem note, notes, description, Readme + Release page links, Needs with states, compat box, facts Built for / Your Bitwig / Released / Source).
- `rebuild()`: fill `broken` (scan mod folders with manifestFault; add rows for folders that `installed()` skipped) and `missing` (switched-on mods whose requirement is not met).
- `refilter()`: no showBox/onOff/checked/updateBar; base = bundled filter + author + search; side lists All, Installed, Updates (N), Problems (N), Not installed, Favourites, then categories; keep the selected ids; `order(sort)`; problemBar.show(n, reasons summary) + problemRow.setVisible; updateAllButton text + visible only with updates; column 2 width 130, or 250 while a shown row has an update.
- `refreshButtons()`: rebuild batchBar when 2+ rows are selected ("N selected", Install (n), Update (n), Switch on, Switch off, Uninstall); table.repaint().
- switchMods / uninstallMods / installRows: drop `checked`, call `changesMade.accept(n)` on success; installRows records `failed` (id of the mod being installed when it threw) and clears it on success.
- PatchbayLauncher: `new Mods.Panel(this::modUpdatesFound, this::modsChanged)`; pending-change count on the Start button ("Start Patchbay · 3 changes" / "Restart Bitwig · 3 changes" when Bitwig is known to run; check off the EDT, on change and on window activation).
- I18n add(en, de, fr) for every new English text.
- Then: Devices/Themes (same ideas where cheap: Cmd+F, no ON/OFF keys?), selftest additions (manifestFault), CHANGELOG/README, build, selftest, install into /Applications (backup launcher.jar -> launcher.jar.skin-backup once), screenshots of the launcher window only, SelfUpdate check, commits.

## Milestone: Mods tab compiles with the new design (build OK)

- src/Mods.java: showSelected (card with version + switch, Update/Install/Uninstall, Readme/Release links, Needs with states, compat box, facts), checkFolders (broken manifests + missing requirements), refilter/inList/showSide (smart lists), refreshButtons (batch bar for 2+), failed installs recorded.
- src/Theme.java: paintSwitch, focusSearch, glyph. src/SidePanel.java: choose(key).
- src/PatchbayLauncher.java: modsChanged/showPending/lookForBitwig (Start button shows "· N changes", "Restart Bitwig" when Bitwig is seen running).
- Next: I18n de/fr for new texts, selftest, install + screenshots, Devices/Themes pass, README/CHANGELOG, commit.

- SUPERVISOR 00:48, USER FEEDBACK on the build installed at 00:45 (do these next, before Devices/Themes):
  1. "Select all" is missing: add Select all (Cmd/Ctrl+A in the list + a "Select all" button/link in the list header) that selects all rows in the current smart list/filter, so the batch bar works on them.
  2. GitHub checks are slow: fetch the sources' release lists IN PARALLEL (small pool, e.g. 6-8 threads) instead of one by one; show results as they arrive; keep the ETag cache (httpText) and skip refetching a source checked < 5 min ago unless Refresh is pressed.
  3. No 60-requests-per-hour limit: use a GitHub token when available - Settings field "GitHub token (optional)" stored with the launcher's settings, else env GITHUB_TOKEN / GH_TOKEN, else `gh auth token` if gh is installed (run once, off the EDT, timeout 3 s). Send "Authorization: Bearer <token>" only to api.github.com. With a token the limit is 5000/h. On a 403/429 rate limit without a token, show one clear message with a link/hint to add a token. Never log the token.
  4. Remove the "Online" indicator at the bottom left (connection lamp) - user sees no point in it. Show network problems only when they happen (in the problems banner or a short status message).
- SUPERVISOR 00:52, item 3 REPLACED (user): avoid the API limit without a token, via the non-API GitHub endpoints, API only as fallback:
  - release list per source: https://github.com/OWNER/REPO/releases.atom (tags, dates, notes; no API limit), assets of a release: https://github.com/OWNER/REPO/releases/expanded_assets/TAG (HTML fragment with asset links and sizes; parse the hrefs /OWNER/REPO/releases/download/TAG/FILE). Downloads already go to github.com/.../releases/download (no API limit).
  - files from the repo (mod.json, README, catalog files): https://raw.githubusercontent.com/OWNER/REPO/REF/PATH (no API limit).
  - keep api.github.com only where there is no alternative (topic search, repo existence check) or when the non-API parse fails (then fall back to the API call as now); keep ETag caching for all.
  - keep the optional token (settings / GITHUB_TOKEN / GH_TOKEN / gh auth token) as a bonus for the API calls that remain.
  - make sure the parsed result equals the API result for the user's current sources (compare once, log differences, then trust the non-API path); write the comparison into UX-NOTES.md.

## Milestone 01:20: supervisor items (00:48 + 00:52) done

1. Select all: Cmd/Ctrl+A in the list + a "Select all" link button left of "Update all" (src/Mods.java `selectAllButton`); selects the rows of the current list/filter, so the batch bar acts on them.
2. Parallel: `PatchbayLauncher.each(items, f)` (ForkJoinPool of 8, safe to nest) used by `Mods.fetchCatalog` (sources together; with an empty list the mods appear as each source answers), by `webReleases` (a release's file lists together) and by `Mods.Panel.loadInfos` (mod.json files). `httpText` reuses an answer younger than 5 minutes (`FRESH_MS`) unless `PatchbayLauncher.refreshNow()` was called: Mods and Sources Refresh call it.
   FOR THE DEVICES/THEMES AGENT: call `PatchbayLauncher.refreshNow()` in the Refresh buttons of src/Devices.java and src/Themes.java, otherwise Refresh there may show an answer up to 5 minutes old. `PatchbayLauncher.each` is there for their per-source loops too. `Theme.connectionKey()` no longer exists (Theme.split adds nothing at the lower left by itself).
3. No API limit: `PatchbayLauncher.webReleases(repo)` builds the API-shaped JSON from https://github.com/OWNER/REPO/releases.atom (10 a page, `?after=TAG`, up to 50 pages) + .../releases/expanded_assets/TAG (href, sha256 digest, datetime per file); `releasesJson(repo)` = web first, API on failure (a 404 stays "gone"). Used by Mods.releasePages, Sources.check, fetchReleases (Patchbay versions). ETag cache as before.
   Still on api.github.com (no page to read instead): git/trees (which mod folders a repo still has; Devices and Themes file lists), repos/<repo> card and topic search in Sources. Token for those: Settings field "GitHub token (optional)" (settings key `githubToken`, new key, nothing renamed) > GITHUB_TOKEN / GH_TOKEN > `gh auth token` (once, 3 s). Sent only to api.github.com, never logged.
   Comparison web vs API (`java -cp build/launcher.jar PatchbayLauncher --compare-releases owner/repo...`, compares every file's tag, version, URL and the mod catalogue with sha256 and dates), 2026-12-03, all the user's mod sources + Patchbay: identical for all 10:
   shaboogen-dev/Mods (58 files, 56 mods), polarity/bitwig-mods (23, 14), cimmmusic/bitwig-mods (38, 9), noctaur-dev/noctweaks (34, 6), fchorney/sp-bitwig-mods (8, 3), Yellow-Fox-Audio/bitwig-mods (4, 3), Mike-8040/bitwig-patchbay-mods (43, 19), fatyzzz/fatyzzz-tools (55, 11), arius77R/bitwig-mods (1, 1), shaboogen-dev/Patchbay (20 files).
   Known difference: the web route has no release notes, so a mod's name from a notes table (Mods.readNames) is not read; the name comes from its mod.json as for every other mod.
4. Online lamp removed (Theme.connectionKey deleted, Sources page too). `Connection.trouble()` gives the status-line sentence when offline or limited; Mods shows it after a load.
- Installed into /Applications at 00:56 (build of commit after 592baca), launcher restarted, log has no exceptions, window screenshot checked: Select all is at the right of the search row, no lamp at the lower left.
- Not checked by hand: Cmd/Ctrl+A and the Select all click (no synthetic input was sent to the user's window), the token field in Settings (not opened), the rate-limit message (the limit was not reached).
- Left for later / the other agent: Devices and Themes (src/Devices.java, src/Themes.java are not to be edited on this branch after c25f10d), `refreshNow()` in their Refresh, light-mode and other-tab screenshots, remove res/fonts/Inter-*, README fonts line.
