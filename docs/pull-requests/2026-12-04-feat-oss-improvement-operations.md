<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: Operate the OSS improvement flywheel

## Overview

Schedule one bounded implementation lane and publish its actual outcomes into the improvement catalog.

## Motivation

An implementation PR is an experiment in progress. The catalog needs to show what improved the product and what was
tabled, and use that history in its next assessment.

## Changes in Detail

Depends on the catalog execution adapter. Reuse the repository's GitHub App, OpenCode with the existing OpenRouter
model, normal commit hooks, CI and current-head Copilot review. Reconcile hourly, with at most one new paid attempt per
UTC day. Discovery and implementation share a concurrency group and the durable catalog state branch.

Claim work in a trusted controller. Run implementation on a separate runner with read-only repository access and the
model key. Do not check out catalog state there. Export a single reviewed Git commit as a bundle. A fresh publisher
imports that bundle as data. It validates the parent, scope, identity, and head before opening a PR.
Generated code never runs with the publisher's token. Checkout credentials are not persisted. Each trusted job mints
its own App token.

Run frozen candidate regression tests in separate baseline and candidate jobs with no model or repository write
credential. Bind receipts to the attempt, actual checkout commits and test-content digest. Record a table outcome when
benefit is not demonstrated. Merge only after all implementation gates pass.
Do not share dependency caches between jobs; candidate test execution cannot populate a cache later loaded with App
or provider credentials.
Each matrix job uploads only its own receipt. Publication downloads both exact artifact names into separate directories
and reads only the matching variant file. Extra candidate files cannot replace baseline evidence.

Keep implementation history under the product boundary, project it into the static catalog without model calls, and
include bounded outcome history in subsequent product assessments. Generic OSS facts stay unchanged.

## Testing Plan

Forty-three catalog contract tests pass, including publication before any discovery run without inventing a receipt. The
regression harness ran the same two tests against two real Git revisions. The
baseline had one assertion failure and no errors. The candidate passed both assertions with a matching test digest.
Shared test helpers and test-resources fixtures are frozen and hashed with their candidate input roots. Helper-only and
resource-only counterexamples pass on both revisions and correctly demonstrate no product improvement. A durable Git
integration test verifies identical test inputs, removed test roots, and unchanged baseline production. Workflow tests
verify credential separation and prevent execution in privileged jobs. A durable end-to-end producer test runs both real
Clojure processes and checks the saved receipt identities, observed commits, matching test digests, counts, and exit
codes. Native model metadata refresh works without a
provider key before claiming paid work. Required repository checks and current-head review must pass
before deployment.

## Deployment Plan

Merge the execution and operations layers, then run the hosted workflow manually. Inspect its implementation or table
evidence and the published catalog. Enable OSS_IMPROVEMENT_ENABLED after validation.
