<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(agent-environment-readiness): readiness checks, observed state and a verdict classifier

## Overview

For issue #2511: the first values of the readiness judge. An environment's requester declares, as data,
the checks that mean its environment is ready. A provider reports what the environment's workloads look
like in a provider-neutral shape. A pure classifier turns that state and the check results into a
verdict: ready, or the reason that decides it, with that reason's fixed nonzero exit code.

API surface class 1: in-process EDN. Nothing calls the new component yet.

## Layer

Foundations: a new opt-in component, `agent-environment-readiness`, in the `agent-environments`
project only. Base branch: `main`. No existing component changes.

## Motivation

The requester's own tooling (Tilt or anything else) and its stack stay outside miniforge. Miniforge
provides the isolated environment, an optional key scoped to it, and a judge of readiness the
requester cannot talk into a yes. The tooling's own exit code is not that judge: a command can exit 0
while a Service has no endpoints or a migration Job failed. The judge needs a declared meaning of
ready, a shape for what it observes, and one fixed mapping from what it observes to a reason and an
exit code. This PR adds those values. Running checks and reading a cluster come later.

## Changes in Detail

1. `schema`: value schemas the other namespaces share, such as Service names, ports, digest-pinned
   images and cluster DNS names.
2. `declaration`: the declaration, contract `agent-environment-readiness/v1`. Closed maps throughout:
   1. `:declaration/timeout-seconds` and at least one check, each name declared once.
   2. Four check kinds, each with a name and a timeout:
      1. `:check/http`: a Service name, a port, a path and the expected status;
      2. `:check/tcp`: a Service name and a port; it passes when it connects;
      3. `:check/command`: an argv, expected to exit 0;
      4. `:check/image`: a digest-pinned check image and an argv, expected to exit 0.
   3. A Service name is an RFC 1035 label, so it has no dots and names no host or address. No check
      has a host, host port, node port or URL key. An image must name its registry and a sha256
      digest, by the Kubernetes provider's settings pattern, except that each registry host label
      must be an RFC 1123 label and each repository path component must be nonempty and follow the
      OCI distribution grammar.
3. `observed`: one provider-neutral read of an environment: its UID, namespace and cluster domain,
   admission refusals, workloads with their kind and desired and ready counts, each pod's node
   architecture, image architectures and waiting and terminated reasons, Services with their ports
   and ready endpoints, and Jobs as running, succeeded or failed. The cluster domain is required:
   clusters can set one other than `cluster.local`. Its labels are at most 63 characters and it is
   at most 121 in all, so every endpoint name built from it is a valid DNS name of at most 253.
4. `verdict`: the evidence (an observed state, at most one result per check, the requester's command
   exit code if it exited) and the verdict shape. A check result holds exactly one observation: a
   status, a connection, an exit code or a timeout. An endpoint reference is a Service name, its
   `<service>.<namespace>.svc.<cluster domain>` name, a port and the environment UID; it has no
   host port.
5. `reasons` and `resources/config/agent-environment-readiness/reasons.edn`: eight reasons in
   precedence order, exit codes 80 to 87:
   1. `policy-refused`: admission refused an object;
   2. `image-architecture-mismatch`: an image was not built for its pod's node architecture;
   3. `job-failed`: a Job failed, such as a migration;
   4. `service-without-endpoints`: a Service selects no ready endpoint, as a selector mismatch does;
   5. `dependency-unready`: a workload has fewer ready replicas than desired, or a Job is running;
   6. `check-failed`: a check saw something other than its expectation, or ran out of time;
   7. `readiness-timeout`: a declared check has no result, so it did not finish before the
      environment's timeout;
   8. `command-failed`: the requester's command exited nonzero.
6. `classifier/classify`: one step per condition and subject, such as
   `:workload-ready/deployment.api` or `:check-passed/api-health`. A workload's subject is its kind
   and name, so a Deployment and a StatefulSet with one name give two steps. A failed step names its
   reason and what it saw: a workload's pod reasons, admission's messages, the images built for
   another architecture. The verdict is ready when no step failed; otherwise its reason is whichever
   failed reason comes first in precedence order, not whichever step failed first. Endpoints are
   listed only when ready.
7. `interface`: the schemas, `classify` (an `invalid-input` anomaly when the declaration or the
   evidence fails its schema) and `reasons`.
8. Wiring: the brick joins the `agent-environments` project, the dev and test aliases, and the
   opt-in list in `development/test/opt_in_profile_test.clj`, which keeps it out of every default
   project.

## Design Notes

The requester's command never decides readiness. Exit 0 adds nothing: every declared check must pass
and every observed workload, Service and Job must be ready. Exit nonzero fails the verdict, but with
the lowest precedence, so a more specific diagnosis wins when there is one. At least one check is
required, so a verdict can never be ready on an empty declaration.

A check target is a Service name, not a full DNS name. The judge resolves it as
`<service>.<namespace>.svc.<cluster domain>` in the environment's own namespace, which the requester
does not choose. This restricts how a check names its target, not where its traffic goes. An
ExternalName Service, or a Service without a selector whose endpoints are outside addresses, can
lead out of the namespace, and neither the declaration nor the observed state refuses one. Trusted
runtime policy confines destinations: a NetworkPolicy on the environment's namespace, and an
admission policy that refuses ExternalName and selectorless Services. This PR adds neither. Endpoint
names are built the same way from the observed cluster domain; the endpoint reference schema checks
their shape, not which domain they name.

