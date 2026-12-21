<!--
  Title: Miniforge.ai
  Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
  Licensed under the Apache License, Version 2.0. See LICENSE in the repo root.
-->

# PR: check that a cluster keeps others out of what is the provider's

## Overview

This PR adds a tenth check to `run-refusal-checks`: `:check/other-principals-refused`.
It asks a cluster, as each principal the owner names, for what only the provider or the
owner's administrators may do. Each request must be refused. API surface class 1:
in-process functions and EDN values.

## Motivation

The [contract](../architecture/hosting-target-contract.md) says in its cluster section,
item 6, what a cluster must refuse tenants. Nothing checked it. Part of #2734.

## Layer

Application: a check over the Kubernetes provider, in its own component. Only the opt-in
`agent-environments` project uses it.

## Changes in Detail

1. `other_principals.clj` holds what is asked as each principal:
   1. Creating a pod, or any built-in controller that makes pods, in an environment's
      namespace, and in the namespace of the provider's account under that account.
   2. Creating a role binding in an environment's namespace.
   3. Running a command there.
   4. Taking the account's token, or impersonating it.
   5. Changing or deleting each object `install-access!` makes, the environment's
      namespace, and the role binding in it.
2. `refusal_target.clj`: a dry run of a patch, and of a delete of any object.
3. `run-refusal-checks` takes `:other-principals`: a runner for each name. At each
   level it runs after #2991's checks, so its wrong answers come last.
4. The contract's item 6 names commands and the account itself, and warns of
   Kubernetes' own `edit` role.

### Decisions

1. **The owner names the principals.** No account can list whom an owner trusts. Without
   one the check is unrun.
2. **A principal must be someone.** A caller without credentials is refused everything,
   so it shows nothing. It fails the check, and so does the provider's own account.
3. **Changes are dry runs.** Patching and deleting go through permission and admission,
   and store nothing. kubectl sends no updates or collection deletes, so permission is
   asked for those. Where it is given, admission's answer to the patch or the delete
   decides.
4. **The token is asked about, never asked for.** A successful request would hand out the
   provider's token. An owner who refuses it in admission alone sees this check fail.

## Testing Plan

1. Nine unit tests run the check against scripted API servers. A principal that may do
   everything is admitted to each thing asked for, and stores nothing.
2. On a kind cluster (Kubernetes 1.37):
   1. An account granted nothing passes.
   2. An account with the built-in `edit` role, granted cluster-wide, fails with 32 wrong
      answers. It may take the provider account's token and run commands in its pods.
   3. The cluster administrator is admitted to everything, so no request is refused for
      its form.
3. 35 deliberate changes to the code, one at a time, were each caught by the unit tests.
4. The kind test of the refusal checks was run on that cluster on its own. The rest of
   `bb test:kind` was not.
5. Items 2 and 3 ran before this branch was rebuilt on main, with #2991's checks. They
   have not been run since. The unit tests ran after: all 185 tests of the component
   pass.

## Deployment Plan

This follows #2991, which has merged. Nothing calls the checks yet outside the kind
tests. No default project contains the component.

## Related Issues/PRs

1. #2734: the issue this is part of.
2. #2991: the nine checks this joins.

## Checklist

- [x] Added or updated tests.
- [x] Updated the contract.
- [x] No default behavior changes.
