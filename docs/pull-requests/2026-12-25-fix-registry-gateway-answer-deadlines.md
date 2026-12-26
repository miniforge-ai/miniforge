<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# fix: the registry gateway ends every answer at its deadline

## Overview

Every answer the registry gateway sends now ends at a deadline, whatever its length and
whatever its client does. The gateway's own answers, such as a refusal, get a short
deadline of their own.

## Motivation

The gateway serves a fixed number of requests at once, so each request must give its place
back in a bounded time. #3258 listed one kind of answer that did not always do so as its
Known Limit 5. The gateway's own answers also shared the registry's answer timeout. That
allows 15 minutes, as it is meant for large layers.

## Changes in Detail

1. `forward.clj`: a deadline now interrupts the thread that serves the request. An
   interrupt ends that thread's wait on the client, on the registry or on an upload. If
   the wait is on the client, the JDK closes the client's connection.
   1. `interrupt-after!` sets a deadline on the calling thread and returns what calls it
      off. A lock keeps the interrupt off whatever the thread does after that.
   2. `within!` runs a send under such a deadline. It no longer takes a function that
      stops the send, and starts no thread.
   3. `abort!` is gone. It closed the exchange, which ends only an answer of stated
      length.
2. `server.clj`: reading a request's head uses the same function in place of its own copy.
   The gateway's own answers use the new timeout.
3. `:gateway/own-answer-timeout-ms` is a new option, 10 s by default, in
   `config/registry-gateway/gateway.edn`. `start!` refuses one that is not a positive
   count of milliseconds.

## Testing Plan

1. `components/registry-gateway/test`, without serving: a copy to a client that takes
   nothing more ends at its deadline. A send that returned in time is not interrupted
   later. A timeout of 0 for the gateway's own answers starts nothing.
2. `projects/agent-environments/test`, under `bb test:integration`, over real sockets:
   1. A gateway that serves one request at once is held by a client that stops reading its
      answer. The next request is answered once the answer timeout passes, whether or not
      the answer states its length.
   2. Refused requests whose declared bodies never come are closed at the timeout for the
      gateway's own answers, with the registry's timeout left at 15 minutes.
   3. The checks of #3258 still pass: stalled uploads, stalled answers, a registry that
      sends no headers, heads that never end, and the limits on requests and connections.
3. Five changes to the code each made a test fail: no deadline on relayed answers, on
   uploads or on heads, no call-off, and the registry's timeout for the gateway's own
   answers. On the code before this change, item 2.1 fails for an answer that states no
   length, and item 2.2 fails.

## Deployment Plan

Merge to main. Nothing starts a gateway by itself, and the new option has a default.

## Known Limits

1. Clients that fill every place still make other clients wait until their own deadlines
   pass, as Known Limit 7 of #3258 says. There is no limit per credential.

## Related Issues/PRs

1. #3258: the gateway. This change removes its Known Limit 5. Its Known Limit 6 does not
   arise: the JDK client reads the registry's answer only once the whole request is sent,
   so the deadline on the upload ends such a request first. That was measured.
2. #2734: the hosting-target contract and its adapters.

## Checklist

- [x] Added tests.
- [x] Added the option to the shipped configuration and the interface's docstring.
