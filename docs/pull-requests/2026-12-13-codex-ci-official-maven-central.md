<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(ci): use the Apache Maven Central endpoint for Clojure

## Overview

Unblocks checks for #2508. Set the Clojure CLI's Central endpoint for the
CI workflow to the endpoint documented by Apache Maven.

## Motivation

Dependency resolution repeatedly returned HTTP 429 from
`repo1.maven.org` on GitHub runners, including
[run 49104885836](https://github.com/miniforge-ai/miniforge/actions/runs/49104885836).
Affected commands exited before running their tests.

## Changes in Detail

Load a workflow-scoped Clojure CLI user configuration that specifies
Maven's official Central endpoint. Project dependency coordinates and
the existing check jobs stay intact.

## Testing Plan

Parse the workflow YAML and use its Clojure config with an empty local
artifact repository. Resolve `org.clojure/data.csv` 1.1.0 and read a
two-column CSV row. Run the six required GitHub checks.

## Deployment Plan

The setting is scoped to the CI workflow. The Clojure CLI and Apache
Maven document the configuration and endpoint.

[Clojure CLI reference](https://clojure.org/reference/clojure_cli)
[Apache Maven Central](https://maven.apache.org/repository/index.html)
