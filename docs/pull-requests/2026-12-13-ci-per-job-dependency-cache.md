<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# ci: keep one dependency cache per CI job

## Overview

Each CI job but one now has its own dependency cache, and only main saves one. Jobs
stop downloading the same libraries from Maven Central on every run.

## Motivation

CI on main failed in 11 of its last 30 runs on 2026-12-13:

1. Nine could not fetch a library from Maven Central. Six of those logs show
   status 429, too many requests. Three report a library as not found, though
   Maven Central has it.
2. One stalled while uploading a build artifact.
3. One was a failing test.

The cache should have made those downloads unnecessary, but every job shared
one key:

1. A saved cache is never replaced, so the first job to finish decides what it
   holds. In `ci.yml` every other Linux job waits for Structure, which
   resolves the least.
2. Every later job counts the 50 MB cache as a hit, downloads what it lacks,
   and does not save it.
3. The Babashka minimum job had no cache step at all.

Three main runs logged the same download counts each time:

| Job | Downloads per run |
|---|---|
| Structure | 0 |
| Babashka minimum version | 49 |
| Build | 52 |
| Lint | 163 |
| Test | 242 |

## Changes in Detail

1. `.github/actions/cache-clojure-deps/action.yml` (new) restores the cache, and
   on main saves it when the job succeeds.
   1. The key names the job, then a hash of the files that declare
      dependencies.
   2. `bb.edn` joins the hash, because it declares some too.
   3. On a miss, a job reads its own newest cache, then any job's.
   4. The keys start unlike the old ones. GitHub looks through a pull
      request's own caches before main's, so a pull request that saved an
      old cache would keep restoring it. It could never save a better one.
2. Eight of the ten cache steps in `ci.yml`, `pr-size.yml`, `bump-standards.yml` and
   `release.yml` now use the action. The other two are gone (items 6.2 and 7).
3. The Babashka minimum job in `ci.yml` uses it too.
4. Pull requests and release tags only restore. They read main's caches, so they
   download only what they change. A release that follows a green push to main runs on
   main, so it saves too.
   1. Pull requests held about 8 GB of caches, and main about 2 GB. GitHub's
      limit is 10 GB, and it drops the least recently used caches past that.
   2. Larger caches saved by every pull request would push main's out.
5. The action pins `actions/cache` by commit, as `release.yml` already did.
6. The tag job that #2798 added can write to the repository.
   1. Its three actions are now pinned by commit, so a tag moved upstream
      cannot change what runs.
   2. It no longer restores a cache. Any job on main can fill one, and this
      job would run the libraries in it. It downloads its own instead.
   3. Its Clojure setup no longer restores the tools from a cache, for the
      same reason. That action does so unless told not to.
7. Six more jobs can write, and now follow the same two rules: no unpinned
   third-party action, and no cache restored.
   1. `bump-standards.yml` makes an app token that can write. It had an
      unpinned Clojure setup and a cache step.
   2. `refresh-cost-table.yml` makes one too. Its setup restored Babashka from
      a cache.
   3. `oss-discovery.yml` makes one since #3131. It had an unpinned setup that restored
      Babashka from a cache.
   4. Three jobs of `oss-improvement.yml` make one, and its publish job can
      also write to Pages. They set up their tools through
      `.github/actions/setup-catalog-runtime`, which had an unpinned setup
      that restored them from a cache.

## Limits

1. A dependency named in none of the hashed files is downloaded on every run
   until one of them changes. `tasks/stratum.clj` names one such.
2. A pull request that adds a dependency downloads it on each push until the
   change is on main.
3. Six workflows that install Clojure or Babashka cache no libraries.
   1. `refresh-cost-table.yml` and `oss-discovery.yml` run weekly, and
      `oss-improvement.yml` hourly.
   2. `bump-standards.yml` runs when the standards change.
   3. Two run on few pull requests and never on main: `darwin-storage.yml` and
      `copilot-code-review.yml`.
4. The tag job and the jobs in item 7 can fail when a download does.
   1. A main run whose tag job fails leaves no tag, and later pull requests
      test more until the next one.
   2. The others can be run again by hand.
5. The release builds still restore main's caches, as they did before. They
   cannot write to the repository, but they do build what is shipped.
6. A job's cache starts from its last one, so old versions pile up in it. The
   shared cache did the same.

## Testing Plan

1. `development/test/cache_clojure_deps_test.clj`: 4 tests, 12 assertions, all
   passing.
   1. Only main saves.
   2. Both steps of the action name the same paths and keys.
   3. The key names the job, and the fallbacks are in order.
   4. No workflow caches Maven dependencies under its own key. Every `ci.yml`
      job that installs Clojure or Babashka uses the action, but for the tag
      job.
2. Twelve mutations, all caught. They cover the key, the hash, each
   fallback, both conditions, the save on pull requests, both workflow
   checks, and a test that reads no workflow.
3. `development/test/workflow_permissions_test.clj`: 3 tests, 6 assertions, all
   passing.
   1. No job with write access runs a third-party action that is not pinned,
      and none restores a cache. Both fail on the tag job as #2798 merged it.
   2. A job that makes an app token counts as one with write access.
   3. The check opens this repository's own actions and reads the steps
      inside them.
   4. Seven more mutations, all caught. Each undoes one change of item 7.
4. This PR's own CI ran the restore half: only the restore step ran, and each
   job fell back to main's newest cache.
5. Not run before merge: the save half, which only main does. After the merge:
   1. The first main run saves one cache per job.
   2. The next run's logs should show no downloads in Lint, Test or Build.

## Deployment Plan

Merging is enough. The new keys match no old cache, so the first main run
downloads everything once. Until it has saved, so does each pull request. A
release of a commit from before the merge would fail, as that commit lacks the
new action. The next green push to main releases. GitHub drops the old caches
once they go unused.

## Related Issues/PRs

1. #2798 tags a main commit stable only when all its jobs pass, so each failed
   download also costs a tag. Its Lint job failed this way twice.
2. #2898 fixed a different dependency failure, in how Clojure resolves them.

## Checklist

- [x] Each job has its own cache key
- [x] Only main saves
- [x] Every `ci.yml` job that installs Clojure or Babashka uses the action, but
      for the tag job
- [x] Tests for the action and its use
- [x] In every job that can write, third-party actions pinned by commit and no
      cache restored
- [ ] First main runs checked after merge
