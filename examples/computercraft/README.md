# CC: Tweaked navigation example

Copy [obs-nav.lua](obs-nav.lua) to a CC: Tweaked computer and run it from CraftOS. It reads live guidance for one gate or puts a temporary contact on the world map. Enter the relevant token at the masked prompt. The token stays in memory for that invocation.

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
