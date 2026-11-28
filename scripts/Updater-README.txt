Observatory for Minecraft 1.21.1 and NeoForge 21.1.265

1. Install GitHub CLI for Windows from https://cli.github.com/ and run gh auth login once.
2. Extract this ZIP to a writable folder outside Minecraft. If Windows blocked the downloaded scripts, review this ZIP and use Properties > Unblock on the ZIP before extracting it again.
3. Open your cloned CurseForge test profile, choose its menu's Open Folder command, and copy the full profile folder path from File Explorer.
4. Close Minecraft. Double-click Update-Observatory.cmd and paste that path on the first run. Future runs use the saved path. Keep one extracted updater folder per test profile.

The launcher installs the latest successful Observatory main-branch build. Repeating it with the same build leaves the installed copy in place. The old Observatory JAR is kept in the profile's observatory-backups folder when a build changes. To revert, close Minecraft, move the current Observatory JAR out of mods, and copy the previous Observatory JAR from the backup into mods.

To select a different profile, delete observatory-profile.json beside the launcher and run it again. To pin a build, run Update-Observatory.ps1 with -ProfilePath and -RunId in PowerShell.
