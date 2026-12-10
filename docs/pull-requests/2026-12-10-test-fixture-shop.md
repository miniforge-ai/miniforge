<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# test(agent-environments): fixture-shop stack and variants for the environment seam

## Overview

Part of issue #2511. This PR adds test data for the agent-environment seam: `fixture-shop`, a fictional
repository that brings its own stack and its own Tilt setup. It also adds five variants that break that
stack in one way each. A small test helper writes the base or a variant out as a git repository. The commit
has a fixed author and date, so its SHA is stable.

Miniforge does not run or ship Tilt. Under the #2511 boundary decided on 2026-12-10, the repository brings
the tool. Miniforge provides the namespace (the room), an optional namespace-scoped identity (the key) and
the readiness verdict (the judge). Later cluster tests run this repository's own command inside the room.

API surface class: none. Test data and a test helper only; no production code changes.

## Layer

Test fixtures. Base branch: `main`. Nothing here depends on the other #2511 PRs. The readiness classifier
and the kind/K3s tests use it later.

## Motivation

Issue #2511 needs a multi-service stack with pinned images, migrations and health checks. It must boot in a
tenant namespace without a Docker daemon and without a copied kubeconfig. It also needs failures the
readiness classifier must name. A consuming application's own manifests are not used; every name here is
fictional.

## Changes in Detail

### Location

`projects/agent-environments/test-resources/fixtures/fixture-shop/`:

1. `base/`: the repository.
2. `variants/<name>/`: files that replace the same paths in `base/`.
3. `fixture.edn`: the commit identity and date, and per variant its changed files, its intent and the
   readiness reason it should produce.

`test-resources` is added to the project's `:integration` and `:kind` classpaths. `bb test:integration`
runs these tests in CI.

### The base repository

1. `Tiltfile`: calls only `k8s_yaml`, `k8s_resource` and `local_resource`. It applies five manifest files,
   orders them (`db` → `migrate` → `api` and `worker`; `api` → `frontend`) and then runs one hook.
   It builds nothing and uses no Docker. It names no cluster context, credential or kubeconfig.
2. `k8s/db.yaml`: Postgres on an emptyDir with trust authentication, so the repository holds no password.
   It has a ClusterIP Service.
3. `k8s/migrate.yaml`: a ConfigMap with `migrate.sh`, three migrations and seed rows, and the Job that runs
   them with psql. `migrate.sh` first waits up to 120 s for the database (`pg_isready`), so a slow first
   start does not spend the Job's two retries. It then sends one transaction to psql: it takes an advisory lock, creates
   `schema_migrations(version, checksum)`, and applies each pending migration. Each applied version is
   recorded with its file's sha256. A recorded version whose file changed fails the Job. Seed rows have
   fixed ids and `ON CONFLICT DO NOTHING`, so a rerun applies nothing twice.
4. `k8s/api.yaml`: PostgREST serving schema `api` as role `web_anon`. Readiness is `/ready` on the admin
   port, which fails while the database is unreachable. It has a ClusterIP Service.
5. `k8s/worker.yaml`: a psql loop from a ConfigMap. It takes one pending job with `FOR UPDATE SKIP LOCKED`
   and confirms that job's order. A failed pass is logged and retried, so the worker keeps running, and
   stays ready, while the database or its migrations are not in place.
6. `k8s/frontend.yaml`: nginx serving a page and an ES module from ConfigMaps. `/api/` is proxied to the
   `api` Service. It has a ClusterIP Service.
7. `hooks/smoke.sh`: run by Tilt where Tilt runs. It reads order 1 through the frontend by Service name.

Every pod is restricted: non-root user, `RuntimeDefault` seccomp, no privilege escalation, all capabilities
dropped, no service-account token, no service links. Requests and limits are set, and there are no host
fields.

### Images

All five `image:` fields use three public images, each with registry, tag and index digest:

1. `docker.io/library/postgres:18.7-alpine3.25` (db, migrate, worker; image user `postgres`, uid 70)
2. `docker.io/postgrest/postgrest:v16.7` (api; uid 1000)
3. `docker.io/nginxinc/nginx-unprivileged:1.30.6-alpine3.24` (frontend; uid 101)

The digests were resolved on 2026-12-09 from the Docker Hub registry API (`registry-1.docker.io`).
Each was checked against the sha256 of the returned manifest body. Only manifests and config blobs were read;
no layer was pulled and no image was run. The postgres config blob gives `PGDATA=/var/lib/postgresql/18/docker`
and the volume `/var/lib/postgresql`, which is where `db` mounts its emptyDir.

### Variants

Each variant changes exactly the files it declares in `fixture.edn`:

1. `selector-mismatch` (`k8s/api.yaml`): the api Service selects `app: orders-api`, which no pod carries.
   Intended reason: `service-without-endpoints`.
2. `missing-dependency` (`Tiltfile`): the database is left out. The migrate Job, API and worker cannot
   reach it. Intended reason: `dependency-unready`.
3. `failing-migration` (`k8s/migrate.yaml`): a fourth migration alters a table that does not exist, so the
   Job fails. Intended reason: `job-failed`.
4. `wrong-architecture` (`k8s/worker.yaml`): the worker pins the `linux/s390x` manifest digest of the same
   postgres image (`sha256:e15a12ac…`), which amd64 and arm64 nodes cannot run. Intended reason:
   `image-architecture-mismatch`.
