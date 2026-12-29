<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Sandbox product walkthrough

This scenario illustrates the [N16 proposal](../normative/N16-sandbox.md).
[Issue #3162](https://github.com/miniforge-ai/miniforge/issues/3162) tracks its implementation.

## Local orders example

A developer authenticates to the local admin client, selects the orders fixture and reviews the pinned sources,
sample data, isolation and resource budget. An authorized agent inspects the plan through a tool.
If the response to launch is lost, the developer retries with the same key and receives the original operation.

An independent reader finds the overdue order before the environment appears ready. The developer clones the
baseline and changes the order in the clone. Reading the original still returns the overdue order. After the
lease expires, a write with the old lease fails. The operator sees pending cleanup until an independent inventory
confirms that the resources are gone.

## Server example

A project-scoped assignment from an external identity provider grants access. An administrator removes the
assignment while work is queued. Once the change takes effect within the declared freshness bound, the service
refuses the queued write. The audit record distinguishes the refusal from a service outage. A separate cleanup
grant still permits removal of the original environment.
