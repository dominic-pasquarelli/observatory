Observatory live browser map update

Requires the Observatory live map loader installed for Minecraft 1.21.1 and
NeoForge 21.1.265. The first full installation requires restarting Minecraft.
Use map update bundles from the Observatory project.

Windows and CurseForge

1. Extract this ZIP outside the Minecraft profile.
2. In CurseForge, choose Open Folder for the running profile and copy its path.
3. Open Stage-Observatory-Map.cmd. Paste the profile path and confirm.
4. In the map opened with /observatory_map manage, open Settings and choose
   Apply update.
   Alternatively, run /observatory_map reload and then refresh the browser tab.

Dedicated server or other installation

Run the staging step on the Minecraft host. Supply the game's working directory
that contains its mods folder, even if the world is saved in a different folder.

On Windows, open PowerShell in this extracted folder and run:

    .\Stage-Observatory-Map.ps1 -ProfilePath "C:\Minecraft\Server"

On Linux or macOS with Python 3.11+, run:

    python3 observatory_map_bundle.py --profile /srv/minecraft

The staging scripts verify the bundle and replace config/observatory-map/browser.zip
atomically. Keep the world open and activate the update from the management link
or the dedicated console command observatory_map reload. Run observatory_map
rollback to restore the previous map version.

These files update the browser frontend only. A change to the Observatory mod JAR
still needs the regular installer and a Minecraft restart.
