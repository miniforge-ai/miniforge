<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(job-service): require an atom before each workflow pattern quantifier

## Overview

Part of #2508. Reject standalone pattern quantifiers before publishing
workflow input schemas.

## Motivation

Java accepts a leading brace quantifier in some patterns. ECMAScript
rejects the same pattern, leaving the discovery document unusable.

## Changes in Detail

Parse the optional repetition together with its literal or character
class. Keep the existing limit of one repetition per pattern.

## Testing Plan

Run `clojure -M:poly test brick:job-service`. The publication test rejects
a Java-accepted leading quantifier.

## Deployment Plan

Correct invalid workflow patterns before publishing their discovery
records.
