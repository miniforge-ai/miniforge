<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: pin the native test target's TLS hostname

## Overview

The native conformance harness checks an explicitly named Kubernetes API server before it runs. Save the configured TLS
hostname with that server address and pass both to every test call, including readiness reads that go directly to kubectl.

## Motivation

Kubeconfigs for private clusters can pair a forwarded address with the API server's certificate hostname. Passing only
`--server` loses that hostname. The harness needs the same pinned identity for provider calls and direct reads.

## Verification and deployment

Test loopback and native target selection, missing context data, and pinning the original hostname if later settings change.
This changes the opt-in test harness. It adds no cluster permissions.

This follows [the native harness](https://github.com/miniforge-ai/miniforge/pull/2672) and uses
[the provider's TLS flag support](https://github.com/miniforge-ai/miniforge/pull/2708).
