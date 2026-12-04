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

Use the pinned v3 action with the public client ID of the known read-only App.
First request contents-read access to verify the credentials and installation.
Then request pull-request write access with the same credentials. Token creation must reject the second request.
Inspect the service error to confirm the reason is denied permissions.

The prior metadata probes identified two contents-only writer Apps and a read-only CI App.
This experiment grants no new App access and performs no repository write, checkout or model call.
The action revokes issued tokens at job completion. Credential values stay inside Actions.

## Validation

Run actionlint, normal commit hooks, and dispatch this branch through the existing notify-website workflow identifier.
Inspect the actual token creation and target metadata before selecting the production credentials.
