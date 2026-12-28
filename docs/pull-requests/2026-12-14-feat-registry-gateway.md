<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# feat: a gateway puts run-scoped credentials in front of a registry

## Overview

A new component, `registry-gateway`, serves pushes and pulls over HTTP in front of a
registry that only it can reach. It implements `RegistryScope` and is the registry's local
adapter (need 2 of the hosting-target contract). Part of #2734.

## Motivation

A registry on one machine or in a local cluster has no accounts for runs. Until now the
port had only an in-memory fake, so no image could be pushed or pulled with a credential
that covers one run.

## Layer

Infrastructure: an adapter behind the `RegistryScope` protocol. Only the
`agent-environments` project contains it. No shipped product does.

## Changes in Detail

1. `server.clj`: the JDK's HTTP server, one daemon platform thread per request. On JDK 21
   a virtual thread blocked in the server's synchronized streams holds its carrier, so a
   few stuck clients would stall every other request. Each request goes through
   `registry-admission`. Every answer closes its connection, so a client cannot pile up
   answers it does not read until a write blocks. An answer the gateway gives itself is
   sent within the answer timeout too, as in item 2.5. At most `:gateway/max-requests`
   requests, 64 by default, are served at once. The server closes a connection past that
   unanswered, so clients that hold requests open cannot use up the machine's threads.
   The JDK's server reads a request's head on that request's thread, before any handler.
   So a head that has not come within `:gateway/head-timeout-ms`, 10 s by default, gets
   its thread interrupted, and that closes the connection it reads.
   A connection that has sent nothing has no thread, so neither limit reaches it. The
   JDK's server closes it once it has been silent for 30 s, but holds any number of them,
   each a file descriptor of the process. `jdk.httpserver.maxConnections` caps that. It
   is one setting for the whole process, read when its first JDK server is made. So a
   gateway sets it to 512 before it makes its server, unless the process has set its own.
   Nothing else in this repository uses the JDK's server.
2. `forward.clj`: passes an admitted request on and the answer back.
   1. Bodies are streamed, so a layer of any size is never held in memory.
   2. Only named headers pass, in either direction. The run's credential never reaches the
      registry. The names are those the OCI distribution spec defines, and what a client
      needs to read an answer: `Content-Encoding`, as bytes pass unchanged, and
      `Retry-After`, for the spec's 429.
   3. `Location` headers, and each address in a `Link` header, are rewritten to the
      gateway, so a page of tags or referrers leads back through it.
   4. A 401 or 403 from the registry means it refused the gateway. The client gets 502, so
      it does not take its own credential for a bad one.
   5. An answer must be sent within the answer timeout, from its headers to the end of
      the exchange. The JDK client's timeout ends once headers arrive, so a timer closes a
      body that stalls, and the client gets an error. Past the timeout the timer also
      aborts the exchange, on a thread of its own, unless the answer is chunked. Closing
      the exchange closes the connection while an answer of known length is unfinished,
      which ends a write to a client that stopped taking it. The server's own close reads
      the rest of the request's body first, which a client may declare and never send.
      There the abort closes the answer's body, and the server closes a connection whose
      request was not read to its end. The timer and each abort run on daemon platform
      threads, for the reason in item 1.
   6. A request's body must reach the registry within the answer timeout too. The JDK
      client's timeout does not end a send whose body stalls: its worker reads the body
      before the send can fail. So a second past the timeout the timer closes the
      exchange. No answer has begun, so the server closes the connection unread. Where
      the client's timeout can end the send, it does first, and the client gets 502.
3. `core.clj`: the port. `interface.clj` has `start!` and `stop!`. An IPv6 listen
   address is advertised in brackets, as clients name it.
4. `options.clj`: `start!` checks its options against a schema before it allocates
   anything, and returns an `:invalid-input` anomaly for options that are not valid,
   options that are not a map among them. A registry login must be a value a header
   can carry, with no line break. The
   registry's URL must be the HTTP(S) URL of its root: a host, any port a number in range,
   and no path, query or login. A slash at its end is dropped. The host given to clients
   must be such a host too, with any port and no slash. `address.clj` checks both. The
   connect, head and answer timeouts, the request limit, and the address and port to
   listen on come from `config/registry-gateway/gateway.edn`, and the options may replace
   them.
5. `hosting-target-contract.md`: need 2 names the adapter, and says why it is not a token
   service.

### Decisions

1. **The JDK's server, not http-kit.** http-kit reads a whole request body into memory
   before it calls the handler. Babashka does not have the JDK's server, so the component
   is JVM-only.
2. **A revocation on a stopped gateway is `:uncertain`.** Nothing is there to confirm that
   the credential is refused. Stopping ends every credential, and a restart starts with
   none.
3. **An answer that breaks off closes the connection.** The client then gets an error. It
   does not take part of a layer for the whole.

## Testing Plan

