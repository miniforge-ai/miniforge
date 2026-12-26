<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(catalog): verify search and Unicode paths before implementation

## Overview

Prepare the disposable Linux worker for the same search and path tests as CI.
Check both capabilities before the implementation step receives credentials.

## Motivation

[The AgentTrace run](https://github.com/miniforge-ai/miniforge/actions/runs/51829276853/job/160234344527)
passed lint but failed the test gate four times and ran out of time.
The worker reported missing ripgrep and reproduced 72 path errors under the
C locale. The glob tests passed all 1,871 assertions with UTF-8. Regular CI
installs ripgrep on the runner. The worker has a separate filesystem.

## Changes in detail

- Give every worker command a UTF-8 locale, including the factory and its children.
- Install the [static Linux search binary](https://github.com/BurntSushi/ripgrep/releases/tag/16.0.0)
  inside the existing disposable job. Limit the download and verify the pinned
  SHA-256 before extracting the single archive member.
- Require the expected executable on the search path and make it read a Unicode
  filename before allowing the paid step to start.

## Testing plan

The ten native isolation tests passed 83 assertions. Local checks downloaded the
Linux archive, verified its digest, extracted the static binary and rejected a
modified archive. The Unicode search used the local macOS executable. Run the
manual probe on main to check the actual Linux executable before a paid retry.

## Deployment plan

The worker uses the existing job directory and the same read-only mounts.
Neither the private linter nor the publication jobs need a new credential.
Revert the change if setup fails and leave recurring implementation disabled.

## Related issues and PRs

[#3215](https://github.com/miniforge-ai/miniforge/pull/3215) introduced
the isolated worker and the manual probe.

## Checklist

- [ ] Confirm the isolated worker preflight and unchanged mount scope.
- [ ] Require the normal review, comparison and adoption checks for the pilot.
