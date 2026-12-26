<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(publish-effect): make a write at most once, and ask what became of a lost one

## Layer

`publish-effect`: its third function, `deliver!`. Nothing calls it yet; the pipeline runner does in a later PR.

## Overview

`deliver!` has a service apply one named write. The write is on disk before it is sent. When its answer is lost or its
process dies, the next attempt asks the service by the write's key before it sends anything.

## Motivation

Third part of #2426. Today a publish stage that is interrupted cannot know whether its sink got the write. Sending it
again may write twice, and not sending it may lose it.

## Changes in Detail

1. `deliver!` takes the key's turn (`turn.clj`, from the PR below). While another delivery of the key runs on the
   machine, it sends nothing and returns `:unknown`.
2. `deliver!` then reads the attempts that are on record for the key. A last attempt that was to write something else
   makes this one a `:conflict`, whatever became of it.
3. After an earlier attempt, the service is asked by the key before anything is sent, also when that attempt was
   refused. It is not asked when the record already says that the write was applied:

   | The service says | What `deliver!` does | Status |
   | --- | --- | --- |
   | it applied this write | sends nothing | `:applied` |
   | it applied another payload under the key | sends nothing | `:conflict` |
   | it never got the key | sends the write under the same key | by its answer |
   | nothing | sends nothing, and leaves an open attempt open | `:unknown` |

4. Each attempt gets its own grant and its own record, with an id made from the key and the attempt's number.
5. Just before the write goes out, `deliver!` checks three things: the target's revision, the grant, and that this
   process still owns the pipeline's attempt. The revision comes first because reading it may take long, and the grant
   may be revoked meanwhile. When a check fails, nothing is sent and the status is `:refused`.
6. When an attempt is refused, the service is asked by the key once more. An earlier attempt may have arrived late, or
   lost its record, and may be what moved the target. The status is then `:applied`, or `:unknown` when the service
   does not say.

## Design Notes

1. The service must apply a key at most once and be able to say what became of it. A service that cannot do both must
   not be given to `deliver!`.
2. The service is a map of three functions, so this component depends on no connector.
3. A second delivery of a key could wait for the first one instead. It does not, because a write may take minutes. The
   next attempt finds what the first one did. The lock holds on one machine only; between machines the service must drop
   the second write itself.
4. A caller can go on with a write of an earlier run by giving that write's key. When this machine has no record of it,
   the status is `:unknown` and nothing is sent.
5. The revision can still change between the check and the write. Only the service can rule that out, so the write
   carries the revision that it expects.
6. A write costs one grant, one lock file and three writes of its record.
7. Records survive a killed process. The effect store does not flush them, so a power loss may lose one. The next
   attempt then sends the write under the same key, and the service drops it if it has it already. When that write
   moved the target, the next attempt is refused before it is sent, and asks the service by the key.
8. The service's answer is kept only in an attempt that is still open: one whose write went out with no answer. When
   the service confirms a write after its attempt was refused or its record was lost, no open attempt is left to
   hold the answer, and a finished record cannot take a new one. The delivery returns `:applied`, but the next
   delivery of the key asks the service again, and returns `:unknown` if the service cannot be reached. It never
   sends the write again and never answers wrongly. Keeping the answer would need a record of an observation made
   without a write. A new attempt cannot be that record: it would need a grant for a write that is never sent, and
   would say that the write was under way.

## Testing Plan

`delivery-test` uses a service kept in memory that counts the writes it gets:

1. A write delivered twice reaches the service once, also when the first answer was lost.
2. A write that never arrived, or was refused, is sent again under the same key once the service says it has none.
3. The service says nothing, cannot be reached, or leaves out the status or the hash: the attempt stays open.
4. Another payload under a used key is a conflict.
5. Nothing is sent when a check fails, when a record is damaged, or when records cannot be kept.
6. The answer to a write cannot be recorded: the attempt stays open, and the next one asks.
7. The record of an applied write is lost: the revision check stops the next attempt, which then finds the write by its
   key.

`racing-delivery-test` covers what happens meanwhile:

1. An earlier attempt arrives after the service said that it has none, and the target moves or the grant goes.
2. Another delivery of the key starts in this process, or another process holds the key.
3. Somebody else settles the attempt while its write is out.
4. Another tenant, revision or target under a used key is a conflict, also when the service cannot be asked.
5. An interrupt during the write stays set for the caller.

I also broke the code in 18 places, one at a time. Examples are skipping the question to the service, the turn, the
ownership check, or the record of an earlier attempt. The tests noticed each one.

## Deployment Plan

None.

## Related Issues/PRs

Part of #2426 (tracker #2421). It builds on the PR that names and authorizes a write.

## Checklist

- [x] No path sends a write before the service has said that no earlier attempt was applied.
- [x] No path sends a write before its intent is on disk.
- [x] The grant and the ownership are checked after the last call to the service that comes before the write.
