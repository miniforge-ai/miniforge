<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test: Verify existing catalog App access

## Purpose

This temporary experiment branch is based on main. It replaces the manual website workflow on this branch.
Actions can inspect the organization App without changing main or notifying the website.
Do not merge this experiment.

## Contract

Request the exact production catalog role with the pinned v3 action and configured credentials.
The role permits contents and pull-request writes, plus reads of Actions, checks, and commit statuses.
Limit the token to miniforge. Then read repository, pull-request, check-run, status, and Actions metadata.
Missing installation access or permissions must stop token creation before any work.

This experiment grants no new App access and performs no repository write, checkout or model call.
The action revokes issued tokens at job completion. Credential values stay inside Actions.

## Validation

Run actionlint, normal commit hooks, and dispatch this branch through the existing notify-website workflow identifier.
Inspect the actual token creation and target metadata before running the production improvement workflow.
