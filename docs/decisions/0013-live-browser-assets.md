# 0013. Update browser assets on the running map listener

Date: 2026-12-01

Status: Accepted

## Context

Most changes to map rendering and the browser interface can use an existing map API. Replacing the mod JAR to make those changes interrupts integrated worlds and dedicated servers.

## Decision

Deliver a separately packaged browser bundle with a versioned map API requirement and a fixed set of hashed assets. Allow the host operator to stage it under the game's Observatory configuration directory. Only an authorized command or private map management request can activate it. Keep activation and rollback local to the Minecraft installation.

Validate the entire bundle before publishing one atomic selection. Each HTML entry selects its own immutable generation of scripts and styles, so an update cannot mix the two versions during a refresh. Preserve the current listener, credentials, terrain caches, and navigation data. Keep the previous generation for rollback, along with the JAR's bundled assets.

## Consequences

Browser code can improve without a game restart once the loader is installed. The browser can restore its framing and follow state after an explicit refresh. Minecraft-side changes continue through the regular mod update. The [update guide](../TESTING_AND_UPDATES.md#update-only-the-browser-map) owns installation and activation instructions.
