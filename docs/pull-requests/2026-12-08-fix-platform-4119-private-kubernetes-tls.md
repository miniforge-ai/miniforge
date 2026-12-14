<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: preserve TLS hostname on pinned Kubernetes calls

## Overview

The Kubernetes environment provider pins each operation to the API server selected by its context.
Preserve the context's TLS hostname with that address so a forwarded endpoint can still verify the API server's certificate.

## Motivation

A private cluster can be reached through a local tunnel. Its kubeconfig names a loopback URL and the hostname in the
upstream certificate.
When the provider passes the same URL through `--server`, kubectl drops the configured TLS hostname and rejects the certificate.

## Changes in detail

Read the server URL and optional TLS hostname from the same context lookup and pass both to kubectl for the operation.
Direct cluster contexts continue to use the server URL's hostname. The cluster CA and namespace UID checks still apply.

## Testing and deployment

- Provider and subprocess tests cover direct contexts, forwarded contexts, invalid context data, and retargeting.
- Against a synthetic HTTPS endpoint, kubectl accepted the pinned server with the correct TLS hostname. It refused the same
  address with an omitted or incorrect TLS hostname.
- Roll out with the opt-in Kubernetes environment provider.

Native provider qualification is tracked in [MiniForge #2507](https://github.com/miniforge-ai/miniforge/issues/2507).