1. `components/registry-gateway/test`, without serving: options that are not valid start
   nothing, among them options that are not a map, a host with a space, a port that is
   not a number or out of range, a path and a login, a registry login that ends in a
   line break, no time for a head, a request limit of 0 or past the 512 connections, an
   empty address, and a host for clients that is empty or has a path. A valid host is kept.
   With no address or port given it listens on the local machine alone, on any free port.
   A registry URL ending in a slash is asked at `/v2/`. The shipped timeout and one the
   options give are used. An IPv6 address is advertised in brackets, and a `Link` to the
   registry's own address becomes the gateway's.
   A copy to a client that takes nothing more ends at its timeout, as the write is
   aborted; without the abort the test fails.
2. `projects/agent-environments/test`, under `bb test:integration`: the gateway over HTTP
   in front of a stub registry that takes one password.
   1. Every conformance check of the port passes. The target seeds images as the
      registry's owner, past the gateway, so the checks at names no run owns and on
      another registry run too.
   2. A 3 MB layer arrives whole. A HEAD request gets its length. The registry sees only
      the gateway's password.
   3. A layer sent in chunks, as image clients send them, and a manifest whose type passes
      both ways. A compressed manifest arrives as it was sent, with its encoding named. A
      registry's 429 arrives with its wait and its warning. With any one of these headers
      left out, a test fails.
   4. An answer that breaks off, one that stalls after its headers, a registry that is
      down, a registry that takes another password, an address in use, and a stopped
      gateway.
   5. Over real sockets, more clients that read none of an answer of stated length than
      there are carriers of virtual threads are each cut off at the answer timeout:
      closing the exchange ends the stuck write. Without the abort, or with the timer or
      the abort on a virtual thread, the copies of an endless body hang.
   6. Over real sockets, more clients than carriers send no credential and declare a body
      they never send. Each gets its 401, with `Connection: close`, and its connection
      closes at the answer timeout. A request sent meanwhile is answered before any of
      them closes. On virtual threads it waits for them. Without the abort's close of the
      answer's body, or with the gateway's own answers sent outside the timeout, they
      hang.
   7. Over real sockets, a client with a credential begins an upload and declares a body
      it never sends, to a registry that waits for it. Its connection is closed unanswered
      a second past the answer timeout. Without the gateway's deadline on the upload it
      hangs.
   8. A registry that never answers a request whose body is whole gets the client 502.
      With the gateway's cut-off 200 ms before the client's timeout, it gets a closed
      connection instead. With no time between them the client's timeout still came first
      here; the second keeps that order when threads are slow.
   9. Over real sockets, with a limit of 2, two clients hold their requests open. A third
      connection is closed unanswered while they are held. Without the limit it gets its
      401 and hangs.
   10. Over real sockets, a request whose head never ends takes the one place a gateway
       has. Its connection is closed unanswered at the head's timeout, and the next
       request is answered. A request whose head has come may outlast that timeout.
   11. Over real sockets, 512 connections send nothing. One more is closed unanswered
       while they stay open. Without the cap it gets its 401 and hangs.

## Size

MINIFORGE_PR_BUDGET_OVERRIDE: 1154 of 600 reportable lines. The PR was at 599 when
Copilot's reviews asked for twenty-three fixes: configurable timeouts (dewey 007), options
checked at the boundary, a registry URL ending in a slash, `Link` headers, the stub's
empty answers, the test clock's expiry, IPv6 hosts, malformed registry URLs, registry
URLs with a path, bodies that stall, clients that stop taking a body, options that are
not a map, a timer and aborts that such clients can starve, logins no header carries,
answers sent outside the timeout, request bodies that never come, uploads that stall,
heads that never end, hosts no client can name, no limit on requests served at once or
on silent connections, two catches with plain `try`, and dropped encodings. The rules
review moved the default address and port to the config file, and named the highest
port, the tests' registry URL and their waits. That gave the address checks a file of
their own. The HTTP tests now share one start and stop. The component is new, so a split
would ship a gateway with these faults.

## Deployment Plan

Merge to main. Nothing starts a gateway by itself.

## Known Limits

1. It speaks plain HTTP. A client on another machine needs TLS in front of it.
2. The registry must be out of the runs' reach: bound to the local machine, or behind a
   password that only the gateway has. The gateway cannot check that.
3. The registry must serve layers itself. One that redirects a pull to a storage service
   does not work: the gateway passes the redirect on without the service's host.
4. It has not been run against a real registry. The tests use a stub.
5. A client that stops taking a body of unstated length still holds its connection and
   its thread. The JDK server's close of a chunked body writes its last chunk first, so
   it waits on the stuck write. Registries state the length of layers and manifests.
6. A client that declares a body it never sends, and stops reading a long answer, holds
   its threads until it closes the connection. Closing the exchange reads the rest of
   the request first, so the abort waits on it. The registry must answer such a request
   without reading its body, and the client must have credentials.
7. Clients that hold `:gateway/max-requests` requests open refuse every other client until
   their head or answer timeout runs out. So do clients that hold 512 connections open and
   send nothing, until the JDK's server closes those: after 30 s, checked every 10 s.
8. The cap on connections has no effect in a process that made a JDK server before its
   first gateway. Such a process sets `jdk.httpserver.maxConnections` itself, as a JVM
   option.

## Related Issues/PRs

1. #2734: the hosting-target contract and its adapters.
2. #2961: the conformance checks it passes.

## Checklist

- [x] Added tests.
- [x] Added the component to the workspace and its project.
- [x] Updated the contract.
