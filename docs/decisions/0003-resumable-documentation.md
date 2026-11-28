# ADR 0003 — Lightweight resumable documentation and evidence

Date: 2026-11-27
Status: Accepted

## Context

The project may be developed in bursts or handed between sessions. The owner's existing projects demonstrate the value of a current resume point, canonical document ownership, unified ADRs and distinguishing host checks from real-environment proof. Their full governance systems would be excessive for this initial mod.

## Decision

Maintain a short NEXT page, a hand-maintained documentation index, dated ADRs and an actual-results audit log. Give each concern one canonical home, with small freshness metadata on living documents. At handoff, review alignment, boundaries, resumability and diagnostic fidelity.

Select validation from changed behavior and affected contracts. Distinguish code present, host-tested, target-built, runtime-tested and pack-qualified. [DOC_SPEC](../DOC_SPEC.md) and [testing](../TESTING_AND_UPDATES.md) own the detailed rules.

## Consequences

A cold reader can find the next step without reconstructing a chat. Documentation work does not trigger unrelated game tests. No generated index, automated audit or domain-specific deployment restriction is implied; add tooling only when its maintenance value is concrete.
