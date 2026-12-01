# Java API examples

`./gradlew apiJar apiSourcesJar` builds the compile-time SDK and its sources under `build/sdk`. Use the SDK as `compileOnly` in a NeoForge mod and install the full Observatory mod to provide the API at runtime.

- `desktop/ObservationConsumer.java` summarizes an observation and a scan job, then evaluates an airship against a saved dock approach in plain Java 21. `./gradlew checkApiConsumer` compiles and runs it with only the SDK and Java.
- `neoforge/` builds a separate example mod with `./gradlew apiExampleMod`. Put the example JAR from `build/examples` and the matching Observatory mod JAR in a test instance. Join a world and run `/observatory_sdk_count` in chat. The command reads authoritative data under the current player's inspection permissions.

The example also starts a block-light World scan at the current player's feet with `/observatory_sdk_scan start`. Copy the returned job ID and run `/observatory_sdk_scan status <id>` to read its state or completed cell count. Use `/observatory_sdk_scan cancel <id>` while the scan is queued or running.

The physical client example opens a chosen panel tab with `/observatory_sdk_panel world`, `/observatory_sdk_panel routes`, or another tab name. Use `/observatory_sdk_panel light` to set up the Block Light overlay through the API and `/observatory_sdk_panel mode` to read the current client mode.

From an authorized server context, try `/observatory_sdk_block ~ ~-1 ~` to read the loaded block under the player. The example registers its own block-state inspector and reports the status of the optional Create inspector.

Use the dependency declaration in the example mod for a required integration. For an optional integration, check that Observatory is loaded before loading the class that links against its API. See the [API guide](../../docs/API.md) for the supported contract and export format.
