<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# ci: Move GitHub Actions to Node.js 24 releases

## Overview

GitHub retired Node.js 20 from its runners on 2026-09-23 and now runs Node.js 20 actions under Node.js 24
with a warning. This change moves each such action in this repository to a release built for Node.js 24.

## Changes in Detail

| Action | From | To |
|---|---|---|
| `DeLaGuardo/setup-clojure` | 12.5 | 13.8.0 |
| `actions/cache` | v4.3.0 | v6.1.0 |
| `actions/cache/restore` | v4.3.0 | v6.1.0 |
| `actions/checkout` | 11d5960a3267, v4, v4.4.0 | 3d3c42e5aac5, v7, v7.0.1 |
| `actions/create-github-app-token` | v1, v1.12.0 | v3.5.0 |
| `actions/deploy-pages` | v4 | v5 |
| `actions/download-artifact` | v4, v4.3.0 | v8, v8.0.2 |
| `actions/setup-java` | v4, v4.9.1 | v6, v6.3.0 |
| `actions/setup-python` | v5 | v7 |
| `actions/upload-artifact` | v4, v4.6.2 | v7, v7.0.2 |
| `actions/upload-pages-artifact` | v3 | v5 |
| `peter-evans/create-pull-request` | v7, v7.0.11 | v8.1.4 |
| `peter-evans/repository-dispatch` | v3 | v4.0.1 |
| `softprops/action-gh-release` | v0.1.15 | v3.1.1 |

`development/test/fixtures/catalog/reader.edn` pins the checkout commit the catalog workflow uses, so it
moves too. `docs/GITHUB_APP_SETUP.md` names the new token action version.

Notes:

1. `java-version` stays at 21. Only the action that installs the JDK changes.
2. `create-github-app-token` v3 deprecates `app-id`, so the input is now `client-id`. The action passes
   either input to the same authentication call, so the existing App ID value still works.
3. `upload-pages-artifact` v4 and later leave dotfiles out. The only dotfile in the site is `.nojekyll`,
   which an Actions deployment does not read.
4. `action-gh-release` was on v0.1.15, which targets Node.js 16. Every input it is given still exists
   in v3.
5. `setup-clojure` is third-party, so every use is pinned to the 13.8.0 commit. Other references keep
   their form: a commit stays a commit and a tag stays a tag.

## Testing Plan

1. Each target release declares `node24` in its `action.yml`, or is a composite action.
2. Each input these workflows pass exists in the target release's `action.yml`.
3. CI on this pull request runs the changed workflows that trigger on pull requests.

The release, standards bump, cost table, website dispatch and catalog workflows do not run on a pull
request. Their first run after merge is their first test.
