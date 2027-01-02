<!--
  Title: Miniforge.ai
  Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(control-plane): preserve wrapped failures during full stop

## Overview

Keep fatal errors and interruption visible through wrappers at the
control-plane boundaries used by full stop and workflow admission.

## Motivation

Slingshot can match a data map instead of the original exception.
Testing only the matched value allowed a wrapped Error to become
an ordinary observation. A later control could still run.

## Changes in Detail

Classify the original throwable with the resource cleanup component.
Propagate the same Error before returning any observation. Preserve
the existing interrupt outcomes. Capsule dispatch defers the flag
until it submits the remaining controls. Ordinary failures retain
their prior outcomes. Migrate every caller of the shared predicate.

During workflow start, finish journal cleanup before propagating
failure. A fatal close outranks an interrupted append. Return a refusal
to the coordinator and rethrow the original critical cause on the
waiting thread after the callback leaves the protected section.

## Testing Plan

Exercise the public capsule controller at the local fence, audit
lookup and dispatch. Wrap the same fatal cause in I/O, execution
and structured failures. Check the last attempted action. Compare
interruption with ordinary I/O and capture the flag before reporting
any test results. Run related workflow and containment suites.

## Deployment Plan

No new authority, storage change, live containment or new retry.
A fatal error is not a receipt or an assurance of containment.

## Related Issues/PRs

Fixes a [review finding](https://github.com/miniforge-ai/miniforge/pull/2499#discussion_r5121107759)
in the shared handler introduced by #3150. Applies independently of #3852.

## Checklist

- [ ] Validate both runtimes and failure paths.
- [ ] Verify applicable standards and scope.
- [ ] Pass hosted CI and both current-head reviews.
