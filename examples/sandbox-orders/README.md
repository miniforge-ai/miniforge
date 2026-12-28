# Fictional orders application

This sample runs two Python 3.12+ processes with only the standard library.
The database owns one SQLite file. The API forwards one request at a time.
Both listen on loopback inside a disposable Sandbox network namespace.

## Local checks

Run these commands here with pytest, Ruff and mypy installed in an isolated development environment.

```sh
poetry check
python -m pytest -q
ruff check .
ruff format --check .
mypy --strict fixture.py tests
```

The tests allocate ephemeral ports and temporary databases.
They cover the independent join, a rejected seed, payment, stale reset,
invalid credentials and database disconnects.

## Provider integration

Install the reviewed script as /fixture.py in a trusted, digest-pinned image
with /usr/bin/python3 and SQLite. The database and API use separate containers.
The service commands are `/usr/bin/python3 -IBS /fixture.py db` and
`/usr/bin/python3 -IBS /fixture.py api`. Reserve ports 9090 and 8080 respectively.
Give each container a private writable /tmp and a read-only root.
A database container restart requires the same scratch volume.

Only use this example with a trusted driver and no untrusted workload.
Keep both ports private. Do not expose either service through a preview or ingress.
Before dispatch, independently verify placement, isolation and limits.
For each environment generate a fresh 32-byte random credential encoded as 64 lowercase hex characters.
Set PROBE_DIGEST in both containers to the lowercase SHA-256 digest of this ASCII string.
Keep the string outside the image, plans and logs. Send it as the proof field in each request.
A matching proof authenticates the driver. The controller still owns authorization and revocation.

## Protocol

POST one UTF-8 JSON object to the API with one Content-Length and at most 8192 bytes.

| Path | Additional fields | Result |
| --- | --- | --- |
| /seed | tenant, environment, fingerprint, customers, orders | Initialize the empty store at revision one. |
| /read | challenge | Return the challenge, tenant, environment, revision and joined unpaid orders. |
| /pay | revision, order | Mark the selected order paid and advance the revision. |
| /reset | revision | Restore the original unpaid state and advance the revision. |

Use only the approved orders generator or the pinned static or empty recipe.
The driver checks the fingerprint before writing and verifies the joined rows through a fresh challenge.
The store accepts one baseline. Payment is the only change to its contents.
On a lost response, reconcile the revision before another mutation.
Refuse access and withhold readiness if confirmation fails.
Each clone needs its own independently seeded pair, volume and credential.
