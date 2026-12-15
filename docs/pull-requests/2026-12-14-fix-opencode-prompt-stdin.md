<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(llm): pipe OpenCode prompts through stdin

## Overview

Use the shared CLI transport to keep the planner prompt out of the argument list.

## Motivation

Catalog run 48017176089 failed to launch the planner with an oversized argument.

## Changes in detail

The backend registry selects stdin. The OpenCode argument builder keeps policy, model and file arguments. No size
threshold or prompt truncation is needed.

## Testing plan

Run the LLM tests, including the oversized Unicode prompt regression through the client and a recording executor.

## Deployment plan

The next build picks up the registry change. No provider or permission changes are required.

## Related work

Base branch is `main`. Independent adapter fix for the OSS pilot in #2604.

## Checklist

- [ ] Verify CI and resolve review threads on the current head.
