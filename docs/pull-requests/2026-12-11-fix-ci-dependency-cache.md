<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(ci): give each CI job a complete dependency cache, saved only on main

## Overview

Each CI job now restores its own cache of `~/.m2/repository` and `~/.gitlibs`. A push to main saves that cache
again when the job fetched something new. Pull requests, `pr-size.yml` and the Copilot setup steps only restore.
Before each job runs, it fetches its clojure CLI classpaths with retries and backoff, so a single HTTP 429 from
Maven Central does not fail the job.

## Motivation

CI jobs failed on HTTP 429 (Too Many Requests) from Maven Central on 2026-12-11. Examples: Lint's
`bb lint:malli-types:check` (run 48847969848), Test's project integration tests (run 48853344608) and Babashka
minimum version (run 48848886207). Copilot's `bb poly:check` setup step failed the same way.

The cause is in the old cache scheme. Every Linux job used one key,
`clojure-Linux-<hash of every deps.edn>`. Structure runs first, because Lint, Test, Babashka minimum version and
Build depend on it. On a new key it restored the newest ~50 MB cache by prefix, ran `bb poly:check`, and saved
the key with only those dependencies. The later jobs then hit that key exactly, so `actions/cache` never saved
their downloads. Main run 48843231655 hit the key exactly and still downloaded 161 Maven artifacts in Lint, 240
in Test, 52 in Build and 49 in Babashka minimum version, which had no cache step at all. Run 48830491386 shows the
save: Structure logs `Cache saved with key: clojure-Linux-6eacb94…`, and Test and Lint log `Cache hit for:` that
key.

Pull requests saved their own copies too. The repository held 216 caches totalling 10,267 MiB, at the 10 GB
limit: 110 Linux caches (5,495 MiB) and 106 Windows caches (4,772 MiB). Of those, 88 Linux and 86 Windows caches
were saved by pull requests.

## Changes in Detail

1. `.github/actions/deps-restore`: computes the key `deps-v1-<os>-<job>-run-<run id>-<attempt>`. It restores
   the newest cache with the prefix `deps-v1-<os>-<job>-run-`, counts the files in the two directories, and
   runs the job's prefetch commands. Each command gets five attempts, 10, 20, 40 and 80 s apart. A command that
   still fails is only a warning, and the step that needs it fails as it did before.
2. `.github/actions/deps-save`: on a push to main, saves under that key when the job added files since the
   restore. A run that fetched nothing saves nothing. A run that stopped part-way still keeps what it fetched,
   and the next run fills the gap.
3. `ci.yml`: Structure, Lint, Test, Babashka minimum version, Build and the Windows test job each restore their
   own cache and run deps-save at the end. Babashka minimum version gains a cache. The Windows job restores
   without a prefetch; its per-PR saves were half of the storage.
4. `pr-size.yml` restores Structure's cache (bb.edn's dependencies) and no longer saves.
5. `copilot-code-review.yml` restores the Structure, Build and Babashka minimum version caches, whose jobs run
   the same three commands on main.

### Why one cache per job

A single cache that holds every job's dependencies needs a prefetch that resolves every classpath the jobs build.
`poly test` builds each project's classpath in its own JVM, adding each brick's `:test` alias dependencies, and
`build.clj` builds bases with dependencies it lifts from the projects. A prefetch list would have to copy that
logic and keep it in step. A per-job cache holds what that job's own run on main fetched, so it is complete
without that list. The prefetch lists in `ci.yml` cover only the classpaths the clojure CLI builds. If one goes
stale, the job loses the retries for that classpath, not its cache.

Run 1 of this PR started from empty and saved these caches: Test 110.5 MiB, Lint 76.1 MiB, Build 55.0 MiB,
Structure 23.1 MiB, Windows test 8.8 MiB and Babashka minimum version 5.6 MiB, 279.1 MiB in all. Because a save
happens only when the cache grew, a deps.edn change that adds only `:local/root` bricks does not write new
caches.

### Cache lifetime

1. Every run of a job restores that job's newest cache, so the newest cache stays recently used. Older per-run
   keys of the same job are no longer read, and GitHub's least-recently-used eviction removes them first when
   the repository nears its 10 GB limit. The per-run keys therefore do not accumulate past the limit.
