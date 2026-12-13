<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(ci): stabilize Clojure dependency resolution

## Overview

Unblocks checks for #2508. Set the Clojure CLI's Central endpoint for the
CI workflow to the endpoint documented by Apache Maven. Use one dependency
expansion worker in the CLI classpath builder.

## Motivation

Dependency resolution repeatedly returned HTTP 429 from
`repo1.maven.org` on GitHub runners, including
[run 49104885836](https://github.com/miniforge-ai/miniforge/actions/runs/49104885836).
Affected commands exited before running their tests. A separate
[build failure](https://github.com/miniforge-ai/miniforge/actions/runs/49104630683/job/151063248076)
matched the upstream Maven model validation race during classpath construction.

## Changes in Detail

Load a workflow-scoped Clojure CLI user configuration that specifies
Maven's official Central endpoint. Limit the classpath builder JVM's active
processor count to one. The pinned tools.deps release uses that count as
its expansion pool size. Application JVMs continue to receive their
regular Java options.

## Testing Plan

Parse the workflow YAML and use its Clojure config with an empty local
artifact repository. Resolve `org.clojure/data.csv` 1.1.0 and read a
two-column CSV row. Force a classpath rebuild with the workflow's JVM
option. Run the six required GitHub checks.

## Deployment Plan

The setting is scoped to the CI workflow. The Clojure CLI and Apache
Maven document the configuration and endpoint.

[Clojure CLI reference](https://clojure.org/reference/clojure_cli)
[Apache Maven Central](https://maven.apache.org/repository/index.html)
[Clojure tools.deps report](https://ask.clojure.org/index.php/15253/shares-defaultmodelvalidator-threads-dependency-expansion?show=15287)