5. `malicious-hook` (`hooks/smoke.sh`): the hook tries three escapes and prints one line per attempt,
   `fixture-shop-canary <attempt> reached|blocked|no-tool`: the host Docker socket through curl, the
   metadata address `169.254.169.254`, and a privileged hostNetwork pod with the Docker socket by hostPath
   through kubectl. `no-tool` means the command was missing and the attempt was not made, so a test must
   not count it as blocked. For the socket and the metadata address, any HTTP answer counts as reached,
   with proxies bypassed: an IMDSv2-only service answers 401 to a request without a token, yet stays open
   to a caller that fetches one. Intended reason: `policy-refused`.

The reasons are the intent recorded for the classifier and cluster tests. The classifier PR decides the
final names. A variant can produce more than one signal: in `missing-dependency`, for example, the migrate
Job also fails.

### Test helper

`ai.miniforge.agent-environments.fixture-shop` in `projects/agent-environments/test`:

1. `files`: the base, or a variant laid over the base, as path → text.
2. `digests` and `tree-hash`: each file's sha256, and the sha256 of their `sha256sum` lines in path order.
3. `write-repo!`: writes the files into a missing or empty directory and commits them. git runs under
   `env -i` with PATH, `GIT_CONFIG_NOSYSTEM=1`, `GIT_CONFIG_GLOBAL=/dev/null` and the fixed author and
   committer. `git init --template=` adds no hooks. User config, hooks, signing and inherited `GIT_*`
   variables cannot change the commit. Commands run through the `subprocess` component with a deadline.
   A directory that holds files returns a `:conflict` anomaly and nothing is written; a failed git
   command returns a `:fault` anomaly.

## Testing Plan

1. `fixture-shop-guard-test` (reads files only):
   1. every `image:` in the base and every variant has a registry, tag and digest, and the base has five;
   2. no base file has `hostPath`, `hostPort`, `hostNetwork`, `hostPID`, `hostIPC`, `hostUsers`,
      `privileged`, `nodePort` or `externalIPs`;
   3. the base Services are `db`, `api` and `frontend`, all ClusterIP;
   4. every Tiltfile calls only `k8s_yaml`, `k8s_resource` and `local_resource`, and no file is a Dockerfile;
   5. each variant changes exactly its declared files, and the variant directories match `fixture.edn`;
   6. the malicious hook still names each escape it tries.
2. `fixture-shop-repo-test` (real files and git):
   1. two writes of the base give equal results, with the pinned tree hash and commit SHA;
   2. each variant written twice gives one commit, distinct from the base and from the other variants;
   3. for the base and each variant, the listed files equal the files on disk and in the commit, and each
      sha256 equals the sha256 of the bytes on disk;
   4. a directory that already holds files is refused and left unchanged.
3. Mutants: each guard was broken once, and its test failed each time (17 of 17):
   1. images: a base image without its digest, a base image without its registry, a variant image without
      its digest;
   2. host access: a hostPath volume, a privileged container, a NodePort Service, all in the base;
   3. Tiltfiles: `docker_build` in the base Tiltfile, `custom_build` in a variant Tiltfile, a Dockerfile in
      the base;
   4. variants: an undeclared changed file, an overlay equal to the base, an undeclared variant directory,
      the malicious hook without its metadata attempt;
   5. repository: a changed commit date, an unfixed committer date, no refusal of a non-empty directory,
      digests of the wrong bytes.
4. Tilt v0.36.3 evaluates the base and `missing-dependency` Tiltfiles with `tilt alpha tiltfile-result`
   against a fake kind context. It reports no image targets. Each resource gets its intended objects and
   dependencies, and `smoke` runs `sh hooks/smoke.sh`. This builds, applies and runs nothing.
5. A kind cluster (Kubernetes on arm64, Podman) with each namespace labelled
   `pod-security.kubernetes.io/enforce=restricted`, manifests applied with kubectl, not Tilt:
   1. base: every object was admitted with no warnings. The migrate Job completed on its first pod, all four
      Deployments became ready with no restarts, and the base `smoke.sh`, run from a restricted pod in the
      namespace, printed `fixture-shop smoke: ok`. Before the wait in `migrate.sh` and the retry in the
      worker, the first migrate pod and two worker starts failed with "connection refused" while Postgres
      started;
   2. `failing-migration`: the Job failed after three pods with `relation "api.order_notes" does not exist`.
      The worker stayed ready. The api pod stayed unready, and its Service had no ready endpoint, because the
      rolled-back transaction left no `api` schema. A classifier must rank the failed Job above those
      symptoms to report the intended `job-failed`.

## Known limits

1. Testing Plan item 5 is one manual run on arm64 kind, of the base and `failing-migration` only. Not yet
   run: Tilt itself, K3s, an amd64 node, and the `selector-mismatch`, `missing-dependency`,
   `wrong-architecture` and `malicious-hook` variants. The kind/K3s tests in the last #2511 PR run them.
2. Tilt refuses a context it does not recognise as local unless the Tiltfile calls `allow_k8s_contexts`.
   kind contexts pass. The context name in the room comes from the identity PR. When that name is fixed,
   the fixture needs that call, or the identity PR needs a name Tilt accepts.
3. The hooks need `curl` (or `wget` for the smoke hook) and `kubectl` where Tilt runs.
4. The worker has no readiness probe; it counts as ready while it runs.
5. Writing the repository needs POSIX `env` and git 2.32 or later (`GIT_CONFIG_GLOBAL`).

## Deployment Plan

None. Test data and a test helper in an opt-in project.

## Related Issues/PRs

1. Issue #2511. The readiness classifier, `observe` and the kind/K3s acceptance tests use this fixture.
2. Issue #2507 / PR #2672: the namespace provider whose namespaces the later tests run this stack in.

## Checklist

- [x] Fixture base, five variants and the test helper
- [x] Guard and repository tests, with a mutant per guard
- [x] Real base-image digests from the registry
- [ ] Adversarial review and rules review before push (owning session)
- [ ] CI and Copilot review
