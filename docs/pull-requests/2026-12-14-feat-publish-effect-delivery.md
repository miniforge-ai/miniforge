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

1. `deliver!` first reads the attempts that are on record for the write's key. An attempt that was to write something
   else makes this one a `:conflict`, whatever became of it. One whose outcome is open is settled by asking the
   service.
2. What is known then decides:

   | The service says | What `deliver!` does | Status |
   | --- | --- | --- |
   | it applied this write | sends nothing | `:applied` |
   | it applied another payload under the key | sends nothing | `:conflict` |
   | it never got the key | sends the write under the same key | by its answer |
   | nothing | sends nothing, and leaves the attempt open | `:unknown` |

3. Each attempt gets its own grant and its own record, with an id made from the key and the attempt's number.
4. Just before the write goes out, `deliver!` checks three things: the target's revision, the grant, and that this
   process still owns the pipeline's attempt. The revision comes first because reading it may take long, and the grant
   may be revoked meanwhile. When a check fails, nothing is sent and the status is `:refused`.
5. When a check stops a later attempt, the service is asked by the key once more. An earlier attempt may have arrived
   late, and may be what moved the target. The status is then `:applied`.
6. Two processes that deliver the same write at once make attempts with the same number. Only one can create the
   record. The other starts over, and finds what the first one did.

## Design Notes

1. The service must apply a key at most once and be able to say what became of it. A service that cannot do both must
   not be given to `deliver!`.
2. The service is a map of three functions, so this component depends on no connector.
3. An attempt that another process is still making looks like one that was left open. When the service has no write
   with the key yet, `deliver!` sends it again under the same key. The service then drops one of the two.
4. A caller can go on with a write of an earlier run by giving that write's key. When this machine has no record of it,
   the status is `:unknown` and nothing is sent.
5. The revision can still change between the check and the write. Only the service can rule that out, so the write
   carries the revision that it expects.
6. A write costs one grant and three writes of its record.
7. Records survive a killed process. The effect store does not flush them, so a power loss may lose one. The next
   attempt then sends the write under the same key, and the service drops it if it has it already.

## Testing Plan

`delivery-test`, against a service kept in memory that counts the writes it gets:

1. A write delivered twice reaches the service once.
2. The intent is on disk, with its grant, when the service gets the write.
3. The answer is lost after the service applied the write: the next attempt finds it and sends nothing.
4. The write never arrived: the next attempt sends it under the same key.
5. The service says nothing, cannot be reached, or answers without a status or a hash: the attempt stays open.
6. Another payload or another target under a used key is a conflict.
7. Nothing reaches the service in any of these cases:
   1. the target has moved, is missing, or its revision cannot be read;
   2. another process owns the pipeline's attempt;
   3. the grant is revoked or missing, or the authority refuses the write;
   4. the directory for the records cannot be written.
8. An interrupt while the service is asked stays set for the caller.

`racing-delivery-test`, for deliveries that overlap:

1. An earlier attempt arrives after the service said that it has none. The status is `:applied`. It is `:unknown` when
   the service no longer says, and `:refused` when somebody else moved the target.
2. Two processes start the same write at once: one request, and both report `:applied`. With other content, the second
   is a conflict.
3. Another process settles the open attempt first, and may send the write again: the result is the same.
4. The grant is revoked while the revision is read: nothing is sent.
5. Another tenant, revision or target under a used key is a conflict, also when the service cannot be asked.
6. An interrupt during the write stays set for the caller.

To check the tests, I broke the code in one place at a time and ran them. They failed each time: fourteen places in the
first version, and seventeen in the code for overlapping deliveries.

## Deployment Plan

None.

## Related Issues/PRs

Part of #2426 (tracker #2421). It builds on the PR that names and authorizes a write.

## Checklist

- [x] No path sends a write whose earlier outcome is unknown.
- [x] No path sends a write before its intent is on disk.
- [x] The grant and the ownership are checked after the last call to the service that comes before the write.
