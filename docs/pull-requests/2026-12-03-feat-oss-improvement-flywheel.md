<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: Execute catalog improvements through Miniforge

## Overview

Define the pure selection and attempt-provenance contract that connects ranked OSS ideas to the existing software factory.

## Motivation

Discovery becomes useful when a concrete experiment produces a reviewed repository improvement and informs later selection.

## Changes in Detail

Select one eligible idea at a time, prioritize explicit adoption intent, preserve source and target provenance, and
produce a work specification with an experiment. Bind adoption to the actual produced PR and reviewed head. The
execution adapter and scheduled publication follow as dependent changes.

## Testing Plan

Eight targeted tests cover selection, duplicate prevention, source freshness, explicit choices, work-spec provenance,
and rejection of unrelated or changed PR heads. The execution adapter adds hosted lifecycle validation.

## Deployment Plan

This pure layer has no scheduling or external effects. The dependent adapter will use Miniforge through OpenCode with
OpenRouter and publish implementation outcomes to the catalog.
