# CC: Tweaked examples

Copy [obs-nav.lua](obs-nav.lua) to a CC: Tweaked computer and run it from CraftOS. It reads live guidance for one gate or puts a temporary contact on the world map. Enter the relevant token at the masked prompt. The token stays in memory for that invocation.

[obs-control.lua](obs-control.lua) operates one airship as a [ship controller](#run-a-ship-controller).

1. Start the Observatory map listener and note its port. Save an approach and choose the UUID of a tracked airship for guidance. See the [World map guide](../../docs/WORLD_MAP.md) and [Airship API](../../docs/AIRSHIP_TELEMETRY.md).
2. Give the operator the server's `OBSERVATORY_TELEMETRY_TOKEN` for guidance. For contact publishing, configure a separate source and token in the Minecraft process environment using `OBSERVATORY_MARKER_PUBLISHERS`, a JSON object from source IDs to tokens. For example, configure a `dock-sensor` source with its own random Base64URL token. The publisher credential only writes markers under its own source.
3. CC: Tweaked blocks local HTTP by default. For a trusted world, add this rule above the existing `$private` rule in the world's `serverconfig/computercraft-server.toml`. Use your Observatory port and reload the server. Keep the rest of the private-network rules in place.

   ```toml
   [[http.rules]]
       host = "127.0.0.1"
       port = 54153
       action = "allow"
   ```

   A server operator may also supply a trusted HTTPS relay origin for these endpoints. Use that exact origin with the example and preserve the listener's own loopback binding. See the [CC: Tweaked HTTP reference](https://tweaked.cc/module/http.html) and [CC: Tweaked local network settings](https://tweaked.cc/guide/local_ips.html).

## Read one gate

```text
obs-nav guidance http://127.0.0.1:54153 harbor-approach 8ff26128-4042-4a65-af17-7ab6b69f7b7c 0 90
```

Replace the sample approach ID and airship UUID. Gate indexes start at zero. The last argument is the calibrated bow offset in degrees, clockwise from the craft's local +Z axis. The heading, altitude and centerline errors are advisory. Enter the telemetry token when prompted.

When the approach names a landing zone, the output adds the distance from its centre and the height above its surface. Obstruction conflicts predicted within the default 15-second lookahead appear in red. They are linear predictions against pilot-drawn volumes, not terrain detection. [Obstructions](../../docs/NAVIGATION.md#obstructions)

## Publish a contact

```text
obs-nav contact http://127.0.0.1:54153 minecraft:overworld buoy-1 150 75 -93 30 "Harbor buoy"
```

Enter the publisher token when prompted. The coordinates are parent-world blocks and the final number is the TTL in seconds. Run it again with the same marker ID and publisher to move the contact or renew its expiry. The map removes it after it expires.

## Run a ship controller

[obs-control.lua](obs-control.lua) is untested in CC: Tweaked. It hasn't been run in a game or a Lua interpreter, and the relay it calls was checked with `curl`. Try it on a disposable copy of the ship first.

The computer stays on the ship and drives redstone outputs that the builder wires to the craft:

| Control | Wiring |
| --- | --- |
| `generator` toggle | `back` is on while the generator should run. |
| `cargo` winch | `left` is on while paying out line, and `right` is on while hauling in. |
| `flight.vertical` | `top` gives an analogue level. Level 8 holds altitude, 15 climbs at the full rate, and 1 descends at the full rate. |

Change the sides and the constants at the top of the file to match the ship. Set `MAX_RATE` to the craft's real climb rate at level 15, and `WINCH_SPEED` and `WINCH_LENGTH` to the winch's measured speed and usable line. The winch has no sensor, so the program estimates its length from run time.

1. Configure a controller token for this computer in the Minecraft process environment before the server starts. Set `OBSERVATORY_CONTROLLERS` to a JSON object from controller IDs to tokens, for example a `bridge` ID with its own random Base64URL token. Keep it different from every other Observatory credential. See [ship control](../../docs/SHIP_CONTROL.md#configure-controllers).
2. Allow local HTTP as for the navigation example above.
3. Run the program with the listener origin and the airship's UUID from telemetry, and enter the controller token at the prompt.

   ```text
   obs-control http://127.0.0.1:54153 8ff26128-4042-4a65-af17-7ab6b69f7b7c
   ```

To send commands, open the map's management link and select the airship in **Layers**. Its **Ship controls** panel shows the generator, the winch and climb-rate steps for this controller. [Control an airship](../../docs/WORLD_MAP.md#control-an-airship)

The program publishes its manifest every 10 seconds with the current values, and polls for commands four times a second. It reports `completed` for the generator and lift, and `accepted` and then `completed` for winch movements. It reports `rejected` for controls it isn't wired for. It ignores commands whose deadline has passed. A newer winch command, or `stop`, ends the current movement and reports it as `failed` with a reason.

Hold Ctrl+T to stop the program. Its hold on the craft ends when the 30-second manifest TTL lapses, and its unfinished commands then expire. Another controller can take over only after that.
