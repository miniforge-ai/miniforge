<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Miniforge improvement catalog

Updated 2026-12-19T23:40:45+00:00

34 mechanism cards; 1 suggestions for direct review.

## 1. Bounded threshold-or-timer event batching

A periodic flush could deliver a partial fleet telemetry batch during an otherwise idle period.

With a fake HTTP client and controllable clock, enqueue fewer than batch-size events and send no more: compare existing and timer-enabled sinks for delivery after the interval. Also test concurrent sends, shutdown, HTTP failure, and interruption without changing event contents.

