<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(publish-effect): name and authorize one write of a publish stage

## Layer

New component `publish-effect`, with the first two of its three functions. Nothing calls it yet; the next PR adds
`deliver!`, which makes the write.

## Overview

A pipeline's publish stage writes to services outside this machine. This PR gives each write a key that stays the same
in every attempt, and a grant that covers only that write.

## Motivation

Second part of #2426. When the answer to a write is lost, the next attempt must be able to ask the service whether that
write was applied. Both need a name for it that does not depend on the process that asks.

## Changes in Detail

1. `operation` names the write of a payload. Its key comes from the tenant, the run, the stage, the target and the
   revision that the target must still have.
2. `local-authority` is the authority of whoever runs a pipeline on this machine. For each write it issues an
   `:effect/publish` grant and a signed decision, and keeps the grant in a directory.
3. `service.clj` reads what the service behind a sink says. It may be asked whether it applied a write, what became of a
   key, and whether the target has moved. Only a clear answer counts. `deliver!` is its only caller, in the next PR.
4. `turn.clj` lets one delivery of a key run at a time on a machine, with a file lock that ends with its process.
   Another one is refused at once. `deliver!` uses it in the next PR. The interface of `effect-transaction` now has
   the lock that its records already use, and `turn.clj` takes it from there.
5. The component is in the development paths and in the `data-foundry` project. Nothing there uses it yet, so
   `workspace.edn` lists it as necessary.

## Design Notes

1. The payload is not part of the key. If it were, a changed payload would look like a new write, and the service would
   get both.
2. A payload must read back from its EDN text as itself. An object prints as another text in each process, so a later
   process could not compare its hash. The symbol `nil` prints as the text of another value, and the two would share one
   hash. Instants are allowed: the hash covers their nanoseconds. A payload is also refused when one of its maps has a
   key that is or holds a collection other than a vector. content-hash leaves map keys as they are, so such a key
   prints as it was built: a map or a set in the order of its entries, a list as `(1)` where an equal vector prints
   `[1]`. Two equal payloads could then get two hashes.
3. An authority is a map of two functions. Another one can ask an organization's own system, and `deliver!` will not
   know the difference.
4. The local authority allows every write that a run plans. What it adds is a record of each, and a way to revoke one
   before it is sent.
5. A process loses its file lock when it opens and closes the same file again. A second delivery in one process would so
   let another process in. `turn.clj` therefore remembers which keys this process has, and does not open their files.
6. Equal numbers that are spelled apart hash apart: `1` and `1N`, `1.0M` and `1.00M`. A reconciliation that rebuilt
   the payload with the other spelling would find the write applied with another payload. It cannot find a changed
   write applied with the same one.

## Testing Plan

`interface-test`:

1. The key is the same for another payload, and differs for another tenant, run, stage, target or revision.
2. A write is refused when an id or the key is not a UUID. It is also refused when its target or revision is blank or
   holds half of a surrogate pair, which UTF-8 encodes as a question mark.
3. So is a payload that does not read back as itself, such as a symbol that prints as `nil`, and one with a map key
   that holds a map, a set, a list or a seq. Keys of scalars and vectors are hashed.
4. The local authority's grant covers the write it was asked for and not one to another target. The commit of an effect
   accepts it with its decision.
5. A request without a target gets no grant.

`service-test`, against services that give one answer each:

1. A write has succeeded or failed only when the service says so. No answer, an unknown status, an anomaly and an
   exception all leave it unknown. So does an anomaly of the older shape that has a status beside its message. A key
   that was applied without a payload hash is no answer either.
2. A target whose revision differs or cannot be read stops the write. A write that expects no revision asks for none.
3. An interrupt stays set for the caller, whichever of the three functions it reaches.

`turn-test`:

1. While one delivery of a key runs, another one is refused: one in the same process, and one that finds the file lock
   taken. Other keys and other directories are free.
2. The key is free again after the delivery has ended or has thrown.
3. There is no turn where the lock file cannot be made, or where the directory's path cannot be resolved.
4. What the delivery returns comes back unchanged, also a `:conflict` of its own.
5. A delivery refused in the same process does not open the lock file.

I also ran two processes against one key. The second one was refused, also after a second delivery in the first process.
Without the note of the keys that this process has, it got in.

## Deployment Plan

None.

## Related Issues/PRs

Part of #2426 (tracker #2421). It needs the `:effect/publish` grant class, which #3037 added.

## Checklist

- [x] The key depends only on who writes what where.
- [x] No connector or pipeline component is a dependency.
- [x] No answer of a service that is unclear counts as success or as failure.