Object names (pods, Jobs, workloads) follow Kubernetes' subdomain check, which caps only the total
length. The cluster domain and endpoint names also cap each label at 63 characters, as DNS does.

A root cause comes before the symptoms it causes. A failed migration Job can leave the API that
needs its schema unready, so the API's Service has no ready endpoint. All three steps fail; the
verdict is `job-failed`. Each reason's exit code follows its place in this order.

The exit codes start at 80 to stay clear of shell codes (1, 2, 126 and above) and sysexits (64 to 78),
so a caller can tell a verdict from a crash. `reasons.edn` is the one place they are set.

The verdict does not record which reasons are worth waiting out. A caller that polls decides that;
this PR defines one snapshot's verdict.

Departures from the plan, all from the 2026-12-10 design change:

1. The stack profile is gone: no services, database, migrations, runner or flows of the requester's
   stack are described. So is the profile hash; nothing here is a request's template hash.
2. The component is `agent-environment-readiness`, not `agent-environment-stack`.
3. The reasons are generic Kubernetes diagnoses. `template-drift` is dropped; `missing-dependency`,
   `selector-mismatch` and `migration-failed` become `dependency-unready`,
   `service-without-endpoints` and `job-failed`.

Limits of this change:

1. Nothing runs a check or reads a cluster yet; providers fill in the observed state later.
2. A result for a check that was not declared is ignored.
3. The observed state does not refuse two workloads with one kind and name, or two Jobs with one
   name; a namespace cannot hold them.

## Testing Plan

1. `schema_test`: the fixture-shop declaration is valid. Refused: a host, an address or a host and
   port as a Service name; host, host port, node port and URL keys on every kind; ports 0 and 65536;
   a path starting `//`; a tagged-only, registry-less or newline-ended image; an image path with an
   empty component (`docker.io//busybox`, `ghcr.io/org//tool`), a trailing slash, or a component
   that starts or ends with a separator; an expected exit code of 1; an empty or blank-executable
   argv; an unknown key, kind or contract; a qualified check name; no checks; a check declared twice.
   Accepted: image paths of several components, with separators inside a component. Registry hosts:
   `-docker.io`, `docker-.io` and `reg-:5000` are refused; `my-registry.example.com` and
   `reg-1:5000` are accepted.
2. `evidence_test`: the fixture observed state and evidence are valid. Refused: an unknown key at the
   state, workload, pod, image, Service and Job levels; a missing or malformed cluster domain, one
   of 122 characters, or one with a 64-character label; a missing workload kind or one with a dot;
   two results for one check; a result with two observations or none; an endpoint reference with a
   host port, node port or host, a DNS name outside the cluster, or a 64-character domain label. A
   121-character cluster domain and 63-character domain labels are accepted.
3. `reasons_test`: the table is in precedence order with exit codes 80 to 87; the table schema
   refuses a duplicate or zero code.
4. `classifier_test`: ready evidence is ready with every step applied and the endpoints by cluster
   DNS name; each reason alone decides, with its exit code and no endpoints; with several reasons the
   first in precedence decides and every one is recorded; checks pass only on their expectation;
   command exit 0 never makes the verdict ready; failed steps carry pod reasons; a running Job leaves
   a dependency unready; a failed Job decides over the unready API and endpoint-less Service it
   leaves, which still fail their steps; endpoints use a non-default cluster domain; a Deployment
   and a StatefulSet named `api` give distinct steps; invalid input is an anomaly.
5. Component suite: 23 tests, 158 assertions. With `opt-in-profile-test`, from the repo root: 25
   tests, 165 assertions.
6. Mutations, one at a time in one JVM: 56 mutants, each caught. They remove each closed map, the
   Service-name, port, path, image and cluster DNS patterns, the exit-0 expectation, the argv's
   executable, the contract, the one-check minimum and both uniqueness checks; break the reason table
   (a duplicate code, a zero code, two reasons swapped, the table schema's checks) and precedence; and
   drop each reason from the classifier, let a missing result pass, let exit 0 mean ready, list
   endpoints when not ready and drop pod reasons from the steps. They also hardcode `cluster.local`
   again, restore the old image path class or host labels, loosen or drop the cluster domain or the workload kind,
   raise the domain's cap back to
   253 or lower it to 120, let a domain label pass 63 characters in the cluster domain or an
   endpoint name, and drop the kind from step names.
   Two restore the earlier reason table: its order, and its exit codes in the new order.
7. clj-kondo and stratum-lint are clean.

## Deployment Plan

Nothing deploys. The component is opt-in and nothing calls it yet.

## Related Issues/PRs

Issue #2511; parent tracker issue #2439.

## Checklist

- [x] Declaration schema: four check kinds, Service targets only, digest-pinned images
- [x] Provider-neutral observed state and evidence
- [x] Reason table with fixed exit codes and precedence
- [x] Pure classifier and endpoint references by cluster DNS name
- [x] Unit tests and mutations
- [ ] Gate 1 and gate 2 reviews before the first push
- [ ] CI green, Copilot threads resolved, squash-merged
