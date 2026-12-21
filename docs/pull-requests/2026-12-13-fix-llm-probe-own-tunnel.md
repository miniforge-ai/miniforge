<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(llm): the network probe opens its own proxy tunnel

## Overview

Behind an HTTPS proxy, the network probe now sends its CONNECT request itself
instead of asking http-kit to. API surface class: internal to `llm`.

## Motivation

`llm` watches for network drops while an agent CLI runs. Behind a proxy, its
probe asks the proxy for a tunnel to the provider. It left that to http-kit
(`:tunnel? true`).

http-kit 2.9.0
[removed that option](https://github.com/http-kit/http-kit/releases/tag/v2.9.0):
such a request now returns an error. The probe would then call a healthy
provider unreachable, and the monitor would stop a working agent.

Two bricks already use 2.9.0, so the root `:dev` and `:test` classpaths do
too. There, four assertions in `network_probe_proxy_test.clj` fail (#2921).
No shipped build has the problem yet:

1. The projects that include `llm` use 2.8.0. That version has
   [four published security advisories](https://github.com/http-kit/http-kit/security/advisories),
   and they cannot move to 2.9.0 until the probe stops needing the option.
2. The CLI runs on Babashka, whose own http-kit it uses. Babashka 1.12.217
   still opens tunnels. A later one may bring 2.9.0 or newer.

## Layer

Adapter, in the `llm` component.

## Changes in Detail

1. `proxy_connect.clj`, new: opens a connection to the proxy, sends the
   CONNECT, and reads the status code of the final answer. Interim answers
   (`1xx`, such as `103 Early Hints`) are skipped.
   1. At most 16 KiB of what the proxy sends is read. A status line counts
      once its line end has come.
   2. One deadline covers finding the proxy, connecting, TLS and the answer.
      The connection is closed when it passes.
   3. An `https://` proxy is asked over TLS. Its certificate must be trusted
      and name the proxy.
   4. As before, the proxy URL's credentials are not sent.
   5. `port` gives the port a URL names, or the JDK's default for its
      scheme. The probe uses it too. A proxy scheme the JDK has no handler
      for, such as `socks5`, is an error as before.
2. `network_health.clj`: an https probe that uses a proxy goes through it.
   Other probes still use http-kit.
3. `:keepalive -1` is gone from the probe's options. It kept http-kit from
   reusing a tunnel. Each CONNECT now has a connection of its own.

### Decisions

The probe reads only the status line of the final answer. An answer that is
not HTTP has no status, which counts as unreachable, as before.

## Testing Plan

1. `proxy_connect_test.clj`, over local sockets: the request a proxy is sent,
   how its answer is read, one that never ends, the deadline, a proxy that
   cannot be reached, one with a `socks5` scheme, and the default ports.
2. `network_probe_proxy_test.clj` passes on http-kit 2.8.0 and 2.9.0.
3. 24 deliberate changes to the new code, one at a time, were each caught by
   a test. One other was not, as it only keeps reading from a proxy that has
   closed.
4. `proxy_integration_test.clj`, in `projects/miniforge`, against local
   proxies:
   1. Through a TLS proxy, a trusted certificate gives its answer.
      An untrusted certificate, or one for another name, is a TLS trust
      failure. The monitor already treats that as "cannot tell", not as a
      lost network.
   2. An `https://` proxy is sent nothing in the clear.
   3. A plain http probe asks the proxy for its URL, with no tunnel.

   These take longer than the 100 ms a component's test may: keytool, TLS
   set up on first use, and http-kit's first request.

## Deployment Plan

Merge to main. Nothing to configure.

## Related Issues/PRs

1. #2921: the issue this fixes.
2. #2873: brought http-kit 2.9.0 to the development classpath.

## Follow-ups

Move every brick to http-kit 2.9.0.

## Checklist

- [x] Added or updated tests.
- [x] No default behavior changes.
