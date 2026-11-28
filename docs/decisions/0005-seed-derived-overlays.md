---
title: Limit seed-derived overlays separately
status: accepted
updated: 2026-11-28
---

# 0005. Limit seed-derived overlays separately

Ordinary inspection shares observed entities, blocks and light. A slime chunk classification comes from the dimension seed. A series of classifications carries information about the seed even when the server sends only tile categories.

The server computes slime chunk classifications inside the same loaded-area and request budgets as other World layers. The inspecting client receives bounded tile classifications. The integrated owner and level-2 operators can use this layer by default. For other players, require both general inspection access and `allowSlimeChunksForNonOperators`. Check this permission before starting a scan and before sending any cached result.

Apply the same review to future seed-derived layers. Server operators can enable broader access on worlds where sharing these classifications fits their plans.
