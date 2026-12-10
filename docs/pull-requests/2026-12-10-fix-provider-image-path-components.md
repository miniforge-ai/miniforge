<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(agent-environment-kubernetes): image path components are nonempty

## Overview

The Kubernetes provider's `PinnedImage` schema now requires each repository path component of an image reference
to be nonempty and to follow the OCI distribution-spec component grammar. Its repository part was one character
class that included `/`, so `docker.io//busybox@sha256:<64 hex>` passed settings validation, both as
`:kubernetes/image` and as a service's `:service/image`. Each registry host label must now also be an RFC 1123
label: the old `[a-z0-9-]+` accepted `-docker.io`, `docker-.io` and `reg-:5000`. This matches the readiness
check's image rule from #2752.

## Motivation

Settings validation is meant to refuse an image reference the node's runtime would reject or resolve differently.
An empty path component, a trailing slash, or a component that starts or ends with a separator is not a valid
repository name, and a host label that starts or ends with a hyphen is not a valid host name. The provider should
refuse these when settings are checked, not when a pod fails to pull.

## Changes in Detail

1. `settings/PinnedImage`: the repository part is now one or more components joined by `/`, each matching
   `[a-z0-9]+(?:(?:[._]|__|-+)[a-z0-9]+)*`.
2. Each registry host label, in a dotted host or a host with a port, matches
   `[a-z0-9](?:[-a-z0-9]{0,61}[a-z0-9])?`: no hyphen at either end, at most 63 characters. The port, `localhost`,
   tag and digest rules are unchanged.
3. Both patterns are named, `host-label` and `path-component`, in a `let` inside `PinnedImage`, not as top-level
   vars.
   `PinnedImage` is a layer-0 value; if it referred to another layer-0 var, stratum inference would move it to
   layer 1, `Settings` to layer 2 and `failure` to layer 3, giving four layers, which SL003 refuses.
4. `PinnedImage` is the only image-reference check in the component. `manifests` and `handle` use the validated
   value as-is.

## Not Changed

Other image-reference patterns outside this component:

1. `projects/agent-environments/test/ai/miniforge/agent_environments/fixture_shop_guard_test.clj` checks the
   fixture's image references with the old character class `[a-z0-9._/-]+`, so it has the same gap.
2. `phase-opsv`'s `kubernetes_load_schema` already requires a letter or digit on both sides of every separator,
   so it refuses empty components; it also refuses `__` and repeated `-`, which OCI allows.
3. `phase-opsv`'s `kubernetes_resource_schema` checks a pod status `imageID`, which the kubelet reports, with a
   looser class.

## Testing Plan

1. `settings_test/test-an-image-names-its-registry`:
   1. Accepts `ghcr.io/org/team/tool`, `ghcr.io/org/my__tool` and
      `registry.example.com:5000/my-org/tool.cli_v2`.
   2. Refuses `docker.io//busybox`, `ghcr.io/org//tool`, `ghcr.io/org/tool/`, `ghcr.io/org/-tool`,
      `ghcr.io/org/tool.` and `ghcr.io/org/_tool`.
   3. Accepts `my-registry.example.com/team/tool` and `reg-1:5000/tool`; refuses `-docker.io/library/busybox`,
      `docker-.io/library/busybox` and `reg-:5000/tool`.
   4. The existing rows are unchanged: no registry, a host with a dot, a port or localhost, and a valid or
      malformed tag.
2. Component suite, through the shared JVM lock: the seven test namespaces, 63 tests, 332 assertions,
   0 failures.
3. Two mutants, each caught by the new refusal rows: one restores the old path class `[a-z0-9._/-]+`, the other
   the old host labels `[a-z0-9-]+`.
4. clj-kondo and stratum-lint are clean.

## Related Issues/PRs

Follows Copilot's finding on #2752, where the readiness component's image rule had the same gap.
