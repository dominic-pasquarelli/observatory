---
title: Fall back to synchronized client observations
status: accepted
updated: 2026-11-28
---

# 0006. Fall back to synchronized client observations

Observatory's client can join an environment where its versioned server channel is absent or where the server denies inspection. Minecraft still synchronizes ordinary nearby entities on those connections. The useful subset is mob selection, synchronized state and position recording.

Use those synchronized observations as **Client view**. Restrict the collector to client-tracked mobs in resident chunks. Keep server-dependent controls gated by the negotiated channel and the server's permission response. Give authoritative data the **Local world** or **Server data** label according to the server type.

A source transition invalidates prior live diagnostics and stops recordings that would mix sources. The mode label and availability of actions follow the current source. Full inspection continues through the server's bounded request path. [Session capabilities](../COMPATIBILITY.md#session-capabilities)