2. The old `clojure-*` caches are not deleted. Nothing in `ci.yml`, `pr-size.yml` or the Copilot setup restores
   them any more, so the same eviction removes them as the new caches are written.
3. Overlapping pushes to main can both restore the same cache. If both fetched new dependencies, the one that
   saves last becomes the newest cache and lacks what only the other one fetched. The next run that needs those
   dependencies fetches them once more and saves, because its cache grew. Serializing the jobs across main runs
   would close that gap but queue every main run behind the previous one; the scheme accepts the occasional
   repeated fetch instead.
4. Old artifact versions stay in a job's cache, because each save starts from the last restore. The `deps-v1`
   prefix in `deps-restore` is the reset: changing it to `deps-v2` starts every job's cache from empty.

## Testing Plan

No test changes: this PR changes CI configuration only, and the repository has no test harness for workflows.
Adding one would change what CI runs. This PR's own CI runs are the verification.

No `deps-v1` cache exists on main until this PR merges, so a PR run could only show restores that found nothing.
For the evidence below, a temporary commit let this PR's own runs save their caches. The next commit removed
it, and every run after that used the final workflow code. A cache saved by a PR run is scoped to that PR's ref
(`refs/pull/2836/merge`): main and other PRs cannot restore it, so the temporary saves affect no one else. The
first push to main after the merge starts cold and saves the first `deps-v1` caches main and PRs use.

1. Run 1, head 86de71826 (temporary clause in): CI 48864940279, pr-size 48864940292, Copilot setup
   48864940260. Every restore logged `Cache not found`, every job fetched its dependencies, and each CI job
   saved one `deps-v1-…-run-48864940279-1` cache. All jobs passed; no prefetch command needed a retry.
2. Run 2, head c433dbcb6 (temporary clause removed): CI 48872271684, pr-size 48872271536, Copilot setup
   48872271579. Every restore logged `Cache restored from key: deps-v1-…-run-48864940279-1`. All jobs passed.

Maven Central and Clojars artifacts downloaded per job, counted as `Downloading: … from central|clojars` lines
in each job's log. The main column is run 48843231655 under the old scheme. The 162nd download line in its
Lint job was the clj-kondo zip from GitHub, not a Maven artifact.

| Job | Main 48843231655 | PR run 1 (empty cache) | PR run 2 |
|---|---|---|---|
| Structure | 0 | 287 | 0 |
| Lint | 161 | 314 | 0 |
| Test | 240 | 644 | 0 |
| Babashka minimum version | 49 | 49 | 0 |
| Build | 52 | 458 | 0 |
| Test (Windows) | 0 | 61 | 0 |
| PR Size | not in that run | 48 | 0 |
| Copilot setup steps | not in that run | 458 | 0 |

On run 2 every CI job's deps-save logged equal counts, for example Test's
`Dependency files: 1814 after the restore, 1814 now.`. A main run in the same state would therefore not save.
With every dependency present, the prefetch on run 2 took about 11 s in Test and Lint and 4 s in Structure and
Build.

### Only confirmable after merge

1. That the first push to main saves one `deps-v1-Linux-<job>-run-…` cache per job, and `deps-v1-Windows-…`
   for the Windows job.
2. That later PR runs restore those main caches. This PR's runs restored caches saved in its own scope.
3. That the old `clojure-*` caches are evicted as the new ones are written.

## Deployment Plan

Merge. The first push to main after the merge finds no `deps-v1` cache, fetches each job's dependencies once
(with the prefetch retries), and saves. PRs opened before that save restore nothing and download as before.

## Related Issues/PRs

Follow-up: `release.yml` and `bump-standards.yml` still use the old `clojure-<os>-<hash>` key with
`actions/cache`. Release builds the CLI as the Build job does, so it could restore Build's cache instead.

## Checklist

- [x] Each job's cache saved only on a push to main, and only when it grew
- [x] PR, pr-size and Copilot runs restore only
- [x] Prefetch with retries and backoff, never failing a job by itself
- [x] `set -o pipefail` in every piped `run` block added
- [ ] Main's first save confirmed after the merge
