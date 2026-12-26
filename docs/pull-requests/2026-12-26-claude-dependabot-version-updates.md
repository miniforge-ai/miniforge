<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# ci: Dependabot checks the actions and task base images monthly

## Overview

Adds `.github/dependabot.yml`. Once a month Dependabot looks for new
releases of the GitHub Actions in the workflows and composite actions. It
also looks for new versions of the three task images' base images.

## Motivation

The actions were last moved by hand, in #3451. The task images' bases are
pinned by tag and digest, and nothing says when a new one is out.

## Changes in Detail

- `github-actions` for `/` and the two composite actions under
  `.github/actions/`. A root directory alone covers `.github/workflows/`
  and not the composite actions, so each is listed. `actions/checkout`
  and `actions/create-github-app-token` are in one group and every other
  action in a second. A dependency joins the first group it matches.
- Dependabot keeps each reference's form. A tag stays a tag, and a
  commit pin moves to a new commit, with its version comment updated
  where there is one.
- `docker` for `components/dag-executor/resources/executor/docker`: the
  bases of `Dockerfile.task-runner`, `Dockerfile.task-gateway` and
  `Dockerfile.task-runner-clojure`. Monthly, at most 3 open pull requests.
- The docker entry skips major releases of `eclipse-temurin`. Every
  workflow and both Java images run Java 21, so a new Java major is a
  deliberate change, not a monthly bump.
- Left out, because Dependabot cannot read them: the `deps.edn` and
  `bb.edn` files, `.github/tool-versions.json`, the Dockerfiles' `ARG`
  version pins, and the default image in `runtime/images.edn`.
  `bump-standards.yml` moves the standards submodule.

## Known limits

- `development/test/fixtures/catalog/reader.edn` and
  `development/test/catalog_workflow_test.clj` hold the exact commits that
  `oss-improvement.yml` pins for `actions/checkout` and
  `actions/create-github-app-token`. A pull request that moves those pins
  fails `bb test:dev` until its reviewer reads the new commits and updates
  both files in it. Their own group keeps that from blocking the other
  actions' bumps.
- CI builds only the minimal image from `Dockerfile.task-runner`. A green
  Dependabot pull request for the gateway or Clojure image does not show
  that the image builds.
- `Dockerfile.task-runner`'s header names `alpine:3.19`. A bump leaves
  that comment stale, so the bump's reviewer updates it.
- I have not seen Dependabot bump a `docker.io/library/...:tag@sha256:...`
  reference here. `dockerfile_pins_test.clj` fails the pull request if a
  bump drops the registry, the tag or the digest.
- `release.yml` releases every green push to `main`, so each merged
  Dependabot pull request ships a release.

## Testing Plan

1. The file validates against the SchemaStore Dependabot v2 schema.
2. All 14 `java-version` settings in the workflows and composite actions
   are 21.
3. The pre-commit hook ran on this commit.
4. After merge, Insights > Dependency graph > Dependabot lists both
   entries and their last check.

## Deployment Plan

Merge. Dependabot reads the file from the default branch. The only
pull-request job that reads secrets is `oss-discovery.yml`'s `catalog`,
which runs on the default branch only. So Dependabot's pull requests run
the same CI as any other.

## Related Issues/PRs

- #3451 moved the actions to their Node.js 24 releases by hand.
- The same file is being added to the organization's other
  repositories, one pull request each.
