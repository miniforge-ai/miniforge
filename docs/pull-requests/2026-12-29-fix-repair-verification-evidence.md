<!-- Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0. -->
# Keep policy denials separate from failed test evidence

## Overview

The episodic memory pilot surfaced a misleading baseline instruction.
A policy check could fail without a test result and the implementer
still received a mandatory repair section with zero failures.

## Motivation

An unavailable assessment leaves the state of the code unknown.
A denial still blocks the gate. Neither outcome establishes a failed test.

## Changes in Detail

Software factory task assembly, based on main. This is independent of
recall and #3731. Require a runner error, positive count or failure
details for the test repair section. Preserve uncounted build errors
and leave structured gate failures and workflow decisions unchanged.

## Testing Plan

Run implement-test and unfinished-check-test. Check a denial without
results, a denial with passing tests, an uncounted error, explicit
counts and failure blocks. Check rendered instructions as well as tasks.

## Deployment Plan

Use normal review and CI. Keep the frozen pilot on its original baseline.

## Related Issues/PRs

[Repair evidence contract #3635](https://github.com/miniforge-ai/miniforge/pull/3635)

## Checklist

- [x] Inspect task assembly and rendering.
- [ ] Confirm signed commits, review and CI on the final head.
