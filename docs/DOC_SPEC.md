---
title: Documentation and handoff practice
status: living
updated: 2026-11-27
---

# Documentation and handoff practice

Observatory should be easy to resume after an interrupted session or a long break. Documentation is part of the deliverable, scaled to this project's size.

## One concern, one home

Use the ownership table in the [index](README.md). NEXT owns active work and evidence summaries; ROADMAP owns future acceptance criteria; architecture and module documents own contracts; dated audit entries own actual checks. Link to the canonical document instead of copying its changing status into several places.

Project-wide docs live in `docs/`. As actual modules grow, place their implementation notes beside their code and link them from the index. Keep numbered ADRs together in `docs/decisions/`, even when one concerns a single module. Do not manufacture empty module documentation trees for hypothetical future features.

## Freshness and decisions

Canonical living docs carry `title`, `status` and `updated` frontmatter. Use `living`, `stable`, `historical` or `frozen` for document lifecycle; these are not software completion labels. Update the local workday on substantive edits. An optional `audited` date means the whole document was checked against the current implementation, not merely edited. Do not stamp it for a proposed feature's unrun tests.

ADRs instead have a date and `Proposed`, `Accepted` or `Superseded` status. Record context, decision and consequences; accepted architecture does not imply implemented code. Give proposed/deferred decisions a concrete revisit trigger in NEXT. Keep AGENTS concise and link to these rules rather than reproducing them.

## Handoff and audit

Before stopping, check:

- **Alignment:** do commands, paths, limitations and status claims match the files and results?
- **Boundaries:** do server truth, client display and pure diagnostic logic retain their intended ownership?
- **Resumability:** can a new reader find setup, actual evidence, blockers and one next action?
- **Fidelity:** are observed state, estimates and missing data labeled honestly, without world-changing inspection side effects?

Record scope, exact checks/results and deferred runtime work in [audit-log.md](audit-log.md). Verify relative links and update the hand-maintained index when documents move. A documentation review must not be called an automated audit; no dedicated audit tool is required or claimed yet.

This practice adapts the owner's existing projects' resumability, canonical ownership, unified ADR and evidence disciplines. It intentionally omits their domain-specific deployment rules and extensive governance machinery.
