# 0009. Share client controls and gate optional inspectors

Date: 2026-11-28

Status: Accepted

## Context

Integrations need to operate the same client workflows as the panel. They also need to contribute mod-specific diagnostics when their dependencies are loaded. Parallel GUI and SDK state could show conflicting controls or retain stale selections. Global mod dependencies would make an optional diagnostic mandatory for players.

## Decision

Keep the active inspection, display preferences, recording, and presentation state on the client thread. The GUI and SDK use the same actions over those models. The server continues to own authorized sampling. Maintain the existing observation export for file-based consumers.

Use a namespaced registry for opt-in block inspectors. Each inspector declares its loader mod IDs, activates when its requirements are present, and receives immutable block facts after Observatory checks the viewer and loaded position. Keep implementation details for specific mods isolated in their provider.

## Consequences

SDK callers can automate the panel and its controls. Separate NeoForge mods can add diagnostics that activate alongside the runtime they support. The initial Create provider covers stationary block state. A moving-structure provider needs validated coordinate transforms. [Client API](../CLIENT_API.md) · [Optional integrations](../COMPATIBILITY.md#optional-integrations)
