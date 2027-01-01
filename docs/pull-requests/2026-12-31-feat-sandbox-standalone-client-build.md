<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat(sandbox) — Build the standalone client

## Overview

Build the versioned mfs client as a Babashka jar from a trusted checkout.
The opt-in build task changes no wire contracts. API surface class 1.

## Motivation

An operator who already has a Sandbox service needs only a client.
Packaging the full project would also bundle the listener and providers.

## Changes in Detail

Use `bb build:sandbox-client` from the repository root with the build
toolchain on PATH. The task resolves a dedicated client classpath with
the Clojure CLI. It uses the Sandbox client version resource and the
existing jar filter. It checks the Miniforge namespaces and launches
the jar with a private empty home before replacing the local artifact.
The task does not install, enroll, provision or publish anything.

## Testing Plan

Run the package, opt-in dependency and jar filtering tests. Check
malformed versions, absent files and unexpected service dependencies.
Build the jar and run the version and doctor checks from an empty
directory. Expect exit 3 for an unconfigured client. Test again on an
isolated target with an explicitly enrolled operator.

On a supported Unix host run `bb test:sandbox-client` for the opt-in
integration check. It builds the jar and launches its doctor from an
isolated home with a disposable enrollment. It requires exit zero
and the expected shared-kernel profile from a local Unix socket.
Child build diagnostics go to standard error. The enrolled check uses
a private directory under the resolved Unix `/tmp` by default. Set
`MFS_SANDBOX_TEST_TMPDIR` to select another short, protected directory.
The resolved socket path must fit in 100 UTF-8 bytes.

The version resource accepts the current development marker
`0.1.0-dev` or a DateVer release such as `2026.12.31.1`. A release
requires a real calendar date and a positive daily build number.

## Deployment Plan

The local trial needs a Unix-domain socket and a filesystem with POSIX
permissions and Unix link counts. Native Windows is unsupported.
Save the current deployed jar in a separate protected backup location
before rebuilding or deploying. A same-version build replaces its output.
Copy the new jar from `dist` into a protected directory.
Use a trusted Babashka runtime and an adjacent empty `bb.edn` containing
`{}`. Supply absolute paths and keep the argument separator.

```sh
bb --config "$client/bb.edn" --jar "$client/miniforge-sandbox-client-0.1.0-dev.jar" -- --version
bb --config "$client/bb.edn" --jar "$client/miniforge-sandbox-client-0.1.0-dev.jar" -- doctor
```

Use a clean environment and protect the operator home. Confirm the
service profile before sending work. For rollback select the prior
compatible client and check doctor again. Keep the service, enrollment
and receipts. This development build carries no release signature or
install approval. Service packaging and tap review remain separate.

## Related Issues/PRs

- [Standalone distribution](https://github.com/miniforge-ai/miniforge/issues/3170)
- [Client compatibility](https://github.com/miniforge-ai/miniforge/pull/3813)

## Checklist

- [x] Preserve the default project profiles.
- [x] Keep provider code out of the client package.
- [x] Refuse an unconfigured client without installing a service.
