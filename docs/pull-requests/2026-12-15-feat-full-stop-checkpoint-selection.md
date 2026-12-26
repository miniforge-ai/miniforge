<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(workflow): pin the committed checkpoint for recovery review

## Overview

Read the current committed generation under the checkpoint lock and return a content reference without copying execution
state.

## Motivation

Ordinary resume can rewind around a missing phase. Full-stop recovery needs all records named by the manifest, tied to
the same run and workflow definition.

## Changes in detail

Require an existing qualified root and protected records. Reject foreign paths, missing records, and mismatched
identities. Hash the complete manifest, machine snapshot, and phase records. Do not return old runtime data.

The digest does not authenticate the writer or workspace. The recorded time does not prove publication preceded stop. N2
requires those checks before recovery can start. This PR does not select older generations, restore a run, or change
ordinary resume.

## Testing plan

Use real checkpoint writes with a test qualification boundary. Verify stable references and refusal of incomplete or
substituted phase records. Run the workflow checkpoint suites on both supported runtimes.
