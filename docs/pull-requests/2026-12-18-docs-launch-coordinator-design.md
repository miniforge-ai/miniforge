<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->
# docs: Explain the launch coordinator and stop ordering

## Overview

[Who gets to send the next request?](../architecture/launch-coordinator.md)
records the approved design for #3085. Two diagrams show ownership and race
outcomes. An illustrated story tests whether the rule still makes sense
without any knowledge of Clojure.

## Motivation

A place in line is not permission to send. A stop can prevent the next request
without being able to recall the last one.

## Changes in detail

The design separates the agent, file lock, authority check, final claim and
independent stop path. It distinguishes a local fence from a durable stop and
verified containment. The linked race checklist is a set of obligations,
not evidence that an implementation already meets them.

## Testing plan

Check both SVGs as XML, follow the local links, and read the self-contained
story on narrow and wide screens. Match each ordering to the design.

## Deployment plan

Documentation only. No behavior change or authorization to deploy.

## Related PRs

PR #3112 supplies the offline storage upgrade checklist. #3085 implements the
launch coordinator. Each code change needs its own verification.

## Checklist

- [x] Separate the approved design from implementation evidence.
- [ ] Require CI and both reviews before merge.
