<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(release): check the Windows build's tool downloads against sha256s pinned in the repo

## Overview

The release workflow's Windows build installs babashka and deps.clj from their GitHub releases. It checked each zip
against the `.sha256` file from the same release. Anyone who could replace the zip could replace that file too, so the
check caught a corrupt download, not a replaced one. Each zip's sha256 is now pinned in `.github/tool-versions.json`,
next to the version, and the step checks the download against the pin.

## Motivation

On #3197, Copilot found the same weakness in the Linux release job's bb install, and that PR pinned the Linux archive's
sha256 (`babashka-linux-amd64-static-sha256`). The Windows step predates #3197 and was left out of it. The build runs
the downloaded tools (`bb build:cli`) to build the release's Windows zip.

## Changes in Detail

1. `.github/tool-versions.json` gains `babashka-windows-amd64-sha256` and `deps-clj-windows-amd64-sha256`, the sha256s of
   `babashka-1.13.229-windows-amd64.zip` and `deps.clj-1.12.4.1618-windows-amd64.zip`.
2. `release.yml`, `Install Babashka and deps.clj (Windows)`: `Install-ReleaseTool` takes the pinned sha256. It throws
   before downloading when the pin is empty or missing, downloads only the zip, and throws when the zip's sha256 differs
   from the pin. The release's `.sha256` file is no longer downloaded.

## Behavior Changes

1. A version bump in `tool-versions.json` without a new pin fails the Windows build at this step, so
   that release ships without the Windows zip (see Deployment Plan).

## Known Limits

1. Not run: the step is in the release workflow, which runs after a push to main, and no `pwsh` was available locally.
   The changed lines use the constructs the step already used: `$tools.'<key>'` for a hyphenated key, and `-ne`,
   which compares strings case-insensitively, so `Get-FileHash`'s upper-case hex still matches the lower-case pin.
2. `DeLaGuardo/setup-clojure` is referenced by the `12.5` tag in 11 places (`ci.yml` seven times, `pr-size.yml`,
   `bump-standards.yml`, `oss-discovery.yml` and `.github/actions/setup-catalog-runtime`). Four others pin it to its
   commit. No rule in `standards/miniforge` requires commit pins, and this PR does not change them.

## Testing Plan

1. Each pinned value equals both GitHub's asset digest and the content of the release's `.sha256` file, read through
   the API without downloading the zips:
   1. `babashka-1.13.229-windows-amd64.zip`: `eda55ef0…c855`, uploaded 2026-10-27.
   2. `deps.clj-1.12.4.1618-windows-amd64.zip`: `4226e257…f2d5`, uploaded 2026-03-16.
2. `tool-versions.json` parses as JSON and `release.yml` as YAML (bb's `clj-yaml`).
3. The readers of `tool-versions.json` take the new keys: `setup-catalog-runtime` and the workflows that emit every key
   as a step output, and `tasks/oss_operations.clj`, whose `ToolVersions` schema is an open map.

## Deployment Plan

The next release run uses it. The Windows build is optional: `build-windows` has `continue-on-error: true`,
and `release` runs when the macOS and Linux builds pass (`if: always() && needs.build.result == 'success'`). A
missing pin or a checksum mismatch therefore leaves the Windows zip out of that release, and the Scoop update,
which runs only when the Windows build reports `built`, is skipped. The other platforms' artifacts are still
published.

## Related Issues/PRs

1. #3197: the same pin for the Linux release job's bb archive.
