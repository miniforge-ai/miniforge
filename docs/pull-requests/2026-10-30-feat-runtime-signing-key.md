<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(runtime-signing): runtime signing key (owner-only) and HMAC signatures

PR #2269.

## Overview

New `runtime-signing` component: a runtime-held key in an owner-only file and HMAC-SHA256 signatures over a lossless
canonical encoding. Follow-up PRs sign grants at issue and effect envelopes at mint, and verify both before an effect
commits.

## Motivation

Nothing in the runtime could sign the authority it issues. Grant and effect records on disk are trusted on their
contents, so a process that can write those stores can write authority.

## Changes in Detail

1. `sign` returns the hex HMAC-SHA256 of `canonical/encode` of a value; the encoder refuses values nested deeper than 64
  levels, so untrusted input cannot overflow a verifier's stack. The encoder sorts map entries and set members by their
  own encodings, prints strings readably under any caller printer binding, and refuses (throws) a map or set whose
  entries would encode alike instead of collapsing them, so distinct values never share an encoding. An Instant and a
  Date at the same moment are unequal values, so they carry different tags (`#inst`, `#date`). A record is refused,
  since it is unequal to the map of its fields, and so is a Float, which reads back from EDN as a different Double.
  `signed?` compares in constant time and returns false instead of throwing on untrusted input.
2. `load-or-create-key!` reads `<miniforge-home>/keys/runtime-signing.key` (or a given file), creating it when absent:
   1. The key directory is checked (see 2) before anything is created in it. The 32-byte key is written through the
     channel that creates its temporary file `rw-------` with `CREATE_NEW` (a `java.io.File` write would apply the
     umask), so the key never lands in a file someone else put at that name. It is forced to disk, then hard-linked
     into place. An existing or concurrently created key is never replaced. A parent of the key directory replaced
     between the check and the write is not detected. Every load, not only the one that created the key, forces the
     key's directory entries before it returns the key, and returns an anomaly when that fails. Another process's
     link can be visible before it is durable, and a key that signed something must survive a crash.
   2. Refused with an anomaly: a key directory that is a link, not owned by this process's owner, or writable by group
     or others; a key file that is a link, not a regular file (a FIFO would block the read), not owned by this process's
     owner, or open to other users; a file over 256 bytes or not exactly 64 hex characters after trimming. The file is
     read to EOF through a channel opened with NOFOLLOW_LINKS. "This process's owner" is the owner of a fresh directory
     the process creates under `java.io.tmpdir` (`rwx------`), compared as a principal, so a container run as a bare UID
     with no passwd entry still works. The probe never goes in the key directory: that directory's owner could replace
     it before its owner is read, and a privileged runtime would then accept their directory and key. `java.io.tmpdir`
     must be writable; one other users can write without the sticky bit leaves that race open. A found owner is
     remembered for the process; a failed probe is not.
   3. Where the file system provider has no POSIX modes (Windows), the key is created without them, and the key
     directory is not forced to disk: Windows cannot open a directory to sync it, as `config` already notes for its
     own writes. A key there may not survive a crash right after it is created. A Unix volume
     without POSIX modes, such as a FAT mount, is checked against the owner and modes the mount reports, and the key is
     refused when they open it to other users.
3. Registered on the dev and test classpaths and added to the `miniforge` project, so CI runs its tests (CI rejects a
  component that no project tests). The other projects pick it up when execution-grant depends on it.

Limits, stated in the namespace docstrings: only POSIX owner and mode bits are checked, so an ACL granting another user
access is not detected. And a worker that can write the grant or effect stores but cannot read the key file cannot forge
authority. A process running as the same user can read the key, so this alone does not contain local-mode agents.

## Testing Plan

1. `runtime-signing.interface-test`: a new key is `rw-------` and stable across loads; loading an existing key forces
  its directory, and a directory that cannot be forced yields no key; without POSIX modes (Windows) a key loads
  without the directory being forced; a group-readable, symlinked, or
  malformed key file, a padded key with trailing garbage, and a world-writable key directory are refused; a signature
  verifies, survives key reordering, and fails for a changed value, another key, nil, or a wrong signature; printer
  bindings (`*print-length* 0`, `*print-readably* false`) change nothing; `#{1 1.0}` and `#{1}` sign differently; a set
  of two NaNs is refused; an Instant and a Date at the same moment sign differently and neither verifies the other's
  signature; an owner probe that fails is not remembered, and a later probe finds the owner. Review fixes, each
  checked by reverting it: a key directory other users can write is refused with nothing written in it; the temporary
  key is never written into a file already at its name; a key in a directory this process cannot write loads with no
  remembered owner; a record never verifies against its fields' map; a Float is refused. 10 tests, 54 assertions with
  the classpath test, 0 failures.
2. Babashka: with the dev classpath, `bb` created a key `rw-------`, read it back unchanged, verified a signature, and
  signed an Instant and a Date differently (rerun after the review fixes).
  The existing graalvm compatibility test requires every component under bb, this one included, and passes. That test
  file is already over the stratum limit on main, so I did not add a call-path test to it.

## Deployment Plan

No behavior change until grants and envelopes use it.

## Related Issues/PRs

Part of the effect-authority work with #2258, #2262, #2265.

## Checklist

- [x] Commits under 200 reportable lines; PR under 600
- [x] Runs under babashka
- [x] PR doc: `docs/pull-requests/2026-10-30-feat-runtime-signing-key.md` (rule 721)
