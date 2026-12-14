<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(execution-grant): grants for one write by a pipeline's publish stage

## Layer

`execution-grant`: a new effect class with its closed request and issuance policy. Nothing requests these grants yet.

## Overview

`:effect/publish` is the authority for one write that a publish stage makes to the service behind its sink.

## Motivation

First part of #2426. A pipeline's publish stage calls its sink directly today, with no authority to check or revoke.
Merge, deploy, push, pull-request comments and provisioning each have a grant for one exact effect. A publish stage
writes to services outside software delivery, so none of those classes fits.

## Changes in Detail

1. `effect-classes` gains `:effect/publish`.
2. `PublishRequest` is closed, with the run, status and preflight fields that the other requests have. It names:
   1. the tenant and the publish stage, by id;
   2. the operation key, which is the name the service knows the write by;
   3. the target, such as a document or an object;
   4. the revision that the target must still have, or nil when the write expects none;
   5. the SHA-256 of exactly what is written.
3. The policy binds all of those, with the effect id and the run id. A grant covers one write, lives 15 minutes and
   cannot be delegated.

## Design Notes

1. The field for the revision is required even when it is nil. A grant for a write that expects no revision does not
   cover one that does, and the reverse.
2. `:workflow-run/id` holds the pipeline run's execution id. The grant's principal comes from it, as for every other
   class.

## Testing Plan

`issuance-test`:

1. The scope of an issued grant is exactly the request's fields. A request without one of them is refused, and so is one
   whose preflight denies or whose run is not running.
2. A grant does not cover a write by another tenant, to another target, at another revision or with another content.

## Deployment Plan

None.

## Related Issues/PRs

Part of #2426 (tracker #2421). #2278 added the grants for pushes, comments and provisioning in the same way.

## Checklist

- [x] A grant names one write, and no field of it can be left out.
- [x] The existing classes and their policies are unchanged.
