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

Mint short-lived tokens for the existing Homebrew and website installations, using their current permissions.
This run cannot grant access. The action revokes each token at job completion.
Read repository, installation identifier and App permission metadata. The earlier Miniforge CI App probe identified a
read-only App.

The experiment performs no repository writes, checkout, dependency installation, catalog claim, model call or message.
It uses the organization credentials inside Actions and never returns their values to the local machine.

## Validation

Run actionlint, normal commit hooks, and dispatch this branch through the existing notify-website workflow identifier.
Inspect the actual token creation and target metadata before selecting the production credentials.
