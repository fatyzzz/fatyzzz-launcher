# UX rework on top of upstream 0.9.10 (branch ux-0.9.10)

Spec and every user request: UX-NOTES.md (all SUPERVISOR lines) + UX-NOTES-DT.md. This file: the port's log.

## Revert the installed app

    cp "/Applications/Patchbay Launcher.app/Contents/Resources/launcher.jar.skin-backup" "/Applications/Patchbay Launcher.app/Contents/Resources/launcher.jar"

## Plan

- Branch ux-0.9.10 from tag v0.9.10, `git merge ux-rework` (6 files conflict: CHANGELOG, Devices, Mods, PatchbayLauncher, Theme, Themes; 37 hunks), resolve keeping our look and layout, then add from 0.9.10: My gear / Browse at the top, rich details (picture, guide, page, author links).

## Log
