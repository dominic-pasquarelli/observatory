# Java API examples

`./gradlew apiJar apiSourcesJar` builds the compile-time SDK and its sources under `build/sdk`. Use the SDK as `compileOnly` in a NeoForge mod and install the full Observatory mod to provide the API at runtime.

- `desktop/ObservationConsumer.java` summarizes an observation in plain Java 21. `./gradlew checkApiConsumer` compiles and runs it with only the SDK and Java.
- `neoforge/` builds a separate example mod with `./gradlew apiExampleMod`. Put the example JAR from `build/examples` and the matching Observatory mod JAR in a test instance. Join a world and run `/observatory_sdk_count` in chat. The command reads authoritative data under the current player's inspection permissions.

Use the dependency declaration in the example mod for a required integration. For an optional integration, check that Observatory is loaded before loading the class that links against its API. See the [API guide](../../docs/API.md) for the supported contract and export format.
