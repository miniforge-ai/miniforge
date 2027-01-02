# docs: Plan admission, evidence and publication checks

## Overview

Queue evidence, evaluation and admission work before expanding agent authority.

## Motivation

Different launch defaults and publication paths leave different levels of protection for the same work.

## Changes in Detail

- Specify governed launch, conservative classification and grants for branch and PR writes.
- Connect independent evaluation, risk decisions, evidence verification and experimental gates.

## Testing Plan

Verify prerequisites for publication, negative cases for missing evidence and rejection of incomplete gate reports.
Parse EDN, regenerate the queue and check dependency order and Markdown.

## Deployment Plan

Documentation only. Runtime changes and their regression tests ship separately.

## Related Issues/PRs

- Base branch is `main`.
- Depends on #3860

## Checklist

- [x] Keep this change limited to work planning.
- [x] Include negative cases in the acceptance criteria.
