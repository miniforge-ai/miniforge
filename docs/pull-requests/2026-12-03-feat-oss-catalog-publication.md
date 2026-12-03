<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: Publish the improvement catalog

## Overview

Publish a searchable catalog with a bounded Miniforge review queue.

## Motivation

A useful discovery service must preserve evidence and keep refreshing its ideas.

## Changes in Detail

Keep public evidence and product assessments separate on a durable state branch.
Deploy the completed catalog through GitHub Pages. Record adoption and table
choices through an authenticated workflow. Keep the last completed site on failure.

## Testing Plan

Run catalog, decision, citation, and rendering tests. Validate a live refresh and
check the deployed page and JSON outputs.

## Deployment Plan

Depends on the acquisition and assessment changes. Enable the weekly workflow
and run the first refresh after merging.
