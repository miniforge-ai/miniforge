<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix(llm): pause drop detection when the probe's trust store refuses the endpoint

## Overview

The network-drop monitor's probe reported a TLS handshake that its own
trust store refused as `:unreachable`. Behind a TLS-inspecting proxy whose
CA the runtime has not loaded, every probe failed that way.
The monitor declared a network drop after three probes and killed a healthy agent.

Such a probe now reports `:probe-untrusted`. Like a proxy's 407, that
status pauses drop detection: it neither counts toward a drop nor clears
earlier failures. The pause is logged once when it starts and once when
it ends.

**Base branch:** `main`. **Depends on:** nothing.
**Layer:** one component (`llm`): probe classification and the monitor
policy that reads it.

## Motivation

A Linux dogfood run on 2026-12-04 used Ubuntu 24.04 behind a TLS-intercepting egress proxy, with the claude backend.
Its plan phase failed after 30.4s with zero tokens:
`Adaptive timeout: Network drop: 3 consecutive probes failed for claude`.

The proxy's CA was in the JVM truststore named by `JAVA_TOOL_OPTIONS`.
Babashka's static binary does not read that variable, so the probe's
http-kit HEAD failed with `(certificate_unknown) PKIX path building
failed`. `response-status` mapped any `:error` to `:unreachable`, and
`run-monitor-loop!` counted three strikes.

The probe had reached the endpoint. Only its own trust store refused the
certificate, which says nothing about whether the provider is reachable.

## Changes in Detail

1. `tls-trust` (new namespace): `trust-failure?` is true when an
   exception's cause chain holds an `SSLException` followed by a
   certificate failure: `CertificateException`,
   `CertPathBuilderException`, `CertPathValidatorException`, or a
   subclass. The JDK raises `ValidatorException` and
   `SunCertPathBuilderException`, which are such subclasses.
   - Classes are matched by name over the class and its supers: Babashka
     cannot resolve the `java.security.cert` classes as symbols.
   - At most 16 links of the cause chain are read, so a cyclic chain ends.
2. `network-health`: `failure-status` classifies a failed probe. A trust
   failure gives `:probe-untrusted`; anything else gives `:unreachable`.
   It applies to both shapes http-kit uses: `:error` in the response, and
   an exception thrown by the call or the deref.
   - Connection refused, DNS failure and timeouts stay `:unreachable`.
   - A TLS handshake cut short by the network stays `:unreachable`: the
     peer closing mid-handshake, or a read timeout.
   - `probe-network` keeps a plain `try`. Under `try+`,
     `(catch Exception ...)` is matched against an `ex-info`'s data map,
     so an `ex-info` would escape the probe.
3. `network-pause` (new namespace; moved first in its own commit, with no
   behaviour change): the 407 pause moved out of `network-monitor` into a
   table. It maps each status that pauses detection to how its start is
   logged and to the event and message that log its end. The monitor asks
   `pause-status` and calls `log-pause-change!` when the pause changes.
   The existing `network_proxy_auth_test` pins the 407 pause unchanged.
4. `:probe-untrusted` joins the table:
   - `:llm/network-probe-untrusted` (warn) names the probe URL and says
     the probe's TLS trust store does not trust the endpoint's
     certificate. It suggests running bb with the same
     `-Djavax.net.ssl.trustStore` flags.
   - `:llm/network-probe-untrusted-cleared` (info) names the status that
     ended the pause.
   - When one pause replaces another, the end of the first is logged before the start of the second.
     Its message says detection stays paused rather than resumed. Each pause in the table carries
     both end messages.
   - The new messages are in `config/llm/messages/en-US.edn`.
5. The new namespaces keep each file within three layers (rule 210):
   `network_health.clj` and `network_monitor.clj` were already at the
   budget.

Simple vs easy: the easy fix was another `case` arm in
`next-failure-count` and a second log-change function beside the 407 one.
The pause table keeps the policy in one place, as data.

## Testing Plan

1. `network_health_test`:
   - No trust anchor (PKIX), an expired certificate and a hostname
     mismatch each give `:probe-untrusted`: as `:error`, thrown by the
     call, and thrown on deref.
   - A certificate failure outside a TLS handshake gives `:unreachable`.
   - A handshake cut short by the peer or by a read timeout gives
     `:unreachable`, as `:error` or thrown. So does a cyclic cause chain.
   - Existing tests still pin connection refused, unknown host and socket
     timeout as `:unreachable`.
2. `network_monitor_test`:
   - Six untrusted probes, twice the threshold, never fire the drop. One
     warn entry names the probe URL. The test fails if the monitor has not
     acted on every probe before the wait runs out.
   - Untrusted answers between three failures do not clear them.
   - Three failures after an untrusted answer fire the drop. The entry
     that ends the pause names `:unreachable`.
   - Untrusted then healthy logs the pause's start and end once each, and
     the end says detection resumed.
   - A 407 pause giving way to a trust pause, and the reverse, log the first pause's end before the second's start.
     That end says detection stays paused.
3. Mutation checks:
   - Against unfixed source (every failure `:unreachable`, no trust
     pause), the new tests fail 20 assertions and raise one error.
   - A pause that resets the failure count fails the interleaved test.
   - An end that always says "resumed" fails both replacement assertions.
   - A wait that runs out before the probes are done fails the quiet
     test.
4. Real handshakes in a container behind a TLS-intercepting proxy, under
   bb 1.13.229 and 1.12.215:
   - A probe of `https://api.anthropic.com/` fails PKIX and reports
     `:probe-untrusted`. The proxy exempts that host, so the probe goes
     direct.
   - Started with `-Djavax.net.ssl.trustStore` naming the store that holds
     the proxy's CA, bb reports the same probe `:healthy`.
   - Connection refused and DNS failure stay `:unreachable`.
5. All llm test namespaces pass: 289 tests, 0 failures. One hundred runs
   of the two network test namespaces: 0 failures. Each new monitor test
   runs in under 100ms.

## Deployment Plan

None. Behind a TLS-inspecting proxy, drop detection stays paused until the
probe trusts the endpoint. Running bb with the truststore flags from
`JAVA_TOOL_OPTIONS` restores it.

## Related Issues/PRs

1. Not fixed here: bb 1.13.229 refuses proxy tunnels in its built-in http-kit.
   CI pins that version. The failure is `ProtocolException: Proxy tunneling is not supported`.
   A probe through an `HTTPS_PROXY` tunnel is therefore always `:unreachable` when `NO_PROXY` does not exempt its host.
   The monitor declares a drop after three probes. bb 1.12.215 gets 200 for
   the same probe.
2. Left out: a `bb dogfood:check` warning about a truststore named only in
   `JAVA_TOOL_OPTIONS`. Any edit to `tasks/dogfood.clj` fails stratum-lint
   (it infers to six layers), and bb tasks have no message catalog
   (rule 050). The monitor's warning carries the same advice when the
   condition occurs.

## Checklist

- [x] TLS trust failure classified as `:probe-untrusted`, error and thrown
- [x] Real drops stay `:unreachable`
- [x] Monitor pauses on `:probe-untrusted`, logged once each way
- [x] 407 pause unchanged
