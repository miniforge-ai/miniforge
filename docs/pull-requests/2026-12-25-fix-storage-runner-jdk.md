<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(ci): use the runner's native JDK for ARM64 storage tests

## Overview

Run the same storage checks on Linux ARM64 with the JDK already installed on the runner.

## Motivation

[Java setup failed](https://github.com/miniforge-ai/miniforge/actions/runs/51745099464/job/159964810979)
before any test ran. The setup action missed the local JDK and contacted the unavailable
Adoptium API. The [image installer](https://github.com/actions/runner-images/blob/ubuntu24-arm64/20261213.212/images/ubuntu/scripts/build/install-java-tools.sh)
installs an ARM64 JDK but registers its variable and cache directory under x64.

## Changes in detail

- Use the hosted Java version for the ARM64 job after installing Babashka.
  Prefer the native variable name if the image starts providing it.
- Check the release and executable before setting Java for subsequent steps.
  Keep the runner and JVM architecture checks and both sets of lock races.
- Preserve the existing Java setup for macOS and Linux x86-64.

## Testing plan

Exercise both variable names, malformed settings and an absent or wrong Java
installation. Validate the workflow and run the full hosted matrix.

## Deployment plan

The change takes effect for PRs running the storage workflow. There is no
change to the local storage task or to release artifacts.

## Related work

Branched from main. Blocks [#3215](https://github.com/miniforge-ai/miniforge/pull/3215).

## Checklist

- [ ] Confirm native ARM64 in both hosted test runs
- [ ] Verify the other platforms and normal CI
