<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# Run the standalone Sandbox client locally

Use the development client to check an existing local installation.
It runs under Babashka on a Unix host with POSIX file permissions and
Unix sockets. It needs no mf, Fleet or local compute provider. The jar
contains no service installer. An empty home can run the version and
help commands. Service requests require separate operator enrollment.

## Try the client without enrolling

1. On a build machine with Babashka, the Clojure CLI and a JDK, run
   `bb test:sandbox-client` at the root of a trusted checkout. This
   builds the jar and tests it against a disposable enrollment. Use a
   short private temporary path for `MFS_SANDBOX_TEST_TMPDIR` if needed.
   The resolved test socket path must fit in 100 UTF-8 bytes.
2. On a disposable target, start in a trusted directory containing
   the resulting `dist` directory. Check the artifact against the trusted
   build before running it. Use a clean shell, an absolute private home
   and a trusted Babashka on PATH. Clear inherited classpaths, Babashka
   preloads and config overrides. Use a fresh shell for this trial.

```sh
set -eu
umask 077
jar=miniforge-sandbox-client-0.1.0-dev.jar
client=$(mktemp -d "$HOME/mfs.XXXXXXXX")
cp "dist/$jar" "$client/$jar"
printf '{}\n' > "$client/bb.edn"
cd "$client"
bb --config "$client/bb.edn" --jar "$client/$jar" -- --version
bb --config "$client/bb.edn" --jar "$client/$jar" -- --help
```

Expect version `0.1.0-dev`. Keep the empty configuration next to the
jar and the `--` separator before client arguments. Save the absolute
client directory for later use. Keep each build in its own directory.
Rebuilding the same version replaces the copy in `dist`.

## Check an installation

Run this in the same shell. Stop on a nonzero result. In an empty home expect exit 3
and a JSON error with code `configuration`.

```sh
result=0
bb --config "$client/bb.edn" --jar "$client/$jar" -- doctor || result=$?
printf 'Doctor exited with %s\n' "$result"
```

For an enrolled operator the [client](../../bases/sandbox-cli/src/ai/miniforge/sandbox_cli/main.clj)
looks under `.miniforge-sandbox` in the runtime's `user.home`. Check the
target, tenant and operator with the host administrator. Protect the
directory (0700), ancestors and ACLs. The [installation reader](../../components/sandbox-client/src/ai/miniforge/sandbox_client/interface/installation.clj)
expects an owner-only regular `local.edn` (0600 or 0400), without links
to another name. Keep `operator.key` private. Leave `service.sock` to
the registered listener. Never copy this directory to enroll an agent
or another operator.

| Doctor exit | What to check |
| --- | --- |
| 0 | Compare the API and event versions, isolation profile and advertised operations with the intended installation. Each operation still needs authorization. |
| 1 | Check service availability. Run `capabilities` in place of `doctor` to see whether discovery succeeds without requiring the configured isolation profile. Stop if a required capability is absent. |
| 3 | Ask the trusted host to check local settings and enrollment. |
| 4 | Check current access and authentication with the administrator. |

A successful check cannot qualify a provider. The [registered listener](../../bases/sandbox-http/src/ai/miniforge/sandbox_http/registered_listener.clj)
can advertise shared-kernel isolation or an empty list. Use the empty
list until independent evidence supports the profile.

## Recover after losing a response

Keep the original request, idempotency key, operation ID and last
confirmed event cursor and position private. An accepted or pending
response can still require work. With the original operator enrollment,
replace `doctor` above with one of these [commands](../../bases/sandbox-cli/src/ai/miniforge/sandbox_cli/command.clj).

- `status "$operation"` reads the current state for a known operation UUID.
- `events "$operation"` reads the initial page.
- `events "$operation" --cursor "$cursor" --after "$position"` resumes
  from a matching cursor and position for that operation.

After a resync response read the status and restart the event read.
If the ID is missing or the outcome remains uncertain, have the service
operator reconcile the original request and count the provider effects.
Keep cleanup outstanding. Never submit a fresh create to find out
whether the first succeeded.

## Replace or remove the client

Select the new directory and repeat the version and doctor checks.
For rollback select the previous compatible client and check again.
When no process uses the retired copy, remove only that copy of the jar
and its empty configuration. Retain the installation and receipts.
Client removal leaves the listener, active leases and cleanup intact.

## Hand off the service

These are obligations for the embedding host using the
[local service control](../../bases/sandbox-http/src/ai/miniforge/sandbox_http/local_service.clj).
Use the same procedure for upgrade, rollback or retirement.

1. Keep withdrawal, reconciliation and receipt publication running.
   Under the registration lock request `:drain!`. Stop admitting work.
2. Release the lock while waiting for `:serve!` to return `:stopped`
   and workers to finish. A missing socket proves neither condition.
   If shutdown fails, recover the original installation first.
3. Under the same lock require a fresh, true `:drained?` for that
   registration. Independently check zero workers, leases and pending
   effects or receipts, completed reconciliation and durable state.
   Defer replacement if any observation is unavailable.
4. Hold the lock through handoff. Preserve the enrollment, ledgers,
   signing custody, application data, receipts and outstanding audit
   records. Confirm the replacement can recover the original state
   before accepting new work. Retain protected records according to
   the operator's retention policy.

After withdrawal, confirm the original resource identity and generation.
[Cleanup observation](../../bases/sandbox-http/src/ai/miniforge/sandbox_http/removal.clj)
requires independent checks of Kubernetes objects, runtime sandboxes,
containers and volumes. Keep retry debt visible until all four reach
zero. A namespace can disappear before its runtime resources do.

## Deployment limits

This client uses a local socket. Keep remote access, automatic
installation and server rollout disabled. The [Orders trial](evidence/2026-12-31/README.md)
provides partial local evidence. A Homebrew service, Kustomize deployment
and remote client require separate delivery and review under
[#3170](https://github.com/miniforge-ai/miniforge/issues/3170).
Before making a server claim, repeat the [qualification matrix](../../specs/normative/N6-delta-sandbox.md)
on that target with authenticated remote administration, federated
assignments, multiple tenants and observed revocation.
