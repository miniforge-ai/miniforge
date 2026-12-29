<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(runtime-signing): grants and effects are signed through the key custody

## Overview

Grants, decision envelopes and effect records are now signed and verified
through the `KeyCustody` port. The `runtime-signing` interface no longer
hands out the key. A stored signature names the key that made it.

## Motivation

The hosting-target contract (issue #2734, need 4) says key material never
leaves the custody. The port exists, but the code that signs authority
still loaded the key file itself. A target that keeps its key in a key
service could not have signed anything.

## Layer

Application, in four components. `decision-envelope` gains a dependency on
`runtime-signing` for the signature's schema. Every project that includes
the first already includes the second.

## Changes in Detail

1. `runtime-signing`:
   1. `sign` and `signed?` take a custody where they took the key's bytes.
      `sign` returns `{:signature/key-id :signature/value}`. A value it
      cannot encode gives an `:invalid-input` anomaly, where it threw.
   2. `runtime-custody` is the custody that signs what this runtime issues:
      the local key file, as before.
   3. `load-or-create-key!` leaves the interface.
   4. `Signature` is the schema of a stored signature. It replaces three
      copies of a 64-hex pattern.
   5. `value.clj` replaces `hmac.clj`. The custody makes the HMAC now.
      `canonical-bytes`, which workflow identities use, comes from it.
   6. `check` answers true or false, or with the custody's anomaly when it
      cannot tell, as when the key is out of reach.
2. `execution-grant` and `effect-transaction` sign and verify through
   `runtime-custody`. Their `try` around signing goes, since `sign` no
   longer throws.
   1. `check-signature` and `check-binding` return the custody's anomaly
      during a key outage, as they returned the key file's, so the commit
      stays retryable.
   2. `check-binding` asks the custody once for each signature. A key that
      changes between the two fails the second.
3. `decision-envelope`, `execution-grant` and `effect-transaction` use
   `Signature` in their schemas.

## Design

1. A signature stored before this change is bare text with no key id. It is
   read as a claim on the key in use now, so stored grants and waiting
   proposals stay valid. The easier option was to refuse them. The grant
   store checks the schema on read, so old grants would have become
   unreadable, and a merge waiting for approval would have failed.
   When the custody cannot say which key is in use now, checking such a
   signature returns that outage. It is not read as a rejection. Only bare
   text takes that path: any other signature goes to the custody to check,
   even one shaped like an outage.
2. The signed bytes and the code over them have not changed. Only the
   stored form has.
3. `bind` now reports a record it cannot encode even when the key cannot
   load. It used to return such a record unsigned.
4. `runtime-custody` has one answer today. Choosing another adapter by
   configuration belongs with the suite command, which reads the target's
   configuration.

## Testing Plan

1. `runtime-signing`: a fixed signature, computed with Python, verifies as
   bare text for its own value and key only. A custody that accepts
   anything still yields no signature for a value that cannot be encoded.
   For a signature stored in the old form, a custody that cannot give its
   key id returns its outage. It does so even when it would refuse the claim.
   A signature shaped like an outage is refused by a working custody.
2. `execution-grant`:
   1. A grant signed by a stand-in for a key service, whose signature is
      not hex, is valid, stored, read back and verified.
   2. A grant signed under another key does not verify.
   3. A custody that cannot sign issues nothing.
   4. A grant stored in the old form still verifies, and not once altered.
3. `effect-transaction`:
   1. A record stored in the old form commits.
   2. A custody that cannot sign leaves the record unsigned, and commit
      refuses it. So does a record signed under another key.
4. A custody whose key file cannot be made stands in for a key outage. A
   proposal is not saved, and a commit returns the outage and can be retried.
5. Fifteen deliberate changes to the moved code were each caught by a
   test.

## Deployment Plan

Merge to main. An older build reading a store this version
wrote refuses the new signatures, so grants and waiting proposals made
after the upgrade do not survive a downgrade.

## Related Issues/PRs

1. #2734: the issue this is part of. #2957 and #2972: the port.
2. #2269, #2270 and #2275: the signing key, signed grants and signed
   envelopes.

## Checklist

- [x] Tests written with the code
- [x] Contract and signature status updated
- [x] No new external dependency
