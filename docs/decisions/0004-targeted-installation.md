# ADR 0004 — Targeted installation and rollback independent of visibility

Date: 2026-11-27
Status: Accepted; public repository approved by the owner on 2026-11-27

## Context

The mod should be easy to test in an existing CurseForge playthrough without requiring local compilation or rebuilding the pack. Private development and convenient artifact delivery are compatible; repository visibility is a separate owner decision.

## Decision

Build versioned artifacts with Minecraft/loader identity and checksums. An updater targets an explicitly configured instance, validates the selected artifact, backs up the previous Observatory JAR and replaces only positively identified Observatory files while Minecraft is closed. It must never blanket-delete mods or alter unrelated content.

Downloads use authenticated local tooling rather than embedded credentials when authentication is needed. Repository audience, binary releases and licensing are independent owner choices. [Testing and updates](../TESTING_AND_UPDATES.md) owns the workflow.

The owner subsequently chose a public source repository. This does not select an open-source license or automatically publish binary releases. The mod metadata retains All Rights Reserved until the owner chooses licensing separately.

## Consequences

Ordinary updates require a Minecraft restart and retain a rollback path. Test in a cloned profile and copied world. The presence of a design or updater script does not itself establish successful installation in the user's actual instance.
