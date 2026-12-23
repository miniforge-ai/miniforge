# Fictional job API client

This Python 3.10+ example uses the standard library and the Miniforge v1 HTTP contract. It submits one
published workflow and inspects the returned run. It needs no engine libraries, shell access from the
program, or Kubernetes credentials.

Use a separately provisioned test identity and a signing key file with mode `0600`. The request fixture
names a fictional workflow. Publish that workflow in the test service's catalog or replace its ID and
version with a workflow your test identity can submit.

```bash
python3 job_client.py \
  --origin http://127.0.0.1:8787 \
  --caller fictional-app \
  --principal 00000000-0000-0000-0000-000000000001 \
  --key-file ./fictional-app.key \
  --request ./submit.json \
  --idempotency-key fictional-job-001
```

For a lost submit response, repeat the command with the same request bytes and idempotency key.
Each attempt signs with a fresh timestamp. Use HTTPS for a deployed service. The client does not
follow redirects. An HTTP error exits with a nonzero code.
