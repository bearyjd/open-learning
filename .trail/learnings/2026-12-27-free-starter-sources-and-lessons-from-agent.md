---
title: free starter sources and lessons from picks
author: agent
date: 2026-12-27
branch: feat/pick-feedback
cost: { minutes: 1, tokens: 2509 }
id: l-c2f9cebd
scope: repo
status: active
src: agent
touches:
  - backend/open_learning/discovery_pilot.py
---

Euractiv was dropped from SOURCES because it returns HTTP 403 to the app's own article fetcher, so its picks could not become lessons (Knowable and VoxEU did the same as candidates). Check a new source with fetch_feed plus fetch_document, not a browser. Long Ars Technica features only extract their first page. compose.host-model.yaml puts api and worker on the host network because a model server bound to 127.0.0.1 is unreachable from the bridge network (host.containers.internal refused the connection), and binding the unauthenticated model wider was rejected.
