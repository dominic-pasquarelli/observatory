# 0007. Publish read-only observation interfaces

Date: 2026-11-28

Status: Accepted

## Context

Observatory has live, bounded world observations that other NeoForge mods and external tools can reuse. Its packet layout, render state and server collectors evolve with Minecraft releases. Integrations need a versioned data contract, and server observations need the viewer's existing inspection permissions.

## Decision

Package the entry points and immutable observation data in a Java compile-time SDK. The installed mod provides the runtime implementation. The client adapter reads from the active session. The server adapter either reads the authorized subscription cache or collects a bounded on-demand nearby observation for a connected viewer. Scans use the existing request and work scheduler.

An explicit client action writes a versioned JSON document containing the same observation data. Start external interoperation with this file contract. A live remote transport would need an explicit deployment model and authorization of its own.

## Consequences

Other mods can consume observation data without coupling their software to the network codec or the GUI. External software can read a snapshot offline. Each source keeps its existing evidence labels, so partial scans and client-tracked data still identify their limits. The [API guide](../API.md) owns the public contract, and [release verification](../TESTING_AND_UPDATES.md) owns evidence for the packages.
