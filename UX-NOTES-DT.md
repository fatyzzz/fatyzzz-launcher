# Devices and Themes in the look of the Mods tab (branch ux-dt, on c25f10d)

## What changed
- `src/Rows.java` (new): what the two lists share. `Rows.Look` (one row as painted), `Rows.Cells` (the cell painter:
  star, two lines with a chip, version + inline Update key, switch or Install), `Rows.style`, `Rows.smartLists`
  (All / Installed / Updates / Problems / Not installed / Favourites for `SidePanel`), `Rows.page` (list beside
  details, no connection lamp), `Rows.selectAll`, small helpers for the card. It draws with Theme's and
  Categories' helpers (paintSwitch, pill, glyph, icon); Mods.java is untouched and keeps its own painter.
- `src/Devices.java`, only `Devices.Panel`: checkboxes, ON/OFF keys, Sort box, Status column and the bottom button
  row are gone. Row = star, name + type chip / description · maker, version (the build; "new version" + Update),
  switch (installed) or Install. Side panel: smart lists + device types. Top: Build, Author, Search; Update all (N),
  Select all; Refresh. Batch bar for 2+ rows: Install, Update, Switch on/off, Uninstall. Card: preview, switch,
  Update/Install/Uninstall, description, Project page, Show folder, Built for / Your Bitwig / Size / Source, a
  warning when the build is for another Bitwig. Problems = failed install (this session), withdrawn by the author,
  removed from the repository. Sorting: click the Device column's head (status, type, name; key `devicesSort` as before).
- `src/Themes.java`, only `Themes.Panel`: same rows. The switch of an installed theme = "Use this theme" / "Turn
  themes off" (one theme is active at a time). Side panel: All, Installed, Updates, Problems, Not installed (themes
  have no categories and no favourites). Top: Author, Search, Add a file…; Update all, Select all; Refresh. Batch
  bar: Install, Update, Uninstall. Card: preview, switch, keys, the Load note, Project page, Show folder,
  Compatibility (once installed), Files, Size, Source. Problems = an installed theme whose .bte lacks Bitwig 6's
  main colours (the check "Add a file…" already used: `Themes.refusal`).
- Keys in both: Cmd/Ctrl+F search, arrows, Space flips the switch (Devices: all selected; Themes: one), Cmd/Ctrl+A.
- `src/SidePanel.java`: no divider line when there are no categories (one line, same behaviour otherwise).
- `src/I18n.java`: de/fr for the new texts. `src/PatchbayLauncher.java`: one check in SelfTest (smart lists).

## Kept
- All install/update/uninstall/switch/apply code paths, file formats, settings keys (`favouriteDevices`,
  `devicesSide`, `devicesAuthor`, `devicesSort`, `devicesGoneSeen`). New keys: `themesSide`, `themesAuthor`.
- No longer read: `devicesOnOff` (the ON/OFF keys are now the Installed / Not installed lists).
- Theme.java not edited; `Theme.split(…10 args)`, `Theme.pillCells`, `Theme.OnOff` may now be unused by these tabs
  (left alone: the other branch edits Theme.java and SelfTest still checks OnOff).

## Checked
- `./build.sh` (JDK 25, --release 21): ok. `--selftest` logic-only run: SELFTEST_OK (no Patchbay ZIP / theme
  fixtures on this machine, so the full offline run was not done).
- Both panels built and painted offscreen (no window, launcher not started) with test/fixtures and a temp data
  folder: devices list with 13 rows, themes list with an active and an "older Bitwig" local theme.
- Not checked: the real window with the app's look, clicks on the row keys, de/fr widths. Themes from a repository
  show their folder as the second line (they carry no description); themes have no version numbers, so the
  Version column says "installed" / "new version".

## Merge notes
- Conflicts are likely only in `src/I18n.java` (appended block at the end of the list) and the SelfTest line in
  `src/PatchbayLauncher.java` (just before "SELFTEST_OK (logic only)").

DT_DONE
