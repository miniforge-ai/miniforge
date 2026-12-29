<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# N11 Delta 2 — Capsule Egress Control

**Version:** 0.2.0-draft
**Date:** 2026-12-25
**Status:** Draft
**Conformance:** MUST

- **Spec ID:** `N11-delta-egress-control-v1`
- **Amends:** N11 — Task Capsule Isolation (§2.2 Network and Credentials, §5.1, §5.3, §8.1, §8.2)
- **Amends:** N11-delta-runtime-adapter (§4 capability set)
- **Related:** N3 (event stream), N4 (policy packs), N6 (evidence), N12 (agent context)
- **Source:** operator decision of 2026-11-08 to adopt the egress design of PAODO-Workspaces
  (MIT, `github.com/paodo-solution/PAODO-Workspaces` at `1b35459`): its credential-proxy, domain-allowlist,
  and internet-access ADRs.
- **Source (§5.8):** operator decision of 2026-12-24 to give a governed capsule a run-scoped gateway token, rather
  than copy the provider credential into the capsule or leave the capsule's agent without a credential.

---

## 0. Architectural Decision Record

> **A governed capsule that has network access SHALL reach the network only through a per-capsule egress
> proxy. The proxy enforces an exact-host allowlist and a destination-address guard, and it holds the
> capsule's credentials. The capsule holds opaque tokens in their place.**

N11 §2.2 requires deny-by-default networking and ephemeral credentials. The OCI-CLI executor offers two states:
no network, or the runtime's default network with unrestricted egress (Annex A). A process on that network can
reach any host, including link-local metadata endpoints and the host's private network. Under N11 §6.1 the agent
runs in the capsule too, where it would read its own model API key from its environment. A prompt injection could
then send the key, or anything else in the workspace, to any host.

This delta binds every process in the capsule, whether or not the agent CLI runs there yet. The boundary is the
network, not an environment variable. The capsule joins an internal network whose only other member is the
proxy, so a tool that ignores `HTTPS_PROXY` has no route out.

A backend whose agent CLI takes a base-URL override gets its credential from a per-capsule model gateway instead
of from TLS interception (§5.8). The capsule holds a token, and the gateway holds the value.

### 0.1 Non-Goals

- This delta does NOT restrict what an allowed host receives. An allowed host can still receive workspace data,
  and a host that serves anyone's content can still deliver injected text. Paths are not checked.
- This delta does NOT inspect traffic inside a plain tunnel. SNI is checked (§3.3), but a request whose inner
  Host names another site on the same CDN (domain fronting) is not.
- This delta does NOT defend against a capsule escape through the shared host kernel.
- This delta does NOT confine covert channels through shared resources: CPU, memory, disk and network usage visible
  in node stats or metrics, and timing. They carry little data per second, and closing them needs dedicated nodes,
  which §10 item 15 already allows as one way to comply.
- This delta does NOT change local mode (N11 §7.1).

---

## 1. Network Profiles

`:network-profile` (execution plan) takes one of four values. N11 §5.1's `:network-policy` maps onto it (§11).

| Profile | Capsule network | Proxy | Reachable hosts |
|---------|-----------------|-------|-----------------|
| `:none` | `--network=none` | none | none |
| `:restricted` | internal network | yes | the derived and operator-declared hosts of §3.1 |
| `:standard` | internal network | yes | `:restricted` hosts plus the baseline list of §3.1 |
| `:full` | runtime default network | none | any |

1. In governed mode the default profile MUST be `:standard`.
2. In governed mode `:full` MUST be refused with `:egress/profile-forbidden`. N11 §2.2 requires undeclared
   network access to be blocked, and `:full` blocks nothing.
3. An agent inside a `:none` capsule cannot reach its model API, so `:none` suits capsules that run no agent.
4. A capsule under `:restricted` or `:standard` MUST NOT be attached to any network other than its internal
   network.
5. The profile MUST come from operator configuration (`:miniforge/egress :profile`, or an operator-authored
   runtime specification). An agent-produced artifact MAY narrow it, in the order `:full`, `:standard`,
   `:restricted`, `:none`, and MUST NOT widen it.

---

## 2. Egress Topology

### 2.1 Components

Each governed capsule under `:restricted` or `:standard` has:

1. **An internal network** created for that capsule alone, with no gateway route. Its only members are the
   capsule and its proxy. The capsule MUST NOT reach the host through it, neither at the network's gateway
   address nor over IPv6.
2. **An egress proxy sidecar**: a container from a pinned, fully qualified proxy image (N11-delta §5). It joins
   the internal network and one network with outbound access. It runs with the hardening flags the capsule
   gets (`--cap-drop=ALL`, `--read-only`, `no-new-privileges`, non-root user, memory, CPU and process-count
   limits).
3. **Proxy routing in the capsule env**: `HTTPS_PROXY`, `HTTP_PROXY` and their lowercase forms name the
   sidecar on the internal network. `NO_PROXY` names loopback only.
4. **No outside name resolution.** The capsule MUST NOT be able to resolve names beyond its internal network.
   The proxy resolves upstream names. A resolver that forwards the capsule's queries outward is an
   exfiltration channel, and a runtime's embedded resolver can be one. Data encoded in query names reaches
   whoever runs the queried domain's nameserver.

One sidecar serves one capsule, so the source of every connection identifies the capsule. The proxy needs no
per-connection identity scheme.

The sidecar MUST NOT run inside the miniforge host process. A host-side proxy would put a route to the control
plane on every capsule's network.

### 2.2 Sidecar Isolation

1. The sidecar MUST inherit no environment from the miniforge process beyond what this delta names.
2. Credential values (§5) and the allowlist reach the sidecar at its launch through an owner-only env file or a
   tmpfs file, never on argv.
3. The capsule MUST NOT be able to exec into, signal, or read the filesystem of the sidecar.
4. The sidecar MUST NOT accept connections on its outbound network.

### 2.3 Lifecycle

`acquire-environment!` MUST perform these steps in order:

1. Create the internal network.
2. Start the sidecar. Wait until it reports ready and its CA certificate (§6) can be read.
3. Read the CA certificate from the sidecar.
4. Create the capsule on the internal network, with proxy routing (§2.1) and CA trust (§6) in its env.
5. Bootstrap the workspace (N11 §4.2). The clone goes through the proxy.

The capsule MUST NOT start before step 2 completes: until then no proxy controls its route.

A failure at any step MUST fail the acquisition (N11.MD.1) and remove what earlier steps created. It MUST NOT
retry the launch under a less restrictive profile.

`release-environment!` MUST remove the capsule, the sidecar, and the internal network. It MUST succeed when any
of them is already gone (N11 §10.2). Resource names carry the task-id slice the capsule name carries, so
release can find each one.

Removal runs in the reverse of creation order, on release and after a failed acquisition alike: the capsule,
then the sidecar, then the internal network. The network is removed only after the capsule and the sidecar are
gone, because a container runtime refuses to remove a network that still has a container attached.

A name match alone MUST NOT authorize removal, as for full stop (N11 §4.4). At creation the executor labels the
capsule, the sidecar and the internal network with an ownership id unique to the acquisition. The
`:environment-id` UUID of N11 §10.1 is such an id. A name built from the task-id slice is not, because two
tasks can share the slice (Annex A). Removal MUST remove only a resource whose label holds this ownership id. A
resource with the expected name whose label is missing or holds another id is not this acquisition's. Removal
leaves it in place, and this environment's resource counts as already gone. Removing the network MUST NOT
stop, detach or remove a container, so a network that another environment's container still uses stays.

Release MUST report success only when none of this acquisition's labeled resources remains. A labeled network
that still has a container attached after the capsule and the sidecar are gone is such a remainder. Release
then fails with `:egress/network-in-use`, naming the network and the attached containers, since only the
capsule and its proxy belong there (§2.1). A release called again after that container has left removes the
network and succeeds, and so does every release after it (N11 §10.2). A failed acquisition that meets the same
remainder names it in its own error.

Full-stop containment (N11 §4.4) can use the sidecar as its egress control. Stopping the sidecar, or detaching it
from its outbound network, leaves the capsule no route out. Discarding the sidecar's credential values voids
every token the capsule holds. A credential listed under §5.5 is in the capsule itself, so containment revokes it
at its issuer.

### 2.4 Substrate Selection

Executor selection (N11 §10.3) MUST skip a substrate that cannot provide the requested profile and take the
next one in N11 §7.4's order. The acquisition fails only when no registered substrate can. Moving to another
conformant substrate is not a downgrade. Running under a weaker profile is one. A runtime kind set explicitly in
configuration (N11-delta §3) is not skipped: the acquisition fails.

---

## 3. Allowlist

### 3.1 Sources

The allowlist of a capsule is the union of:

1. **Derived hosts.** The hosts declared for each credential the launch carries (§5.2). Also the host of the
   launch's `:repo-url` and its forge API host (for `github.com`, `api.github.com`), declared as data. Derived
   hosts come from declared data, not from `probe-endpoint-for`. Its fallbacks (an IP literal, localhost) are
   destinations this delta refuses.
2. **Operator hosts.** Entries under `:miniforge/egress :allow` in user or repository configuration, and the
   `:network-policy :allow` entries of an operator-authored runtime specification (N11 §5.1).
3. **Baseline hosts**, under `:standard` only. A list in an EDN resource of the dag-executor component, with a
   Malli schema, covering package registries in common use. It is configuration, not code.

Agent-produced artifacts (plans, generated DAG task definitions, phase outputs) MUST NOT add allowlist entries.
A prompt-injected plan could otherwise open its own exfiltration route.

### 3.2 Matching

1. An entry is a hostname, matched exactly and case-insensitively after normalization (lowercase, trailing dot
   removed). `example.com` matches neither `www.example.com` nor `api.example.com`.
2. No wildcards. A redirect target and each subdomain need their own entry.
3. An entry MAY name a port. The default port is 443. A CONNECT to an unlisted port MUST be refused.
4. A destination given as an IP literal MUST be refused under `:restricted` and `:standard`, since entries name
   hosts.
5. An allowlist with no entries MUST refuse every host. An empty list never means unrestricted.
6. An entry that fails to parse MUST reject the whole configuration, and the acquisition fails.

### 3.3 Enforcement

1. The proxy MUST check the requested host and port against the allowlist before any DNS lookup and before any
   upstream connection. A lookup of an unlisted name would itself carry data to that name's nameserver.
2. The check applies to each `CONNECT` and to each plain HTTP request, including later requests on a reused
   client connection. A plain HTTP request whose absolute-URI host differs from its `Host` header MUST be refused.
3. On a plain tunnel the proxy MUST read the TLS ClientHello before forwarding it. It MUST refuse the tunnel
   when the SNI is absent, differs from the CONNECT host, or the ClientHello offers Encrypted Client Hello. The
   client sends its ClientHello only after the proxy answers `200 Connection Established`, so this refusal
   closes the tunnel and its upstream connection before any client byte is forwarded.
4. The proxy completes items 1–2 and the destination guard (§4) before it answers `200`. Each of those refusals
   gets HTTP `403` (§7.1). No upstream receives a refused request.

---

## 4. Destination Guard

The proxy MUST refuse a connection whose dialed address is not public, under every profile that has a proxy.

1. The check applies to the address the proxy connects to. The name is resolved and checked in one step, so a
   DNS answer that changes between check and connect cannot pass.
2. Blocked IPv4 ranges: `0.0.0.0/8`, `10.0.0.0/8`, `100.64.0.0/10`, `127.0.0.0/8`, `169.254.0.0/16`,
   `172.16.0.0/12`, `192.0.0.0/24`, `192.0.2.0/24`, `192.168.0.0/16`, `198.18.0.0/15`, `198.51.100.0/24`,
   `203.0.113.0/24`, and `224.0.0.0/3`.
3. Blocked IPv6 ranges: `::`, `::1`, `100::/64`, `2001::/32` (Teredo), `2001:db8::/32`, `2002::/16` (6to4),
   `64:ff9b:1::/48`, `fc00::/7`, `fe80::/10`, `fec0::/10` (site-local, deprecated by RFC 3879 but still routable on
   legacy networks), `ff00::/8`.
4. An IPv6 address that embeds an IPv4 address (`::ffff:0:0/96` in dotted or hex form, `::/96`, and
   `64:ff9b::/96`) MUST be checked as its embedded IPv4 address. Without this, `::ffff:a9fe:a9fe` reaches
   `169.254.169.254`.
5. Input that does not parse as an address MUST be refused.
6. When any address a name resolves to is blocked, the connection MUST be refused.
7. The addresses of the miniforge host, of the host the container runtime runs on, and on Kubernetes of every
   node MUST be refused even when public, whatever `:private-allow` lists, since §2.1 keeps the capsule off the
   host. The executor keeps the sidecar's list current: those hosts' interface addresses, each node's
   `InternalIP` and `ExternalIP`, and any the operator lists under `:miniforge/egress :host-addresses`.

The ranges are data in the same EDN resource as §3.1's baseline. A private destination the operator needs (an
internal registry) MAY be listed under `:miniforge/egress :private-allow` as a CIDR in operator configuration.
That list follows §3.1's rule: agent-produced artifacts cannot extend it.

---

## 5. Credential Substitution

### 5.1 Tokens in the Capsule

Every credential that reaches the capsule MUST be substituted under §5.1–§5.4 or be listed under §5.5. A
credential is an env entry whose name or value the redaction policy marks as one, or whose name has a
`credential-word-pattern` word. A secret that the runtime specification delivers as a file (`:scope :file`,
N11 §5.1, §8.1) is a credential too. Its source does not matter. It can be one of the agent's credentials
(`agent-credential-names`, `llm/backend-credential-env`) or an `:env-passthrough` name. It can come from a
trusted plan's env, a mounted secret file, or the env of one exec (release's `GH_TOKEN`). Any other credential
is refused, at acquisition or at the exec that carries it.

An entry is not a credential by its name alone when its value is empty, as are the blanks `untrusted-env-blanks`
sets over an image's credential variables (`MYSQL_PWD=`). Nor is a `GIT_CONFIG_KEY_n` of the `GIT_CONFIG_*`
tuple the executor builds for git (`git-credential-env`): it names a config key such as `core.hooksPath`. Values
are still checked, so a `GIT_CONFIG_VALUE_n` holding the `Basic` header stays a credential (item 5).

For a substituted credential the capsule env carries an opaque token under the credential's variable name in
place of its value. The value MUST exist only in the miniforge host process and the sidecar. The executor MAY
add a credential to a running sidecar through the runtime CLI, as for release's `GH_TOKEN`. The sidecar MUST
apply it before the exec that carries the token runs. Each of its hosts MUST already be intercepted (§5.3 item
1), or that exec fails with `:egress/credential-not-substitutable`. A tunnel opened to a plain-tunnel host
before the addition would stay opaque, and §5.3's checks could not run on it.

1. A token MUST hold at least 128 bits from a CSPRNG and MUST be unique to the capsule.
2. A token MUST keep the credential's public prefix (for example `sk-ant-api03-`) when the agent CLI checks the
   format locally. The prefix is not secret.
3. A token MUST NOT be derivable from the value, and the value MUST NOT be derivable from the token.
4. A file secret is substituted only when the whole file is one credential value, with at most a trailing
   newline. The mounted file then holds the token. A file with other content, such as a JSON key file or a CLI
   login with several fields, falls under §5.5.
5. A wrapper built from a credential is not a second credential. The git remote credential reaches git as a
   `GIT_CONFIG_VALUE_n` holding an `Authorization: Basic` header, and the redaction policy marks that value too.
   The executor MUST issue a token for the underlying credential and build the wrapper from the token. The proxy
   then finds the token inside the `Basic` envelope (§5.3 item 3). Replacing the whole wrapper value with a token
   would drop the header framing and break the clone.

### 5.2 Credential Hosts

Each credential is scoped to exact hosts and to the auth header names that carry it (for example `x-api-key`
or `authorization`). For an agent credential both are declared in a new `backends.edn` field; for
`ANTHROPIC_API_KEY` the host is `api.anthropic.com`. When the backend's endpoint route resolves to another host, that
host replaces the declared one. The override is a base-URL variable such as `ANTHROPIC_BASE_URL` in the miniforge
process env, named by the backend's `:probe-endpoint-routes`. Subdomains are excluded.

Each credential host also declares, as data, every request input it accepts a credential in, whichever
credentials the launch carries: its auth headers, and its auth parameters (query or body field names). A host
with no declaration cannot be a credential host, so a credential scoped to it falls under §5.5. For example:
`{:host "api.github.com" :auth-headers ["authorization"] :auth-params [] :max-param-body 0}`.
`api.anthropic.com` declares `x-api-key` and `authorization`.

Forge credentials (§5.7) are scoped to the launch's `:repo-url` host and its forge API host. They are never
scoped to a remote configured inside the capsule, which the agent can change.

### 5.3 Interception

1. The proxy MUST terminate TLS for every credential host from its start, and for no other host. The credential
   hosts are fixed at acquisition: the hosts of every credential the launch can carry, the forge hosts (§5.7)
   included before any forge credential is issued. Every other allowed host is a plain tunnel.
2. On an intercepted connection the proxy MUST negotiate HTTP/1.1 only, and MUST check each request on it. The
   `Host` header MUST equal the CONNECT host and the SNI. The port MUST equal the CONNECT port. A mismatch is
   refused with `host-mismatch` (§7.1), and the connection is closed.
3. The proxy MUST replace a token with its value only in that credential's declared auth headers, including
   inside a `Basic` envelope there. It MUST NOT substitute in the request target, in other headers, or in the
   body.
4. A request to a credential host MUST be refused in two cases. One is an issued token anywhere but its
   credential's auth headers. The other is one of the host's auth headers (§5.2) carrying a value other than a
   token issued for that header, even when no credential for that header was issued. The first stops an API
   from echoing the value back in a form redaction cannot match (reversed, re-encoded). The second stops the
   agent from using an outside account's key on an allowed host, such as an OAuth token in `authorization`
   beside an issued `x-api-key`. That key would deliver workspace data to its account. A request naming one of
   the host's auth parameters, in its query or in a form or JSON body, is refused under the second case too,
   whatever its value; nothing is substituted there. On a host that declares parameters, the proxy reads such a
   body before forwarding it and refuses one larger than the host's `:max-param-body`, as `param-body-too-large`.
5. The proxy MUST re-encrypt to the upstream with full certificate verification against the sidecar's system
   roots.
6. Plain HTTP MUST NOT be substituted. The token travels as-is, and the upstream rejects it.

A credential listed under §5.5 has no token, so it adds no credential host. On a credential host, the header a
listed credential is carried in is exempt from item 4's second case, and no other header is. A SigV4 request
to Bedrock carries a generated signature in `Authorization`, and the proxy passes it as sent.

### 5.4 Redaction

On an intercepted connection the proxy MUST replace each credential value, and each `Basic` envelope it built,
with the token, in response headers, bodies and trailers. It MUST also replace each encoded form of them listed
below, with the token in the same encoding. Bodies MUST stream. The proxy holds back at most the length of the
longest byte sequence it replaces, minus one byte. That sequence is the longest value, envelope or encoded form.
A sequence split across chunks is then caught, and server-sent events are not buffered.

An upstream can echo a credential inside an encoded string, such as a JSON error message. Byte-literal matching
misses such an echo, so the proxy also matches these forms:

1. JSON string escaping and percent-encoding, each as a standard encoder writes it. A JSON encoder may write `/`
   as `\/`, and percent-encoding may use either case of hex digit, so each spelling counts.
2. Base64, standard and URL-safe, each with and without padding. Inside a longer encoded string a value can start
   at any of three byte offsets, and the proxy matches it at each.
3. Hex, in upper and lower case.

A credential the proxy substitutes MUST consist only of `A`–`Z`, `a`–`z`, `0`–`9`, `.`, `_`, `~` and `-`. JSON escaping
and percent-encoding leave these characters unchanged, so a value's escaped forms are the value itself. Base64 and hex
change every input, so the proxy still matches those forms. Any other credential fails the acquisition, or the exec that
carries it, with `:egress/credential-charset`. The operator MAY instead list its name under `:miniforge/egress
:escaped-credentials`. The proxy then matches its other characters in every spelling a standard JSON or percent encoder
writes, such as `\"` or `\u0022` for `"`. A `Basic` envelope can hold `+`, `/`, `=` and a space, so the proxy always
matches the escaped spellings of those characters in it.

Other transformations are not covered, such as a reversed or encrypted echo. The credential host already holds
the value, and it is trusted not to return it in another form.

Redaction covers every part of a response the upstream writes:

1. The status line. The proxy MUST write each status line itself, interim ones included. It uses the code's name in the
   IANA HTTP Status Code Registry, without any parenthesized note. A code the registry lists as unassigned or unused
   gets an empty phrase. It never forwards the upstream's reason phrase. Only HTTP/1.x responses carry one; HTTP/2 and
   HTTP/3 have none.
2. Every header name and value, in interim `1xx` responses as in the final one. A redirect target in `Location` is a
   header value, and its percent-encoded form above catches a credential inside the URL.
3. The body and the trailers. The proxy frames the body itself (below) and MUST NOT forward an upstream chunk extension.

A token can differ in length from the value or envelope it replaces, so redaction can change a body's length. The proxy
MUST therefore remove `Content-Length` from every intercepted response that has a body, and frame that body with chunked
transfer coding (the client side is HTTP/1.1 only, §5.3 item 2). A response that has no body keeps its other headers,
`Content-Length` included, apart from redaction and the digest fields below. Those are responses to `HEAD` and responses
with status `1xx` other than `101` (refused below), `204` or `304`.

The proxy MUST remove `Accept-Encoding` from intercepted requests. A response that arrives encoded anyway MUST
be decoded before redaction. The proxy forwards it decoded, without `Content-Encoding`, and chunked as above.
Decoding can fail late, for example on a gzip trailer checksum. When it fails before the proxy sends the
response headers, the response is refused with `502` and `response-undecodable` (§7.1). After that, the proxy
closes the client connection before the final chunk, so the client cannot take the body as complete, and
records `response-undecodable`.

Redaction also invalidates byte offsets and body digests. The proxy MUST remove `Range` and `If-Range` from
intercepted requests, as it removes `Accept-Encoding`. A server may ignore `Range` anyway (RFC 9110 §14.2), so
a conforming client accepts a full `200` in its place. A `206` response that arrives anyway is refused with
`502` and `response-partial` (§7.1). The proxy MUST also remove the digest fields `Content-Digest`,
`Repr-Digest` (RFC 9530), `Digest` and `Content-MD5` from every intercepted response, in headers and in
trailers. A digest the upstream computed over the unredacted content would not match what the client receives.

Redaction and §5.3's checks read HTTP messages only. After `101 Switching Protocols` the connection carries
another protocol, such as WebSocket frames, that neither reads. An intercepted request that carries `Upgrade`
MUST be refused with `403` and `upgrade-refused` (§7.1). A `101` that arrives anyway gets `502` with the same
reason, and the proxy closes both connections. A `2xx` answer to a `CONNECT` sent inside the intercepted
connection would open an opaque tunnel the same way (RFC 9110 §9.3.6). Such a request MUST be refused with
`403` and `inner-connect` before substitution or forwarding. The outer `CONNECT` that opened the connection is
not affected.

### 5.5 Credentials the Proxy Cannot Substitute

Signed requests (AWS SigV4 for Bedrock, Google service-account signing for Vertex) carry no token to swap.

1. This covers such a credential, a credential with no declared hosts, and a file secret that §5.1 item 4 cannot
   substitute. None of them may reach a governed capsule unless the operator lists its variable or secret name
   under `:miniforge/egress :in-capsule-credentials`. Otherwise the
   acquisition fails with `:egress/credential-not-substitutable`.
2. A credential injected under that list MUST be recorded by name in evidence (N11 §8.1 permits names).
3. A listed credential and a substituted credential MUST NOT share both a host and an auth header name. The proxy
   could not tell a signature from an outside key there. Such a launch fails with
   `:egress/credential-header-conflict`. On a shared host with different header names, each header follows its
   own credential's rule.

### 5.6 OAuth

`CLAUDE_CODE_OAUTH_TOKEN` is a static bearer credential sent to the backend's API host. It MUST be handled like
an API key under §5.1–§5.4.

A credential that refreshes itself MUST NOT enter a governed capsule. A credential file with a refresh token
(an interactive CLI login) would receive a new access token in a response body. The proxy does not know that
value, so it cannot redact it, and the capsule would hold a real credential. No launch path may deliver such a
credential, by mount or by env. The §5.5 operator list does not admit one.

### 5.7 Forge Credentials

The git remote credential the executor passes to each capsule git command that contacts the remote MUST be
handled under §5.1–§5.4 in governed mode. So MUST the `GH_TOKEN` that release passes to its `gh` commands and to
its in-capsule `git push` and `ls-remote`. Phases share one capsule (N11 §3). A process
started in one phase can read, through `/proc`, the environment of a later phase's `git push` while it runs.

### 5.8 Model Gateway

A backend whose agent CLI takes a base-URL override gets its credential from a model gateway, not from §5.3's
TLS interception. The gateway is a reverse proxy in a per-capsule sidecar. The capsule's CLI gets the gateway's
URL in the backend's base-URL variable and a token in place of the credential. The gateway checks the token,
puts the real credential in the upstream request, and forwards the request to the backend's API host over
HTTPS. The value never enters the capsule.

The hosted worker already works this way: its sandbox holds only `MINIFORGE_MODEL_TOKEN` and a gateway base URL
(`governed-codex`, `components/agent-worker`). This section gives local OCI capsules the same shape.

§5.8 is the only path by which an agent model credential reaches a governed capsule's CLI. A governed launch
whose credential the gateway cannot serve fails. It never falls back to copying the value into the capsule.

#### 5.8.1 Declaration

Each backend that the gateway serves declares a `:gateway` map in `backends.edn`. Every field is data. The
gateway program and the executor contain no backend-specific code.

| Field | `:claude` value | Meaning |
|-------|-----------------|---------|
| `:credential-env` | `"ANTHROPIC_API_KEY"` | The credential the gateway holds |
| `:token-env` | `"ANTHROPIC_AUTH_TOKEN"` | The capsule variable that holds the token |
| `:base-url-env` | `"ANTHROPIC_BASE_URL"` | The capsule variable that names the gateway |
| `:upstream` | `"https://api.anthropic.com"` | The default upstream base URL |
| `:client-header` | `{:name "authorization" :scheme "Bearer"}` | The header in which the CLI sends the token |
| `:credential-header` | `"x-api-key"` | The header in which the gateway sends the value |
| `:auth-headers` | `["authorization" "x-api-key"]` | Every request header the upstream reads a credential from (§5.2) |
| `:routes` | see below | The requests the gateway accepts |
| `:stream-interrupted` | `{:event "error" :data {:type "error" :error {:type "api_error"}}}` | The event that ends a stream the upstream cut (§5.8.7) |
| `:provider-env` | see below | The capsule variables that take the CLI off the gateway |
| `:drain-ms` | `5000` | How long a stopped gateway waits for requests in flight to write their lines (§5.8.10); `5000` when absent; at most 2147483647 |
| `:secret-wait-ms` | `30000` | How long a started gateway waits for its secret (§5.8.4); `30000` when absent |
| `:build-timeout-ms` | `900000` | The longest the gateway image build may run (§8.3); `900000` when absent. One image serves every backend, so a build already running keeps the ceiling it started with |

`:routes` is a vector of `{:method :path}` maps, matched exactly. A `:local` entry, always `{:status 204}`, is
answered by the gateway itself, without contacting the upstream. Every `HEAD` route MUST be `:local`, since the
server library adds `Content-Length` to any other response to `HEAD` (§5.8.7 item 7):

```clojure
:routes [{:method "POST" :path "/v1/messages"}
         {:method "POST" :path "/v1/messages/count_tokens"}
         {:method "HEAD" :path "/api/hello" :local {:status 204}}]
```

Claude Code sends `HEAD /api/hello` to its base URL as a connectivity check, without a credential. The gateway
answers it with `204` and no body, never contacts the upstream for it, and records it like any other request
(§5.8.10). Such a route needs no token (§5.8.5).

The upstream is the declared `:upstream`, unless the miniforge process env sets the backend's base-URL variable
(§5.2). That value then replaces `:upstream`. It MUST be an `https` URL with a host, no userinfo, a port from 1
to 65535 if it gives one, and no query or fragment, since the relay appends each request's path and query to it
(§5.8.5), or the acquisition fails with `:egress/gateway-upstream-invalid`. The capsule never chooses the
upstream.

The acquisition fails with `:egress/credential-not-substitutable`, before it creates anything, when:

1. the backend has no `:gateway` declaration, as for `:codex` today;
2. the launch's credential is not the declared `:credential-env`, as for `CLAUDE_CODE_OAUTH_TOKEN` today;
3. no value resolves for the declared credential (§5.8.3);
4. `:model-gateway/backend` is not a keyword, a refusal that names the value's type and never the value;
5. the launch's agent backend, its `:agent-backend` or else the configured `[:llm :backend]`, is not the gateway's
   backend, since the agent's CLI would read a credential the gateway does not serve.

A declared `:drain-ms` that is not a whole number from 1 to 2147483647 (`Integer/MAX_VALUE`, the gateway's
`max-drain-ms`) fails it with `:egress/gateway-drain-invalid`, before the credential checks. Under that bound the
stop grace in whole seconds stays a 32-bit count and the drain's deadline in nanoseconds stays a 64-bit integer.

A value outside §5.4's character set fails it with `:egress/credential-charset`, and a value shorter than 16
bytes with `:egress/credential-too-short`. A blank value has no §5.8.8 forms, and a redaction pattern of none
matches at every position; a short one matches ordinary text, so redaction would rewrite responses, and below
6 bytes the aligned base64 forms do not all exist. Provider keys are far longer. The gateway applies the same
floor to the value it receives and does not start below it. The `:escaped-credentials` list does not apply to
a gateway credential. Each refusal message names the backend and the variable, never a
value. `CLAUDE_CODE_OAUTH_TOKEN` and the Codex CLI can be added later by their own declarations.

`:provider-env` lists the variables that take the CLI off the path §5.8.3 sets up. For `:claude` they are read
from the provider selection and provider variable list of Claude Code 2.1.332, the version the task image pins.
`CLAUDE_CODE_USE_BEDROCK`, `CLAUDE_CODE_USE_VERTEX`, `CLAUDE_CODE_USE_FOUNDRY`, `CLAUDE_CODE_USE_ANTHROPIC_AWS`,
`CLAUDE_CODE_USE_ANTHROPIC_GOOGLE_CLOUD` and `CLAUDE_CODE_USE_MANTLE` each make it call a cloud provider and
ignore `:base-url-env`; `CLAUDE_CODE_USE_GATEWAY` puts it in a cloud-gateway mode with its own sign-in. The
capsule holds no credential for either, so nothing leaks, but the run fails with an error that does not name the
gateway. A launch whose capsule env would hold one non-blank, from the launch env, a variable `:env-passthrough`
names or the image's ENV, therefore fails with `:egress/provider-mode-unsupported`, naming the variable, before
it creates anything.

#### 5.8.2 Topology

The gateway's networks follow the launch's network profile (§1). A governed launch that gives no profile runs
under `:standard` (§1 item 1). The table compares the capsule's reach on `main` today (Annex A) with its reach
behind the gateway. "Default network" is the runtime's default network.

| Profile | Capsule today | Capsule with the gateway | Sidecar | Open-egress warning |
|---------|---------------|--------------------------|---------|---------------------|
| none given | as `:standard` | as `:standard` | as `:standard` | as `:standard` |
| `:standard` | default network: the internet, outside names through the host's resolver, the host, other default-network containers | default network as today, plus the gateway network: the same reach, plus the gateway by name; names through the gateway network's resolver, which forwards | gateway network only | yes |
| `:restricted` | `--network=none`: nothing | internal network: the gateway, and the egress proxy once built; no outside name | internal network and its own outbound network | no |
| `:none` | `--network=none`: nothing | refused, `:egress/gateway-needs-network` | none | not applicable |
| `:full` | default network, as `:standard` | refused, `:egress/profile-forbidden` (§1 item 2) | none | not applicable |

The open-egress warning is the operator's decision that open egress in governed mode is announced loudly. No
code emits it today (Annex A). The executor MUST emit it, as a catalog message at warning level naming the
capsule, for every governed capsule whose egress is unrestricted: today every `:standard` capsule, with a
gateway or without.

**Scoped exception to N11D2.EG.1–EG.3.** The gateway network's outbound route belongs to the sidecar, not to
the capsule, and the gateway program uses it only for its upstream. It builds every upstream URL from the
configured upstream (§5.8.1) and a declared route's path, with the request's query; it follows no redirect
(§5.8.6) and opens no other connection. The capsule's own route under each profile is the table's.

**`:standard`.** This topology is interim. It keeps the capsule's egress as it is today and moves only the model
credential to the gateway. The capsule's default-network attachment is the deviation from §1 item 4 and
N11D2.EG.1 that Annex A records; the gateway adds no route to the capsule. The open-egress warning fires.
§2.1's internal network and egress proxy replace this topology when they are built, and `:standard` then takes
the `:restricted` shape below with the baseline list added.

1. At acquisition the executor creates one gateway network for the capsule. It is a routed network that no
   container outside it can reach, created by the registry's `:network-modes/isolated` vector (§8.2). For
   Podman that is `network create --opt isolate=strict`. The network's default route has a higher metric than
   the default network's, from the registry's route-metric vector (Podman `--opt metric=200`).
2. The capsule attaches to the default network first, as today, and then to the gateway network. Its default
   route stays on the default network, because the gateway network's route has the higher metric. The sidecar
   attaches to the gateway network only, and its upstream calls leave through it.
3. The gateway listens on one TCP port (8790) for plain HTTP/1.1. It opens no other listener: no debug, JMX
   or attach port. The gateway network's only other member is the capsule, so only the capsule can reach it.
   This meets §2.2 item 4.
4. The capsule names the gateway by the sidecar's container name, which the gateway network's resolver serves.
   That resolver also forwards outside names.

**`:restricted`.** The gateway composes with §2.1:

1. The executor creates the capsule's internal network (`:network-modes/internal`, §2.1 item 1) and a second
   network for the sidecar's upstream calls (`:network-modes/isolated`). Both carry the ownership label.
2. The capsule attaches to the internal network only. The sidecar attaches to both (`:network-attach`). When
   §2.1's egress proxy is built, it joins the same internal network, so the capsule reaches the proxy for its
   allowlist and the gateway for its model, and nothing else.
3. The gateway binds its listener to its address on the internal network only, so it accepts no connection on
   its outbound network (§2.2 item 4). The executor reads that address after `run` and delivers it with the
   secret (§5.8.4).
4. The capsule resolves the sidecar's name through the internal network's resolver and resolves no outside name
   (§2.1 item 4). The gateway's upstream host is not added to the capsule's allowlist: only the sidecar needs
   it.
5. The OCI executor has no egress proxy yet; today it runs `:restricted` as `--network=none`. Until the proxy is
   built, a `:restricted` capsule with a gateway reaches only the gateway. A workspace bootstrap that clones
   over the network then fails (N11 §4.2), as it does under `--network=none` today.

**`:none`.** An agent CLI needs its gateway, and `:none` allows no network. A launch under `:none` that asks
for a gateway fails with `:egress/gateway-needs-network` before any network or container exists. The message
says that the backend's CLI needs the model gateway and that `:none` allows no network. It never runs the
capsule with a network instead.

Measured on Podman 5.8 with netavark, rootful on macOS:

1. A capsule on the default network and on a DNS-enabled `--internal` network gets only the internal
   network's resolver. That resolver does not forward, so the capsule cannot resolve outside names.
2. With `--disable-dns` on the internal network the capsule resolves outside names but cannot resolve the
   sidecar's name.
3. `--opt isolate=true` still lets a container on the default network reach the sidecar.
4. With `isolate=strict`, the capsule resolves the sidecar and outside names and reaches outside hosts over
   HTTPS. A container on the default network, and one on another isolated network, cannot reach the sidecar.
5. With a capsule on an `--internal` network only and a sidecar on that network and an `isolate=strict`
   network, the capsule reaches the sidecar by name, resolves no outside name, and connects to no outside
   address, while the sidecar reaches outside hosts over HTTPS. A container on the default network cannot reach
   the sidecar's outbound address.
6. Podman refuses `--network <name>` together with `--network=none` with exit 125, so `:none` is refused by the
   executor before `run`, never left to the runtime.
7. A capsule on the default network and then an `isolate=strict` gateway network reaches the gateway by name,
   the internet, the host through `host.containers.internal`, and other default-network containers. A capsule
   on the gateway network alone reaches the first three but not default-network containers.
8. netavark 1.17.2 turns IPv4 forwarding off on an `--internal` network's bridge. A network created after that
   one is removed can get the same bridge name, and its first containers then have no egress, for as long as
   any container keeps the bridge up. The executor therefore names every bridge it creates itself (§8.2), from
   the ownership id, so no runtime-allocated name is ever an internal bridge's.
9. A container on the default network and a second routed network gets a default route on each, both with
   metric 100, whether the second is attached at `run` or by `network connect`. Which one carries traffic then
   depends on route order. With `--opt metric=200` on the second network, the default network's route is the
   one used, and a container on that network alone still reaches outside hosts through its metric 200 route.

#### 5.8.3 Token

1. The executor draws 32 bytes from a CSPRNG for each acquisition and encodes them as unpadded base64url
   (43 characters), the form `governed-codex/credential?` accepts. This exceeds §5.1 item 1's 128 bits. The
   token carries no prefix, because the CLI does not check the format of `:token-env`.
2. Phases share one capsule (N11 §3), so one token serves every phase of the run.
3. The token exists only in the miniforge host process, the sidecar, and the capsule's env. It MUST NOT be
   logged, written to evidence, or put in an event (N3 §8).
4. The capsule env carries `:base-url-env` naming the gateway, and `:token-env` holding the token. It carries
   no value under any of the backend's `:credential-env` names.
5. The capsule env sets `NO_PROXY` and `no_proxy` to include the sidecar's name and, under `:restricted`, its
   internal address. Each is merged with the value the capsule's env already has, comma-joined, and never
   replaces it. A capsule can hold `HTTP_PROXY` or `HTTPS_PROXY`, from the operator's environment or from
   §2.1's egress proxy under `:restricted`, and a CLI that honors them would otherwise send its gateway
   traffic to the proxy. The value the capsule already has includes what the runtime adds: a local Podman
   passes its own proxy variables, and a value the launch sets replaces them (measured on Podman 5.8.3).
6. The token is void when release removes the sidecar. No other process accepts it.
7. The value comes from the launch's env when a trusted plan carries it, and otherwise from the miniforge
   process env.

#### 5.8.4 Value Delivery and Sidecar Isolation

The value and the token reach the sidecar only on stdin. They never appear in argv, in the sidecar's env, in an
`--env-file`, or in a file under container storage. A runtime records `-e` values and `--env-file` contents in
the container's configuration, which `inspect` prints, so §2.2 item 2's env file is not used here.

1. The executor starts the sidecar with an empty tmpfs at a fixed path, owned by the sidecar's user, mode
   `0700`, `noexec`, `nosuid`, `nodev`, and capped at 1 MiB.
2. The executor runs `exec -i` in the sidecar with a fixed command that writes stdin to a file in that tmpfs
   and renames it into place. The command's argv holds only paths. The stdin bytes are an EDN map of the token
   and the value, and under `:restricted` the address the gateway binds (§5.8.2).
3. The gateway waits up to the declaration's `:secret-wait-ms` for that file, reads it, deletes it, and only
   then binds its listener. Without the file by then, it exits.
4. The sidecar's env is the image's `ENV` only. It inherits nothing from the miniforge process (§2.2 item 1).
   Its non-secret configuration (upstream, routes, headers, port, `:drain-ms`, `:lifetime-ms`) reaches it as a
   read-only mounted EDN file. The executor takes `:drain-ms` from the declaration and `:lifetime-ms` from the
   launch's time limit (§5.8.9). The gateway has no value of its own for either. It does not start without a
   `:drain-ms` from 1 to 2147483647 and a positive whole number for `:lifetime-ms`.
5. The gateway program is the `model-gateway` component's source files, mounted read-only (§8.3). The executor
   stages them in a new directory it makes owner-only under java.io.tmpdir. Before it makes that directory, it
   checks java.io.tmpdir's real path and each directory above it, the file system's root included: each must be
   owned by uid 0 or the executor's own uid, and not writable by its group or others unless its sticky bit is set.
   The executor's uid is the effective uid that `/usr/bin/id -u` prints, run with an empty environment and stopped
   if it has not exited within 5 seconds. Otherwise, on a file system that gives no
   POSIX owner and mode, or when that uid cannot be read, it fails the launch with
   `:egress/gateway-program-dir-unsafe` and makes nothing. It makes the directory in that real path. Before it
   writes any file there, it reads the new entry without following a link: the entry must be a directory that the
   executor's uid owns and that its group and others cannot write. Otherwise it deletes the entry and fails the
   launch with the same code. Both refusals come before any network or container exists. A deletion that fails is
   reported with the refusal, with the directory to remove.
6. The sidecar runs with the capsule's hardening flags: `--cap-drop=ALL`, `--read-only`,
   `--security-opt=no-new-privileges`, a non-root user, and the registry's memory, CPU and process limits.
7. Its complete mount set is the read-only root, the read-only program directory, and item 1's tmpfs. Nothing
   else is writable. Podman's `--read-only` adds writable tmpfs mounts at `/tmp`, `/var/tmp` and `/dev/shm`
   unless `--read-only-tmpfs=false` is given (measured on Podman 5.8.3), so the sidecar argv carries the
   registry's flag that turns them off. The gateway needs no `/tmp`: in the gateway image, with every path but
   item 1's tmpfs read-only, a babashka program using the gateway's libraries (http-kit's server and the JDK
   HTTP client) listened, answered a request, and completed an HTTPS call upstream with certificate
   verification.

The sidecar holds the real value, so its launch passes a gate before the executor creates its networks or any
container. The gate checks the `run` argv the executor will execute, not a description of it. It applies the
capsule's security gate (`plan-security`, N11-delta §6), with the program directory as the only allowlisted
host path, and these rules:

1. No privileged mode, and no `--cap-add`, `--device` or `--security-opt` that weakens §5.8.4 item 6.
2. `--cap-drop=ALL`, `--read-only`, `--security-opt=no-new-privileges`, a numeric non-root user, and item 6's
   limits, each given once with the registry's value. A boolean flag counts only as the runtime reads it: in
   `--http-proxy false` Podman reads `false` as the image.
3. One host mount: the program directory, read-only, given as `-v` or `--volume`. No `--mount`, runtime socket,
   other bind mount, volume or writable bind. The only tmpfs is the secret path of item 1, with item 1's options,
   and the registry's flag that stops the runtime adding its own writable mounts is present (item 7).
4. Attachment only to the networks §5.8.2 gives the sidecar for the launch's profile.
5. No published port (`-p`, `--publish`, `-P`, `--publish-all`).
6. The image as the id §8.3's build produced (`sha256:<64 hex>`), with `--pull=never`.
7. No `-e`, `--env`, `--env-file` or `--env-host`, and the registry's flag that stops the runtime adding the
   host's proxy variables, so the sidecar's env is the image's `ENV` only (item 4).
8. No part of the value or the token anywhere in the argv: both arrive on stdin (item 2).

Any finding, `:review` included, refuses the launch: the acquisition fails with `:security-policy-violation`
naming each rule that failed, and nothing has been created.

#### 5.8.5 Requests

A request whose method and path equal a route that declares `:local` is answered with that route's `:local`
response before the checks below. It never reaches the upstream and gets no body, so it needs no credential. The
exemption follows the declaration: a route without `:local` is never exempt, whatever its path. Every other
request is checked in this order:

1. **Credential.** The `:client-header` MUST hold exactly the scheme, one space, and the token, compared in
   constant time. Every other `:auth-headers` header MUST be absent or empty. Otherwise the request is refused
   with `credential-not-issued` (§7.1). Duplicate headers arrive joined by commas, so they never match and are
   refused.
2. **Route.** The method and path MUST equal a `:routes` entry. The query string is not matched. Otherwise the
   request is refused with `path-not-allowed`. A `CONNECT` request matches no route.
3. **Upgrade.** A request that carries `Upgrade` is refused with `upgrade-refused`.

A refusal is a `403` as in §7.1, with `X-Miniforge-Egress-Refused`. Its body names the reason, not a host.

An accepted request is forwarded with its method, path, query and body. The gateway removes the hop-by-hop
headers (RFC 9110 §7.6.1), `Host`, `Content-Length`, `Expect`, `Accept-Encoding`, `Range`, `If-Range`,
`Cookie`, and every `:auth-headers` header. It then adds `:credential-header` with the value. Every other header
is forwarded unchanged, `anthropic-version` and `anthropic-beta` included.

§5.3 item 4's first case, a token found outside its auth header, is not refused here. That rule keeps an
intercepting proxy from substituting a token that the upstream could echo in an unmatchable form. The gateway
never substitutes in the body, query or other headers, so the value cannot enter them. A token copied there
reaches the upstream as an inert string: it is valid only at the gateway, which only the capsule can reach.
Refusing it would also fail runs whose prompts quote the capsule's env. §5.3 item 4's second case applies in
full, as item 1 above.

The gateway buffers a request body before forwarding it, up to 32 MiB, the upstream's own request limit. A
larger body is refused with `413`.

#### 5.8.6 Upstream

1. The gateway connects to the upstream over HTTPS only, with full certificate verification against the
   sidecar image's system roots.
2. It follows no redirect. A `3xx` is returned to the capsule like any other response.
3. §4's destination guard does not apply to the gateway's upstream. The guard stops the capsule from choosing
   a destination; here the operator fixes the host at acquisition (§5.8.1) and the capsule chooses only a path
   and query among the declared routes.
4. When the gateway cannot reach the upstream or verify its certificate, it answers `502` with
   `upstream-unavailable` and its own text only (§7.1). So it does when the upstream sends no response headers
   within the response timeout, ten minutes unless the gateway's configuration sets another: a response that is
   not streamed sends its headers only when the completion is done.

#### 5.8.7 Responses

The server library cannot abort a response once its headers are out: closing the channel always writes the final
chunk, so a cut body would reach the client framed as complete. The gateway therefore streams only server-sent
events and reads every other response to its end before sending any of it.

1. **Status line.** The gateway writes each status line itself. The reason phrase is the server library's own
   text for the code. It never carries upstream text, which is §5.4 item 1's purpose, but it is not always the
   IANA name: the library writes `429 Client Error (429)`, for example. Interim `1xx` responses are not
   forwarded.
2. **Headers.** The gateway removes the hop-by-hop headers, `Content-Length`, `Content-Encoding`, `Set-Cookie`,
   and §5.4's digest fields. It redacts every other header name and value (§5.8.8). A header whose name, once
   redacted, is not a field-name (RFC 9110 §5.1) is removed: the server library answers a response that carries one
   with its own `500`.
3. **Buffered responses.** A response that is not `text/event-stream`, or that carries a content coding, is read
   to its end, up to 32 MiB, whatever its framing. A `gzip` or `deflate` body is then decoded, up to the same
   limit. The body is redacted and sent with the gateway's own `Content-Length`. A body that ends early or
   cannot be read gets `502` with `upstream-interrupted`, a larger one `502` with `response-too-large`, and one
   that fails to decode or uses another coding `502` with `response-undecodable`. No part of such a body is
   sent. Error bodies are forwarded unchanged apart from redaction. A response whose Content-Type holds a comma is
   buffered too, since a repeated field or a list in one names more than one media type.
4. **Streamed responses.** A `text/event-stream` response with no content coding is framed with chunked transfer
   coding, and forwarded in whole events only. The gateway holds the bytes of the current event until the blank
   line that ends it, up to 1 MiB, then redacts the event and writes it as one chunk. An event's size is its bytes
   without line terminators (CR, LF or CRLF), the blank line's included, so the bound does not depend on the
   terminator the upstream uses or on where it splits its reads. An event that grows past 1 MiB is an
   interruption. Holding to the event boundary also covers §5.4's hold-back, since an event is
   redacted whole. When the upstream connection fails before the body ends, an event passes the bound, or the
   body ends cleanly before the blank line that ends its last event, the gateway drops the partial event, sends
   the backend's `:stream-interrupted` event, and closes the response. The event uses the backend's own
   streaming error form. The gateway puts its catalog message, which says that the gateway ended the response early, at
   `[:data :error :message]`, serializes `:data` as one line of JSON, and writes
   `"\n\nevent: " event "\ndata: " json "\n\n"`. The leading blank line ends any event the cut left open.
   JSON escapes every quote, backslash and newline, so no message can break the frame. The request's
   evidence line records `upstream-interrupted`. A failure inside the gateway ends the request the same way
   once a streamed response's headers are out, while the response is still writable, and records
   `gateway-error`: the client sees an interrupted result, never one that looks complete. Before the headers go
   out, such a failure gets `502` with `gateway-error`.
5. **Partial content.** A `206` gets `502` with `response-partial`.
6. **Trailers.** Upstream trailers are dropped. The server library cannot send trailers.
7. **Bodyless responses.** A relayed `204` or `304`, and a `:local` `204`, get no body and no `Content-Length` (RFC 9110
   §8.6), in place of item 3's. A relayed `205` gets no body and `Content-Length: 0` (RFC 9110 §15.3.6) in one closing
   send, never as a stream, whatever its media type. A `304` keeps its validators and cache headers. No response to
   `HEAD` is relayed (§5.8.1). Measured: the server library in babashka 1.13.231, the image's (§8.3), sends neither for
   a `204` or `304` whose body is nil, and adds `Content-Length` to any other response to `HEAD`, which §5.8.11 item 9
   covers. It sends `Content-Length: 0` for a `205` and closes the response after its head, so a `205` sent as a stream
   would end as if the capsule had closed it. The one in babashka 1.12.217 also adds it to every `304` and to a `204`
   whose body is empty, sends `Content-Length: 0` for a `205` whose body is nil, and streams the body of one that has
   one.

The upstream client reports a body cut short, under a `Content-Length` or chunked framing or an HTTP/2 reset, as
an I/O error, not as its end. A body whose end is the closing of an HTTP/1.1 connection has no such signal: there
the close is the end.

#### 5.8.8 Redaction Scope

The gateway replaces the value with the token in each form §5.4 lists. The value is limited to §5.4's character
set, so its JSON-escaped and percent-encoded forms are the value itself. The gateway matches:

1. the value as raw bytes;
2. its base64 encodings, standard and URL-safe, each with and without padding, at each of the three byte
   offsets;
3. its hex encoding, in upper and lower case.

In bodies and header values the forms are matched exactly. In header names they are matched without regard to
ASCII case: the gateway's client speaks HTTP/2 to the upstream, and HTTP/2 lowercases field names (RFC 9113
§8.2.1), so a mixed-case value echoed in a name arrives lowercased. Forms that differ only in case, such as hex
lower and upper, share one name match. Bodies and header values keep exact matching: HTTP/2 does not change
their case.

Each base64 form of the value is replaced by the same form of the longest prefix of the token whose length in bytes
is congruent to the value's modulo 3, so a replacement ends in a partial group of the size of the form it replaces
and an echo inside a longer base64 string still decodes. An echo embedded in a longer base64 string keeps up to 2
bytes of the value at each end, a property of base64 alignment: the 4-character groups at its ends also encode the
bytes beside it.

A `Basic` envelope is never built, because the gateway sends the value in its own header.

#### 5.8.9 Lifecycle

`acquire-environment!` performs these steps in order when the launch carries a gateway credential:

1. Resolve the profile (§5.8.2) and refuse `:none` and `:full`. Check the capabilities the profile needs
   (§8.1), resolve and check the declaration and the value (§5.8.1), take the sidecar's lifetime (below), and
   draw the token. Gate the sidecar's `run` argv (§5.8.4). Nothing exists yet, so a failure here removes nothing.
2. Create the profile's networks, each labeled with the ownership id.
3. Create and start the sidecar on them, labeled with the ownership id. Deliver the value (§5.8.4). Wait until
   the gateway reports ready on stdout and the runtime, asked after that read, reports the sidecar running. A
   sidecar the runtime reports stopped fails the start, ready line or not. The delivery and each read of the
   sidecar's stdout and state name it by the full container id its `run` printed, not by its name. A `run` that
   prints no full id fails the start.
4. Gate the capsule's launch again, with the time left before the run's deadline then, so its keep-alive does not
   include the time step 3 took. The keep-alive counts from the capsule's own start, in whole seconds rounded up
   (`launch/keep-alive-command`). A deadline passed by then creates nothing, and steps 2 and 3 are undone as
   for a failed start. Create the capsule from that plan on its network, with §5.8.3's env and the ownership label.
5. Bootstrap the workspace (N11 §4.2).

The ownership id is the acquisition's attempt UUID, which the executor already sets on the capsule as label
`ai.miniforge.launch-attempt`. Removal follows §2.3: the capsule, then the sidecar, then the networks, each only
when its label holds this id, a network without detaching or removing a container. A network still in use
fails release with `:egress/network-in-use`.

Release removes the capsule before it stops the sidecar. No request can start after that, and a request in
flight ends as soon as the gateway sees its client close (§5.8.10), so the sidecar's grace can be short. Release
then stops the sidecar with the runtime's `stop` and a grace longer than the declaration's `:drain-ms`, so the
gateway's own wait ends before the runtime kills it, and the stop command's timeout is derived from that grace.
It reads the stopped sidecar's stdout (§5.8.10) and then removes it. A capsule whose removal fails does not keep the
sidecar: release still stops and removes it, since a sidecar kept beside a capsule release could not stop would keep
that capsule's path to the credential, and release returns the capsule's failure.

The sidecar also ends itself. Its `:lifetime-ms` is the capsule's time limit as step 1 reads it, plus the
declaration's `:drain-ms`, plus 120 s, the bound release puts on each stop and removal. That limit is the soonest
of the time left before the run's deadline, the launch's `:time-limit-ms` and the task's timeout (N11 §2.2). A sum
past the largest signed 64-bit integer is that integer. The gateway counts its lifetime from its ready line. Once
the lifetime has passed, it writes `{:model-gateway/lifetime-ended true}`, then stops as on the runtime's stop
signal (§5.8.10) and exits with status 0. When a stop signal comes first, it writes no lifetime line. A release
after the gateway has exited reads the same lines and removes the sidecar: the runtime's `stop` of an exited
sidecar succeeds, and its logs keep the lines (measured on Podman 5.8.3). The capsule's limit is read again at
step 4, and its keep-alive starts after the sidecar's ready line, so the sidecar ends at least the drain time
plus 120 s after the capsule, less the time from that ready line to the capsule's start and the keep-alive's
rounding up to a whole second. A launch with no time limit, or one whose limit is not a whole number of
milliseconds or gives no positive lifetime, fails at step 1 with `:egress/gateway-unbounded`, before anything
exists.

An acquire that fails after step 3 undoes steps 2 and 3. A sidecar release that fails there is tried once more,
keeping the first release's evidence entry when it had one, unless the retry read complete evidence, which is
kept. One that fails again leaves the acquire's failure naming what is left, under `:gateway-left`: the attempt,
the sidecar's name and the networks' names, and nothing else. A release there that throws is rethrown unchanged,
carrying the first release's failure, when there was one, and `:gateway-left` when a record is left. An acquire
that finishes after its caller stopped waiting, at its deadline or on an interrupt of the caller, is held by no
caller. It is released, and a release of it that fails or throws is logged with its code or class and
`:gateway-left`, as is one whose capsule was not removed. One that failed is logged with its code when it carries
`:gateway-left`, and no release runs.

Each acquisition's names hold its ownership id: the capsule's name carries all 128 bits of the attempt UUID, as
25 base-36 characters, zero-padded, and the sidecar's and networks' names derive from the capsule's. The
capsule's name is 49 characters, its network's 53 and its sidecar's 57, each a DNS label of at most 63. The name
does not show the UUID's usual form: the gateway's record, kept under the capsule's name, holds the attempt UUID,
and each container and network of the attempt carries it in its `ai.miniforge.launch-attempt` label, so an
operator finds an attempt's resources by that label, not by name. A later acquisition of the same
task never reuses a name, so a release of an earlier one, however late, names none of the later one's resources,
and a resource an earlier attempt left does not block a later create. Release learns the ownership id only from
the executor's record of the acquisition, and never derives it from a resource found by name, the capsule's
label included. With no record, release removes nothing of the gateway. If no sidecar or network with one of
its own acquisition's expected names exists, release succeeds (N11 §10.2). Otherwise it fails with
`:egress/gateway-unowned`, naming the resources it found, and the operator removes them.

#### 5.8.10 Evidence

The gateway writes one line to stdout per request: the route, the status, the refusal reason if any, and the
duration. The route is the matched declared route's method and path, or a fixed placeholder: `unmatched-method`
for a method no route declares, `unmatched-route` for a declared method on an undeclared path. The client's own
method, path and header names never reach a log line, so a token or value a capsule puts in them is not
recorded. The gateway never writes a header, body, query, token or value. Release reads these lines after it
stops the sidecar and before it removes it (§5.8.9), and records them under `:evidence/model-gateway` (§9).
When release cannot read them whole, it still removes the sidecar and records
`:evidence/model-gateway-unavailable` with the reason in place of `:evidence/model-gateway`, never an empty
list. That happens when no sidecar holds the ownership id, or when the read fails, times out or passes the
runner's capture limit. The reason holds none of the runtime's stderr. When the capsule closes the connection
before the gateway does, the gateway stops waiting on the upstream, closes the upstream response, and records
`client-closed`, one line for the request as always.

On the runtime's stop signal (SIGTERM) the gateway stops its server, which accepts no more connections and
closes those of requests in flight. Each such request's relay then ends and writes its line, with reason
`client-closed`. The gateway waits up to `:drain-ms` for every request in flight to write its line. When none
remains, it writes a last line,
`{:model-gateway/drained true :model-gateway/requests N}`, where N counts the requests that ended, each of which
it gave a line, a line whose write failed included, and exits. When `:drain-ms` passes with a request still in
flight, it exits without that line. The lines are whole only when that line ends the output and exactly N request
lines precede it. Without it, release records the marker with reason `:not-drained`; with a count that differs
from the request lines read, with `:count-mismatch`. A gateway the runtime kills at the end of the grace writes no
last line either, so its evidence is marked missing, never cut short.
The end of the gateway's lifetime (§5.8.9) stops it the same way, after its lifetime line. That line, like the
ready line, is not a request line.

The HTTP decoder refuses some requests before the gateway's handler runs, a method it does not support
included, so a token-valued method never reaches the handler. Measured: babashka 1.13.231's http-kit answers
`400` with the fixed body `Unsupported HTTP method` and closes, and babashka 1.12's closes the connection.
Neither writes to stdout or stderr, and such a request leaves no evidence line. The gateway adds no logging of
decoder errors. `unmatched-method` is therefore the line of a method the decoder supports and no route
declares, such as `GET`.

#### 5.8.11 Known Limits

1. Any process in the capsule can read the token and make model calls through the gateway, limited only by
   `:routes`.
2. There is no per-run spend or rate limit yet.
3. Each capsule gets one more container. Measured on an arm64 Mac (Podman 5.8, rootful) with the gateway
   program under babashka 1.13.231 on the eclipse-temurin base (§8.3), hardened as §5.8.4 requires: the gateway
   reports ready 1.2 to 1.5 s after `run`, secret delivery included, with about 93 MB resident and 5 threads
   while idle, and about 108 MB and 9 threads after one verified upstream call.
4. The capsule's egress stays open under `:standard` until §2.1's proxy exists, and the open-egress warning
   fires (§5.8.2).
5. A `:restricted` capsule reaches only the gateway until §2.1's proxy exists, so a workspace bootstrap that
   clones over the network fails under it (§5.8.2).
6. Redaction covers §5.8.8's forms only. A reversed, re-encoded or encrypted echo is not caught, as under §5.4.
7. The server library reads a request's whole body before the handler sees it, and queues streamed chunks without
   backpressure. A client that stops reading grows the queue until the sidecar's memory limit ends it, which
   fails the run.
8. The server library adds `Content-Type: text/html; charset=utf-8` to a relayed response other than a `304`
   that has none, such as an upstream `204` without one.
9. A refusal to `HEAD` has no body but carries the server library's `Content-Length` of its refusal text, which a
   `GET` of the same request need not match. This is a known deviation from RFC 9110 §8.6, which allows that
   field in a response to `HEAD` only when it equals the `GET`'s. The server library causes it: it adds the field
   to every response to `HEAD` but a `204` or `304` with a nil body, and its `0` for a nil body matches no better
   (measured in babashka 1.13.231).
10. The provider check (§5.8.1) reads the capsule's env only. A settings file the agent writes inside the capsule
    can still set a `:provider-env` variable, and its run then fails with the provider's error.
11. On a host whose temp directory has no POSIX attribute view (no `unix:uid` and `unix:mode`), the gateway does
    not start: staging its program fails with `:egress/gateway-program-dir-unsafe` (§5.8.4 item 5).

---

## 6. Proxy CA Trust

### 6.1 Per-Capsule CA

1. The sidecar MUST generate its CA at start. The CA private key MUST NOT leave the sidecar.
2. The CA MUST be destroyed with the sidecar at DESTROY. A CA MUST NOT be shared across capsules.
3. Leaf certificates MUST be issued only for credential hosts (§5.2).

### 6.2 Trust in the Capsule

At step 4 of §2.3 the executor writes a combined bundle to a tmpfs path in the capsule. The bundle holds the
image's system roots plus the proxy CA. The executor then sets:

| Variable | Read by |
|----------|---------|
| `NODE_EXTRA_CA_CERTS` | Node CLIs, including Claude Code; adds the proxy CA to the built-in roots |
| `SSL_CERT_FILE` | OpenSSL and rustls-based clients that read it |
| `CURL_CA_BUNDLE` | curl |
| `GIT_SSL_CAINFO` | git |
| `REQUESTS_CA_BUNDLE` | Python `requests` |

`NODE_EXTRA_CA_CERTS` names the proxy CA alone. The others replace the default store, so they name the combined
bundle, or tunneled hosts would fail to verify.

### 6.3 Per-Backend Trust

Each CLI backend MUST declare in `backends.edn` the variables through which it trusts an added CA. A backend with
no such declaration MUST NOT run in a capsule whose credentials are substituted.

The Codex CLI's trust mechanism is not settled. Before Codex runs under this delta, a conformance test MUST show
it completing one call through the intercepting proxy. Only §6.2's variables are set (Test Obligation 6).

A credential served by the model gateway (§5.8) needs no CA: the capsule speaks plain HTTP to the gateway, and the
gateway verifies the upstream against its own system roots.

---

## 7. Refusals

### 7.1 Proxy Response

The proxy answers a refusal in HTTP when the connection can carry one. That covers a CONNECT refused before
`200`, a plain HTTP request, and a request on an intercepted connection. The answer is HTTP `403` with header
`X-Miniforge-Egress-Refused` set to the reason. The plain-text body names the refused host and the reason in one
sentence. A response refused under §5.4 before its headers are sent is replaced by `502` with the same header.

When the proxy cannot reach an upstream or verify its certificate (§5.3 item 5), it answers `502`. Every response the
proxy generates, that `502` and each refusal, carries only its own text. That is the host the capsule named and, for a
refusal, the reason. The proxy MUST NOT quote upstream text in one. It relays no reason phrase, header, body, TLS alert,
certificate field, connection error message or HTTP/2 `GOAWAY` debug data.

A plain tunnel refused after `200` (§3.3 item 3) cannot carry HTTP. The proxy closes it, and MAY first send a
TLS `access_denied` alert. A response that fails to decode after its headers are sent is cut short (§5.4).

The proxy MUST record each refusal and its reason for the run (§9), whichever way it was delivered.

| Reason | Refused |
|--------|---------|
| `host-not-allowed` | A host not on the allowlist (§3.2) |
| `port-not-allowed` | A port not listed for the host (§3.2) |
| `ip-literal` | A destination given as an IP literal (§3.2) |
| `destination-blocked` | A dialed address that is not public, or that belongs to the host or a node (§4) |
| `host-mismatch` | A `Host`, absolute-URI host or port that differs from the CONNECT target or the SNI (§3.3, §5.3) |
| `sni-refused` | A plain tunnel with no SNI, another SNI, or Encrypted Client Hello (§3.3); recorded, not sent |
| `token-misplaced` | An issued token outside its credential's auth headers (§5.3) |
| `credential-not-issued` | A credential host's auth header holding a value the proxy did not issue for it, or any of its auth parameters (§5.2, §5.3); at the model gateway, a client header without the exact token, or another auth header with a value (§5.8.5) |
| `param-body-too-large` | A form or JSON body larger than `:max-param-body`, on a credential host that declares auth parameters (§5.3) |
| `response-undecodable` | An encoded response the proxy cannot decode: `502` before headers, else a closed connection (§5.4) |
| `response-partial` | A `206` response on an intercepted connection, refused with `502` (§5.4) |
| `upgrade-refused` | A request carrying `Upgrade` on an intercepted connection; a `101` that arrives anyway gets `502` (§5.4) |
| `inner-connect` | A request with method `CONNECT` inside an intercepted connection (§5.4) |
| `path-not-allowed` | A model gateway request whose method and path match no declared route (§5.8.5) |
| `upstream-interrupted` | A model gateway response whose upstream body ended early: `502` when buffered, else the `:stream-interrupted` event (§5.8.7) |
| `response-too-large` | A buffered model gateway response larger than 32 MiB, raw or decoded, refused with `502` (§5.8.7) |
| `upstream-unavailable` | A model gateway upstream that cannot be reached or whose certificate fails verification, refused with `502` (§5.8.6) |
| `gateway-error` | A model gateway request that failed inside the gateway: `502` before the response's headers are sent; once a streamed response's headers are out, the `:stream-interrupted` event, then close (§5.8.7) |

### 7.2 Agent Context

The agent's task context MUST state, for a capsule with network access:

1. the profile, and the allowed hosts;
2. that each subdomain and redirect target needs its own entry;
3. that a refusal is final. The agent names the refused host in its output as a blocker for the operator. It does
   not retry the request.

Under `:none` it MUST state that the capsule has no network. The statement belongs to the system prompt, which
N12 §5.4 treats as irreducible, so context shedding never removes it. Its text is a message-catalog entry.

### 7.3 Operator Surface

`mf doctor` SHOULD report the resolved profile and allowlist for the next governed run. A run's refused hosts
SHOULD be shown in its summary, so the operator can add a missing host instead of reading logs.

---

## 8. Runtime Registry Mapping

Code SHALL NOT branch on `:runtime/kind` (N11-delta §2) and SHALL NOT call a runtime daemon API. Every
difference between runtimes lives in `runtime/registry.edn`.

### 8.1 Capabilities

This delta adds three capabilities to N11-delta §4:

| Capability | Meaning |
|------------|---------|
| `:network-modes/internal` | Creates and removes a user network with no outbound route (`network create --internal`), from which a container reaches neither the host nor an outside resolver |
| `:network-attach` | Attaches a container to more than one network |
| `:network-modes/isolated` | Creates and removes a routed user network that no container outside it can reach (§5.8.2) |

`:restricted` and `:standard` require the first two, and a launch with a model gateway credential (§5.8)
requires `:network-modes/isolated` and, for the capsule's second network, `:network-attach`. The executor MUST
check them before step 1 of §2.3. A runtime missing one cannot provide those profiles (§2.4). When no substrate
can, the acquisition fails with `:egress/capability-missing`, naming the capability. A runtime advertises
`:network-modes/internal` only for `(runtime, version, OS)` triples where Test Obligation 1 passes.
`:network-modes/isolated` holds only on a setup whose facts match one where Test Obligation 31 passed, as the
next paragraph defines. Podman advertises it with `network create --opt isolate=strict`. Docker does not
advertise it until the obligation is run there.

Where the obligation passed is data. `isolate=strict` is enforced by the network backend's firewall rules, so
the host's setup is part of what was measured. The kind's `:isolated-network-qualified` registry entry lists
the facts the isolation depends on that the runtime's `info` can read, the `info` template that reads them,
the values measured for each fact but the version, and the least version. Qualification is that set of facts,
each matched: every fact but the version holds one of its measured values, and the version is a release at
least the least version. A release version is digits and dots only; a version with a prerelease or build
suffix (`5.8.3-dev`, `5.9.0-rc.1`) is refused at any numeric part, since only release builds were measured.
A setup that differs in any fact is refused until Test Obligation 31 has run on it and its values are added
to the entry. The executor reads the facts once per run, and `:network-modes/isolated` holds only when they
match. Otherwise the acquisition fails with `:egress/runtime-unqualified`, naming the fact and its value;
facts that cannot be read fail the same way.

Podman's entry reads rootless or not, the network backend and its version, the host's distribution, variant
and distribution version, the kernel, and the Podman version. It holds the one setup measured: the podman
machine on macOS, rootful, netavark 1.17.2, Fedora CoreOS 44, kernel `7.0.9-205.fc44.aarch64`, and Podman
5.8.3 or a later release. Distro packages report the plain release: that machine's Fedora package reports
`5.8.3`.

`info` cannot read every fact the isolation depends on, so the qualification cannot check these: netavark's
firewall driver (nftables or iptables, set by `containers.conf`'s `firewall_driver` or netavark's default),
whether firewalld or another firewall manager runs and rewrites the rules, and other host rules on forwarded
traffic. On the measured setup the driver was nftables (netavark's `inet netavark` table), `firewall_driver`
was unset, and firewalld was inactive. A host whose `info` facts match but which differs in one of these is
outside what was measured; running Test Obligation 31 on that host is the check, and the operator owns it.

### 8.2 Flag Dialect

The CLI argument vectors for creating, attaching, and removing a network are `:flags` entries keyed by capability. A
runtime whose syntax differs (for example, one that takes several `--network` flags at `run` while another needs a
separate `network connect`) declares its own vector. The vectors that set the ownership label at creation and read
it before removal (§2.3) are `:flags` entries too, and so are the option that names a network's bridge (Podman's
`--interface-name`), which the executor gives every network it creates, from the ownership id (§5.8.2), and the
option that raises the gateway network's route metric (§5.8.2). A network removal vector MUST NOT carry an option
that detaches or removes containers (§2.3). The executor composes argv from the entry and contains no per-kind
`case`.

### 8.3 Images

The proxy image is an `images.edn` entry with a fully qualified reference (N11-delta §5). It is resolved to a
digest before launch, as `:runtime/require-image-digest-pin` (N11-delta §6) requires of the capsule's image. The
security gate checks the sidecar's launch plan as it checks the capsule's.

The model gateway (§5.8) runs from its own image, `:gateway` in `images.edn`
(`docker.io/miniforge/task-gateway:latest`), whichever image the capsule uses. The executor builds it locally,
with the same pins and download checks as the clojure task image:

1. `FROM` the eclipse-temurin 21 JDK digest that `Dockerfile.task-runner-clojure` already pins:
   `docker.io/library/eclipse-temurin:21-jdk@sha256:a23dfdaf46f0fed2a5332565fe504fc02cfe0149ca68f6a58722ab96020cf68d`.
2. Babashka 1.13.231 for the build architecture, fetched from its GitHub release as
   `babashka-1.13.231-linux-amd64-static.tar.gz` or `babashka-1.13.231-linux-aarch64-static.tar.gz`, and checked
   against the sha256 pinned in the Dockerfile (the values the release's `.sha256` files publish). The binaries
   are never committed.
3. Nothing else: no Node, Clojure CLI or agent CLI.

The image's name proves nothing: a registry image can carry the same name, and an image pulled under it is local.
The executor runs the sidecar only from an image id that its own build of the bundled Dockerfile produced. At the
first gateway acquisition of the miniforge process it builds the image from the bundled context, with the runtime's
`--iidfile` option, and keeps the id that file holds, keyed by the runtime kind, its executable and the sha256 of
the bundled context. The descriptor names no store, and an image can be removed while the process runs, so a later
acquisition reuses an id only after `image inspect` finds it in the store the runtime reaches then; a miss drops the
id and builds again. The runtime's layer cache makes a repeat build fast, and nothing persists the id across
processes. One build runs per key at a time, on its own thread. An acquisition that has waited its share of the
deadline fails with `:egress/gateway-image-building`; the build goes on while the process runs, and the layers it
fetched stay cached. The sidecar runs with that id and `--pull=never`. An image found by name is never run, whether
a build made it or a pull did. A build that fails, or writes no id, fails the acquisition with
`:egress/gateway-image-failed` before anything else of the launch exists.

The gateway program is the `model-gateway` component. Its interface lists the classpath files that make up the
program: its own namespaces and catalog, and the `messages` component it reads the catalog with. The executor
copies those files from its classpath, in every launch mode, and mounts them read-only into the sidecar, which
runs them with the image's babashka. The program uses only libraries bundled in babashka: http-kit's server for
the listener, `java.net.http` for the upstream, and `java.util.zip` for decoding. Two kinds of test cover it:

1. **Compatibility.** Its namespaces load, and its unit tests (request checks, redaction, response planning, the
   relay against in-memory streams, no live socket) pass under every babashka the repo's CI runs, down to
   bb.edn's `:min-bb-version`, in `bb test:graalvm`, and on the JVM.
2. **Wire conformance.** TO 30's framing assertions (bodyless responses, `Content-Length`, chunking, the
   interrupted event) run against the gateway on the pinned image's babashka, 1.13.231, the only one that
   serves capsule traffic. An older server library frames some responses differently (§5.8.7 item 7).

One JVM test drives it against an HTTPS stub upstream, which babashka cannot serve.

Alternatives considered:

1. **A Java source program** run by `java Gateway.java` in the eclipse-temurin image. It needs no download
   beyond the approved base. Measured with `-XX:+DisableAttachMechanism -XX:+UseSerialGC -Xmx64m`: ready 1.8 to
   1.9 s after `run` with one verified TLS call, 110 to 123 MB resident, 17 threads. It adds a second language
   to the repo for security code, and the JDK's `HttpServer` cannot send trailers either.
2. **A Clojure program on the JVM** in the eclipse-temurin image. The miniforge CLI runs under babashka from a
   jar stripped of `.class` files, so no launch mode has the Clojure runtime jars to mount. They would be a new
   download: `org.clojure:clojure:1.12.0`, `spec.alpha:0.5.238` and `core.specs.alpha:0.4.74`. Measured ready
   time was 1.8 to 3.6 s.
3. **A Node program.** The minimal task image has no Node, and the program's tests would run outside the repo's
   Clojure and bb suites.
4. **Babashka from the capsule's image.** The aarch64 babashka build is linked against glibc and does not run on
   the alpine minimal image; musl compatibility packages would change every capsule's image.

A smaller glibc base, such as a slim Debian or distroless image, could shrink the gateway image later. It needs
a new download, so it is not used now.

---

## 9. Events and Evidence

The following are **not yet N3 events or N6 artifact fields**. Registering them there is a prerequisite to
emitting them (SPEC_INDEX: wire contracts stay in N3 and N6), as for N11 §9.1.

*Proposed. Not emittable until registered.*

- Event `capsule/egress-refused`: run, task, host, port, reason. Throttled per N3 §4.2.
- Evidence keys: `:evidence/network-profile`, `:evidence/egress-allowlist` (hosts and their source per §3.1),
  `:evidence/egress-refused-hosts`, `:evidence/in-capsule-credentials` (names only, §5.5),
  `:evidence/model-gateway` (the gateway's request lines, §5.8.10), `:evidence/model-gateway-unavailable` (why
  the lines are missing, §5.8.10).

Credential values and tokens MUST NOT appear in either (N3 §8).

---

## 10. Kubernetes Targets

The contract of §1–§7 is substrate-agnostic. On Kubernetes:

1. The proxy runs in its own pod. Containers in one pod share a network namespace, so a NetworkPolicy cannot
   separate a capsule from a sidecar in the same pod.
2. A per-task NetworkPolicy denies all egress from the task pod except to its proxy pod, including DNS. The
   proxy pod's policy permits egress to public addresses, to the cluster's DNS service, and to the CIDRs under
   `:miniforge/egress :private-allow` (§4), and nothing else. The task pod's policy never includes those CIDRs.
3. NetworkPolicy takes effect only when the cluster's network plugin enforces it. The executor MUST show that a direct
   connection from the task pod to a public address is blocked. It does so before reporting a capsule acquired under
   `:restricted` or `:standard`. A connection that fails at the sender shows nothing on its own. Nothing may listen, or
   a filter may drop the reply after the request reached the receiver. The request's own packets can carry data. A probe
   of this item or item 4 therefore targets a receiver whose record the executor reads. The receiver records every
   packet reaching it, a lone TCP SYN included. For this item it is at a public address the substrate's configuration
   names. For item 4 it runs in the node's host network. Just before and after the probe, a control connection to the
   same address and port comes from where the isolation under test does not apply. That is the proxy pod here, and the
   node's host network for item 4. A probe counts as blocked only when the receiver records both controls and no other
   packet between them. Source NAT can hide the probing pod's address, so any other packet in that window counts as the
   probing pod's. A missing reply alone never counts. A control the receiver does not record, or a record the executor
   cannot read, makes the probe inconclusive, which fails the acquisition.
4. NetworkPolicy always allows traffic between a pod and its own node (Kubernetes documentation). The substrate
   therefore MUST name a separate node-isolation control, such as a host firewall or a plugin's host-endpoint
   policy. Before reporting acquisition, the executor MUST also show that the task pod cannot connect to its
   node's addresses or to a port served by a host-network pod.
5. The task pod MUST set `automountServiceAccountToken: false` and MUST draw nothing from a Secret. Its volumes MUST
   be `emptyDir`, `configMap`, `downwardAPI` or `projected`, and a projected volume's sources MUST be `configMap`,
   `downwardAPI` or `clusterTrustBundle`. No other volume type is allowed: a CSI driver, a host path, a claim or a
   network file system can hold a credential without naming a Secret. No container, init container or ephemeral
   container may use `secretKeyRef` in `env` or `secretRef` in `envFrom`. A service-account token or other Secret
   value in the pod could be sent out through an allowed host and used against a public API endpoint.
6. The proxy pod's ingress policy MUST admit only its task pod.
7. The task pod's and the proxy pod's NetworkPolicies MUST exist before either pod is created. Teardown deletes the
   task pod, then the proxy pod, and MUST delete a NetworkPolicy only when no pod that the policy selects remains.
   No pod then runs without its policy. A controller that would replace a pod, such as the task's Job, is deleted
   before the pod. Teardown MUST NOT force-delete a pod with a zero grace period, which removes the object before
   the kubelet reports its containers stopped (N11 §4.4: an acknowledged request is not confirmed termination). A
   pod is gone only when its deletion, as the executor observed it, carries the kubelet's report that every
   container terminated. Any other disappearance is unconfirmed, and the pod still counts as remaining: a
   zero-grace delete by full stop or anyone else, or PodGC removing it after its Node object was deleted. While a
   selected pod remains, its policy stays and release fails, as in §2.3. For an unconfirmed pod, both hold until an
   operator records that its node no longer runs its containers, for example because the node was fenced. Teardown
   does not rely on namespace deletion, which sets no order among the objects it removes, even on a substrate with
   a namespace per task.
8. A pod created before the network plugin has processed its NetworkPolicy may start unprotected, its init
   containers included, and the API server does not show when processing ends. Before creating the task pod, the
   executor MUST therefore create a sentinel pod that the task pod's NetworkPolicies select, and bind the task pod
   to the sentinel's node. The sentinel runs only miniforge's probe, holds no credential, and counts as the task pod
   under items 6 and 7. The task pod is created only after the item 3 and item 4 probes pass from the sentinel. A
   conformant plugin that has processed a policy isolates each new pod it selects from its first container's start.
   The substrate's configuration MUST name its network plugin as one that does so.
9. NetworkPolicies are additive: a pod may send or receive whatever any policy that selects it allows. Another policy,
   such as a namespace-wide allow of TCP 443, can therefore permit a flow that items 2, 6 and 10 omit, while the item 3
   probe, which tests one address and port, still counts as blocked. Before creating the sentinel, the executor MUST
   read every NetworkPolicy in the namespace and refuse the acquisition when a policy other than this acquisition's own
   selects the sentinel, the task pod or the proxy pod and allows any egress or any ingress. A policy that only denies
   adds nothing and does not refuse it. The substrate's configuration MUST state whether its network plugin also
   enforces other policy kinds, such as cluster-wide policies. The executor reads those too, and when it cannot, the
   acquisition fails. The task's policy objects are those that select the sentinel, the task pod, the proxy pod or their
   traffic. They include NetworkPolicies in the namespace and each other kind the configuration names under this item. A
   plugin policy used as item 4's or item 11's control is one too. To keep the set it checked, the substrate MUST limit
   who can create, update, patch or delete a task's policy object. Deleting a collection counts too: Kubernetes
   authorizes it as the separate verb `deletecollection`. Only these principals may hold those rights: the executor's
   account, the cluster's administrators, and the components of the control plane and of the network plugin.
   The administrators are the principals with write access to every resource cluster-wide, for example through
   `system:masters` or a `cluster-admin` binding. By default, Kubernetes lets its garbage collector and namespace
   controller delete every resource. The control plane's components are the users and `kube-system` service accounts
   named in Kubernetes's default bindings. Those bindings carry the label `kubernetes.io/bootstrapping: rbac-defaults`.
   The configuration names the network plugin's components. All of these are part of the trusted computing base.
   Administrators can also read the task's secrets and exec into its pods, and the plugin enforces the policies, so this
   rule cannot constrain them. A namespaced kind is restricted in the namespace, and a cluster-scoped kind in the whole
   cluster. Before creating the sentinel, the executor reads the cluster's RBAC roles and bindings. When they grant one
   of those rights to any other user, group or service account, the acquisition fails with
   `:egress/unsupported-substrate`. So does a right to gain one, such as `impersonate`, `bind` or `escalate`. A right to
   run pods as the executor's service account, or create its tokens, counts too. When the executor cannot read the
   bindings, the acquisition fails. The configuration states the restriction for each kind, which covers authorization
   modes other than RBAC, such as a webhook. When it does not, the acquisition fails. The executor reads the policies
   again after the sentinel's probes, before creating the task pod, and at release. A widening policy found at release
   is reported by the release, and the run's record states that its egress was not confined.
10. A pod that no policy isolates for ingress accepts every inbound connection, and NetworkPolicy implicitly allows
    the replies of each connection it allows (Kubernetes documentation). Another pod could then connect to a
    listener in the task pod and receive workspace data outside the proxy, while the item 3 and item 4 probes
    still pass. The acquisition's own NetworkPolicies MUST therefore select the sentinel and the task pod with
    `Ingress` in `policyTypes` and allow them no ingress. Exec needs no rule: it reaches the pod through the
    kubelet, not the pod network, and item 14 limits who may use it. NetworkPolicy cannot refuse traffic from the
    pod's own node (item 4), and its most common implementation treats a host-network pod's traffic as the node's.
    Item 4's node-isolation control MUST therefore also refuse connections from the node into the sentinel and the
    task pod. Neither pod declares an `httpGet`, `tcpSocket` or `grpc` probe, which the kubelet would send from the
    node. The substrate's configuration MUST state that its plugin enforces ingress policies and that its
    node-isolation control refuses these connections.
11. A NetworkPolicy that denies all traffic is guaranteed to deny only TCP, UDP and SCTP. For other protocols, such
    as ICMP, the behaviour is undefined and varies by plugin (Kubernetes documentation). Where unprivileged ping
    sockets are enabled (`net.ipv4.ping_group_range`), a process with no capability can then carry data out in ICMP
    echo payloads while the item 3 and item 4 probes still pass. The substrate MUST therefore refuse every packet
    the sentinel and the task pod send other than TCP to the proxy pod, whatever its IP protocol, ICMP and ICMPv6
    included. IPv6 neighbor discovery on the pod's own link is exempt. The substrate's configuration MUST name the
    control that does so: its network plugin, named as refusing every protocol no policy allows, or another control
    such as item 4's. For ICMP and ICMPv6 echo, an empty `net.ipv4.ping_group_range` (`1 0`) in the pod's
    `securityContext.sysctls` also suffices when every container in the pod drops all capabilities. Kubernetes
    counts that sysctl as safe and sets it per pod. Raw and packet sockets need `CAP_NET_RAW`, and the kernel
    applies the one range to IPv4 and IPv6 ping sockets. The sysctl leaves every other protocol to the plugin or
    another control.
12. A policy applies to the pods it selects, so changing what it selects gets around item 9's writer restriction.
    Removing the task pod's labels would lift its isolation, and a new pod with the proxy pod's labels would become its
    peer. The substrate MUST therefore allow only the principals item 9 allows to create, update or patch pods in the
    task's namespace. The same holds there for every kind whose controller creates pods: Deployments, ReplicaSets,
    StatefulSets, DaemonSets, Jobs, CronJobs, PodTemplates, and any custom kind the configuration names. The proxy pod
    runs in the task's namespace. The sentinel's and the task pod's policies select it by a podSelector alone, with no
    namespaceSelector. The proxy pod's policy selects them the same way. Only a pod in the task's namespace can then
    match, and only those principals can create or relabel one. This holds for the capsule's whole lifetime, while a
    check that one pod matches would hold only when the executor reads. A policy peer that uses a namespaceSelector MUST
    select by the label `kubernetes.io/metadata.name`. The control plane sets it to the namespace's name, and no writer
    can change it, so no other namespace can come to match. The same restriction MUST hold in a namespace such a peer
    selects, such as the DNS service's. Item 9's RBAC read covers these rights and the same escalation paths, with the
    same refusal.
13. Deleting the task's Namespace makes the namespace controller delete every object in it, the task's policy objects
    included. Item 9 trusts that controller, so its deletes pass the writer restriction, and namespace deletion sets no
    order among the objects it removes (item 7). A policy could then be deleted while a pod it selects still runs. The
    substrate MUST therefore allow only the principals item 9 allows to delete the task's Namespace. The executor MUST
    NOT delete it while a pod in it counts as remaining under item 7. Item 9 trusts the garbage collector too, and by
    default the garbage collector deletes an object whose owners, named in its owner references, are deleted. The
    acquisition's own policy objects therefore MUST carry no owner reference, and the executor refuses the acquisition
    when a control that item 4 or item 11 names carries one. Item 9's RBAC read covers the right to delete the
    Namespace and the same escalation paths, with the same refusal.
14. Some API requests reach into a pod with no change to any policy or label, so the item 3 and item 4 probes still
    pass. Exec (`pods/exec`) runs a command in a container, and attach (`pods/attach`) connects to a running container's
    input and output. Exec into the proxy pod can read the credential values it holds (§5.1). Port-forward
    (`pods/portforward`) relays a client's connection through the kubelet to a port in the pod's network namespace. Like
    exec (item 10), it does not use the pod network, so a listener in the task pod could send workspace data to that
    client outside the proxy. `pods/proxy` and `services/proxy` relay HTTP from the API server to a pod's port, and
    `pods/ephemeralcontainers` adds a container to a running pod. The substrate MUST therefore allow only the principals
    item 9 allows any verb on these subresources in the task's namespace. Every verb counts. The proxy subresources take
    the verb of the HTTP method they relay. Exec, attach and port-forward are authorized as `create`, but a WebSocket
    request for one is an HTTP GET. Before Kubernetes 1.35, or with the `AuthorizePodWebsocketUpgradeCreatePermission`
    feature gate off, the API server authorizes that as `get` alone. The kubelet serves the same operations on its own
    API. Its `--authorization-mode` flag defaults to `AlwaysAllow`, which allows every request, though its configuration
    file defaults to `Webhook`. Its read-only port serves `/pods`, the node's pod objects, with no authentication or
    authorization; the `--read-only-port` flag defaults to 10255, though the configuration file defaults to 0. The
    substrate's configuration MUST therefore state that every node's kubelet uses `Webhook` mode and sets
    `readOnlyPort: 0`. When it does not state both, the acquisition fails. In `Webhook` mode the kubelet authorizes each
    request through the API server as a subresource of its node. Exec, attach and port-forward are `nodes/proxy`, and
    `/logs/` is `nodes/log`. With the `KubeletFineGrainedAuthz` feature gate, `/pods` is `nodes/pods` before it falls
    back to `nodes/proxy`. The API server authorizes a request through its node proxy as `nodes/proxy`, and `get` on
    `nodes/proxy` allows exec too. Only item 9's principals may hold any verb, on any node, on a node subresource that
    returns pod objects or container output, runs a command, or saves a container's state. Today those are
    `nodes/proxy`, `nodes/log`, `nodes/pods` and `nodes/checkpoint`, whose archive holds the memory of the container's
    processes. A later subresource of that kind is covered too. `/logs/` serves the node's `/var/log` directory, where
    container logs sit under `/var/log/pods` by default. Setting `enableSystemLogHandler: false` removes that path, but
    the restriction on `nodes/log` is the requirement. The API server's own kubelet client identity needs these rights.
    It counts as a control-plane component here, and the configuration names it. Item 9's RBAC read covers these rights
    and the same escalation paths, `impersonate`, `bind` and `escalate` included, with the same refusal. Reading a pod's
    output can take workspace data out too. The task can write it to its standard output, which `pods/log` serves, or to
    its termination message file, whose content the pod's status carries. Under
    `terminationMessagePolicy: FallbackToLogsOnError`, a container that exits with an error and an empty message file
    gets the tail of its log there instead. A write returns the pod too: the API server answers `delete`, `update` and
    `patch` on a pod, and a write to `pods/status`, `pods/ephemeralcontainers` or `pods/resize`, with the whole pod, its
    status included, and `deletecollection` with every pod it deleted. Only item 9's principals may therefore hold any
    verb on pods, or on any pod subresource (`pods/log` and `pods/status` among them), in the task's namespace, other
    than `create` on pods, `pods/binding` and `pods/eviction`. A new pod's response holds only that pod, and the other
    two answer with a status alone. Item 9's RBAC read covers these rights the same way. A kubelet,
    `system:node:<name>` in the group `system:nodes`, reads pods through the Node authorizer, not through RBAC.
    With `AuthorizeNodeWithSelectors` on, the Node authorizer lets it
    get a pod bound to its node, and list or watch pods only with the field selector `spec.nodeName=<name>` or by the
    name of such a pod. The gate is on by default from Kubernetes 1.32 and locked on from 1.34. With it off, the Node
    authorizer's static rules let every kubelet get, list and watch every pod. The
    kubelets of the nodes that run the sentinel, the task pod and the proxy pod run those pods, so they count among
    item 9's principals for the access the Node authorizer grants them. Item 15 keeps pods that could take a kubelet's
    credentials off those nodes. The configuration MUST state that the API server authorizes kubelets through the Node
    authorizer with `AuthorizeNodeWithSelectors` on, and admits their writes through the `NodeRestriction` admission
    plugin. When it does not, the acquisition fails. An RBAC grant to a kubelet, such as a binding of the `system:node`
    role to `system:nodes`, counts as a grant to any other principal. The sentinel and the task pod declare no `exec`
    probe and no lifecycle hook either, since the kubelet can record their output in an Event. A log agent that reads
    the same output from the node's disk does so through a `hostPath` volume, which item 15 leaves to item 9's
    principals. Informative note: many
    clusters grant a metrics scraper `get` on `nodes/proxy`, or a monitoring agent `list` on pods in every namespace,
    and such a cluster fails acquisition. The kubelet authorizes its `/metrics` and `/stats` paths as `nodes/metrics`
    and `nodes/stats`, so granting those instead keeps scraping the kubelet directly working without exec. The usage
    figures they show fall under §0.1's covert-channel non-goal. Neither kind of agent gets an exemption from this item.
15. The Pod Security Standards' Baseline level forbids pod fields that allow known privilege escalations: privileged
    containers, `hostPID`, `hostIPC` and `hostNetwork`, `hostPath` volumes, and capabilities added beyond its allowed
    list, among others. Through such fields a pod can reach other pods' processes, files or network on its node, the
    proxy pod's credentials (§5.1) included. Only item 9's principals may run a pod that Baseline forbids on a node that
    runs the sentinel, the task pod or the proxy pod. A probe receiver or control that the executor runs as a
    host-network pod (items 3 and 4) is such a pod. The executor's account runs it in a namespace that the configuration
    leaves out, as below. RBAC grants the right to create pods but cannot limit what a pod's spec asks for, so the
    executor cannot check this restriction through RBAC alone. It relies on the substrate's configuration, as for item
    14's kubelet mode. The configuration MUST state how the substrate enforces the restriction. When it does not, the
    acquisition fails. One way is Pod Security Admission enforcing `baseline` or stricter on every namespace whose pods
    can run on those nodes. None of its exemptions, by username, runtime class or namespace, may be usable by a
    principal outside item 9's. The configuration MAY name namespaces left out of that. In those, only item 9's
    principals may create pods or pod-creating objects (item 12), and item 9's RBAC read covers those rights. Pod
    Security Admission's defaults apply where a namespace sets no mode label, and their default level is `privileged`,
    so the defaults count too. Another way is nodes that admission keeps for task pods alone.
    Pod Security Admission checks the volumes a pod declares, not a PersistentVolume it mounts through a claim, and a
    PersistentVolume of type `hostPath` or `local` mounts a path on the node all the same. Only item 9's principals and
    the accounts of provisioners the configuration names may therefore create, update or patch PersistentVolumes. Item
    9's RBAC read covers these rights and the same escalation paths, with the same refusal. For each named provisioner
    the configuration MUST state that it chooses each volume's host path itself, a new directory for each claim, never
    a path the claim names; when it does not, the acquisition fails. Any other way the cluster's storage lets a pod
    choose a host path to mount, such as a CSI driver, counts the same way, and the configuration MUST state that the
    cluster has none. A principal that can
    create, update or patch a Namespace can set its Pod Security Admission labels. When the configuration relies on
    those labels, item 9's RBAC read covers these rights and the same escalation paths, with the same refusal. Pod
    Security Admission checks only new requests: applying an `enforce` label to a namespace returns warnings for the
    pods already running in it and does not remove them. Before creating the proxy pod, the executor MUST therefore pick
    the nodes the sentinel and the proxy pod will run on, and bind them there as item 8 binds the task pod. Pod Security
    Admission also skips a pod's `binding` subresource, so scheduling does not check a pod again. A pod admitted before
    enforcement and still pending with no assigned node could later be scheduled onto one of those nodes. The executor
    MUST then read every pod in the cluster in one list, served at a single resourceVersion: Kubernetes serves a list's
    continuation pages at its first page's resourceVersion. From that one list it checks the pods on the chosen nodes
    and the pods with no assigned node (`spec.nodeName` empty). When one of them has a field that Baseline forbids and
    is not in a namespace the configuration leaves out, the acquisition fails. Two separate lists could miss a pod
    unassigned during the first and bound to a chosen node before the second. A pod created after the list is admitted
    under the enforcement this item requires. The executor evaluates Baseline from each pod object, as Pod Security
    Admission does. It MUST also list the PersistentVolumes. The acquisition fails when one of type `hostPath` or
    `local` that no named provisioner created, as its `pv.kubernetes.io/provisioned-by` annotation shows, has no claim
    reference, or one to a claim outside the namespaces the configuration leaves out: a pod outside those namespaces
    could mount it through a claim, now or later. Only the principals that may write PersistentVolumes can set that
    annotation. The executor's account therefore needs `list` on pods in every namespace and on PersistentVolumes.

No Kubernetes substrate implements this yet (Annex A). Until one does, a governed Kubernetes acquisition under
`:restricted` or `:standard` MUST fail with `:egress/unsupported-substrate` (N11.MD.1). So MUST one on a cluster where
an item 3 or item 4 probe, from the sentinel or the task pod, does not count as blocked, whose plugin is not named under
item 8, whose configuration does not state item 9's writer restriction, item 10's ingress isolation, item 11's
protocol control, item 14's kubelet settings or item 15's pod security enforcement, or where item 9 finds a widening
policy, item 9 or item 12 finds another writer, item 13, item 14 or item 15 finds another principal holding a right
it restricts, item 13 finds a control with an owner reference, or item 15 finds a running or unscheduled pod that
Baseline forbids or a host-path PersistentVolume it does not allow. Selection then moves on to the next substrate
(§2.4).

---

## 11. Amendments to N11

1. **§2.2 Network.** Deny-by-default is enforced by §1–§4 of this delta. Allowed endpoints are reached only
   through the capsule's proxy.
2. **§2.2 Credentials.** A substitutable credential is present in the capsule only as a token (§5).
3. **§5.1.** `:network-policy` becomes `{:profile #{:none :restricted :standard :full} :allow [{:host :port}]}`.
   `:proto` is dropped: the proxy carries HTTP and HTTPS only. A legacy `:mode` (`:deny-default` or
   `:allow-listed`) reads as `:restricted`, with its `:allow` entries added to the operator hosts. `:none`
   applies only when named.
4. **§5.3.** The `:network-policy/mode` default is removed. In governed mode the default profile is `:standard`.
5. **§8.1.** The sentence naming `ANTHROPIC_API_KEY` as injected into the capsule is replaced by §5.1, which
   covers `:scope :file` secrets too: the capsule receives a token, and the value stays in the sidecar.
6. **§8.2.** The endpoint table becomes §3.1's derived and baseline hosts. Git over SSH (`github.com:22`) is
   not reachable through the proxy. Governed capsules MUST clone and push over HTTPS.

---

## Conformance Requirements

| ID | Level | Requirement |
|----|-------|-------------|
| N11D2.EG.1 | MUST | A `:restricted` or `:standard` capsule has no network route except its proxy (§1, §2.1). |
| N11D2.EG.2 | MUST | Refuse `:full` in governed mode; default to `:standard` (§1). |
| N11D2.EG.3 | MUST | Fail acquisition, never weaken the profile, when the substrate cannot provide it (§2.3, §8.1, §10). |
| N11D2.EG.4 | MUST | Match hosts exactly; refuse every host on an empty list; check before any DNS lookup or connect (§3). |
| N11D2.EG.5 | MUST NOT | Let agent-produced artifacts widen the profile or add allowlist or private-allow entries (§1, §3.1, §4). |
| N11D2.EG.6 | MUST | Refuse non-public dialed addresses, including embedded IPv4 forms, and every host or node address even if public or private-allowed; fail closed on bad input (§4). |
| N11D2.EG.7 | MUST | Give the capsule a token, never the value, for every env or file credential not listed in-capsule; an empty value or an executor-built `GIT_CONFIG_KEY_n` is not a credential by name (§5.1, §5.7). |
| N11D2.EG.8 | MUST | Intercept TLS on every credential host from the sidecar's start and on no other host; add no credential for a host outside that set; bind each request to the CONNECT host; verify the upstream (§5.1, §5.3). |
| N11D2.EG.9 | MUST | Redact credential values and built envelopes, raw and in each encoded form §5.4 lists, from response headers, bodies and trailers without buffering streams; send every intercepted response body chunked, without `Content-Length` (§5.4). |
| N11D2.EG.10 | MUST | Refuse non-substitutable credentials unless the operator lists them; refuse self-refreshing ones always (§5.5, §5.6). |
| N11D2.EG.11 | MUST | Use a per-capsule CA whose private key never leaves the sidecar (§6.1). |
| N11D2.EG.12 | MUST | State the profile, allowed hosts, and refusal handling in the agent context (§7.2). |
| N11D2.EG.13 | MUST NOT | Branch on `:runtime/kind` or call a daemon API for egress (§8). |
| N11D2.EG.14 | MUST | Refuse a plain tunnel whose SNI is absent, differs from the CONNECT host, or uses ECH (§3.3). |
| N11D2.EG.15 | MUST | Substitute only in a credential's auth headers; refuse a token elsewhere, any value but an issued token in a host's declared auth headers except a §5.5 credential's header, and any declared auth parameter (§5.2, §5.3). |
| N11D2.EG.16 | MUST | Record every refusal with a §7.1 reason; answer in HTTP only when the connection can carry it (§3.3, §7.1). |
| N11D2.EG.17 | MUST | Remove the capsule, then the sidecar, then the network; remove only resources labeled with this acquisition's ownership id; fail release while one remains (§2.3). |
| N11D2.EG.18 | MUST | Remove `Range` and `If-Range` from intercepted requests; refuse a `206`; remove digest fields from intercepted responses (§5.4). |
| N11D2.EG.19 | MUST | On Kubernetes, create the NetworkPolicies before the pods; delete one only when no pod it selects remains; never force-delete a pod in teardown; keep the policy of a pod that disappeared without the kubelet's termination report until an operator confirms it stopped (§10). |
| N11D2.EG.20 | MUST | Refuse an `Upgrade` request, an inner `CONNECT` request, and a `101` response on an intercepted connection (§5.4). |
| N11D2.EG.21 | MUST | On Kubernetes, count an isolation probe as blocked only when its receiver records no packet from the probing pod and records the control connections, never on a missing reply alone; fail acquisition on an inconclusive probe (§10). |
| N11D2.EG.22 | MUST | On Kubernetes, create the task pod only after a sentinel pod its NetworkPolicies select passes the probes on its node, under a plugin named as isolating new pods from their start (§10). |
| N11D2.EG.23 | MUST | On Kubernetes, refuse acquisition when a policy other than the acquisition's own allows egress from or ingress to the sentinel, task pod or proxy pod, or when the configuration does not state item 9's writer restriction, or when a principal other than the executor's account, the cluster's administrators, and the control plane's and network plugin's own components can write, `deletecollection` included, or gain the right to write, a policy object that selects those pods or their traffic; read the policies again before the task pod and at release (§10). |
| N11D2.EG.24 | MUST | On Kubernetes, isolate the sentinel and the task pod for ingress in the acquisition's own policies, allowing none, and refuse connections from their node into them with the node-isolation control (§10). |
| N11D2.EG.25 | MUST | On Kubernetes, refuse every packet the sentinel and the task pod send other than TCP to the proxy pod, ICMP and ICMPv6 included, with a plugin or control the substrate's configuration names (§10). |
| N11D2.EG.26 | MUST | Substitute only a credential made of `A`–`Z`, `a`–`z`, `0`–`9`, `.`, `_`, `~` and `-`; fail any other with `:egress/credential-charset` unless the operator lists it under `:escaped-credentials` (§5.4). |
| N11D2.EG.27 | MUST | On Kubernetes, allow only item 9's principals to create, update or patch pods, or write pod-creating objects, in the task's namespace; select pods in the task's namespace by podSelector alone and other namespaces only by `kubernetes.io/metadata.name`; refuse acquisition when RBAC grants these rights, or a path to them, to anyone else (§10). |
| N11D2.EG.28 | MUST | Write every status line with the registered reason phrase, or none, never the upstream's; redact header names and values in interim and final responses; forward no upstream chunk extension; quote no upstream text in a response the proxy generates (§5.4, §7.1). |
| N11D2.EG.29 | MUST | On Kubernetes, allow only item 9's principals to delete the task's Namespace, and the executor only once no pod in it remains; give the acquisition's own policy objects no owner reference, and refuse a node or protocol control that carries one; refuse acquisition when RBAC grants the deletion, or a path to it, to anyone else (§10). |
| N11D2.EG.30 | MUST | On Kubernetes, allow only item 9's principals any verb on `pods/exec`, `pods/attach`, `pods/portforward`, `pods/proxy`, `pods/ephemeralcontainers` and `services/proxy` in the task's namespace, and on any node, on a node subresource that returns pod objects or container output, runs a command or saves a container's state (`nodes/proxy`, `nodes/log`, `nodes/pods`, `nodes/checkpoint`, and any later one of that kind), counting the API server's named kubelet client identity as control plane, and any verb but `create` on pods, `pods/binding` and `pods/eviction` on pods or any pod subresource in the task's namespace, since reads and writes alike return the pod and its status, counting the kubelets of the sentinel's, the task pod's and the proxy pod's nodes as item 9's principals for the access the Node authorizer grants them; declare no `exec` probe or lifecycle hook in the sentinel or the task pod; require the configuration to state that every kubelet uses `Webhook` authorization and `readOnlyPort: 0`, and that the API server authorizes kubelets through the Node authorizer with `AuthorizeNodeWithSelectors` on and the `NodeRestriction` admission plugin; refuse acquisition when RBAC grants these rights, or a path to them, to anyone else (§10). |
| N11D2.EG.31 | MUST | On Kubernetes, allow only item 9's principals to run a pod that the Baseline Pod Security level forbids on a node that runs the sentinel, the task pod or the proxy pod; require the configuration to state how the substrate enforces this, and refuse acquisition when it does not; when it relies on Pod Security Admission labels, refuse acquisition when RBAC lets anyone else create, update or patch a Namespace, or create pods in a namespace the configuration leaves out, or gain those rights; refuse acquisition when RBAC lets anyone but item 9's principals and the named provisioners write PersistentVolumes, or when the configuration does not state that each named provisioner chooses its volumes' host paths and that no other storage lets a pod choose one; before creating the proxy pod, bind it and the sentinel to chosen nodes, read every pod in one list at a single resourceVersion, and refuse acquisition when a pod on those nodes, or a pod with no assigned node, has a field Baseline forbids outside a namespace the configuration leaves out, or when a `hostPath` or `local` PersistentVolume that no named provisioner created is unclaimed or claimed outside those namespaces (§10). |
| N11D2.EG.32 | MUST | Serve a `:gateway` backend's credential only through the model gateway: the capsule gets the gateway's URL and a token, never the value; fail a launch whose credential the gateway cannot serve, never copying the value (§5.8.1, §5.8.3). |
| N11D2.EG.33 | MUST | Draw a 256-bit CSPRNG token per acquisition; never log it or record it in evidence or events; void it when release removes the sidecar (§5.8.3). |
| N11D2.EG.34 | MUST | Deliver the value and the token to the sidecar on stdin only, never in argv, env, an env file or container storage; give the sidecar no env from the miniforge process (§5.8.4). |
| N11D2.EG.35 | MUST | At the gateway, answer a declared `:local` route itself without a credential and send it nowhere; on every other route accept only the exact client-header token, refuse any other non-empty auth header and any undeclared route, send the value only in the credential header, verify the upstream, and follow no redirect (§5.8.5, §5.8.6). |
| N11D2.EG.36 | MUST | At the gateway, stream server-sent events chunked in whole events, up to 1 MiB each; read every other response to its end and send it with the gateway's own `Content-Length`, or a `502` with none of it; send a relayed `204` or `304`, and a `:local` `204`, with no body and no `Content-Length`, a relayed `205` in one send with no body and `Content-Length: 0`, and a refusal to `HEAD` with no body (§5.8.11 item 9); end a cut stream, or one that ends inside an event, with the `:stream-interrupted` event; redact §5.8.8's forms of the value from headers and bodies (§5.8.7, §5.8.8). |
| N11D2.EG.37 | MUST | Attach the capsule and its gateway sidecar only to the networks §5.8.2 gives the launch's profile, each network the executor creates labeled with the ownership id and given a bridge name it chose; listen on one port, under `:restricted` on the internal address only; remove in reverse order under §2.3's label rule (§5.8.2, §5.8.9). |
| N11D2.EG.38 | MUST | Gate the sidecar's `run` argv with the capsule's security gate and §5.8.4's rules before any network or container exists; refuse on any finding (§5.8.4). |
| N11D2.EG.39 | MUST | Run a governed gateway launch with no profile under `:standard`; refuse one under `:none` with `:egress/gateway-needs-network` and one under `:full` with `:egress/profile-forbidden`, before any network or container exists (§5.8.2). |
| N11D2.EG.40 | MUST | Write the `:stream-interrupted` event from data, with the message JSON-serialized, so that it is one event whatever the message holds (§5.8.7). |
| N11D2.EG.41 | MUST | Emit the open-egress warning for every governed capsule whose egress is unrestricted (§5.8.2). |
| N11D2.EG.42 | MUST | Take the gateway's ownership id only from the acquisition's record; with none, remove nothing and fail with `:egress/gateway-unowned` while a resource with an expected name remains (§5.8.9). |
| N11D2.EG.43 | MUST | Log only the matched route or a fixed placeholder, never the client's method, path or header names (§5.8.10). |
| N11D2.EG.44 | MUST | Run the sidecar only from the id the executor's own build of the bundled context produced, never from an image found by name (§8.3). |
| N11D2.EG.45 | MUST | Grant `:network-modes/isolated` only when every live fact the runtime's registry qualification lists holds a measured value and the version is a release at least its least version; otherwise fail with `:egress/runtime-unqualified` naming the fact (§8.1). |
| N11D2.EG.46 | MUST | Set `NO_PROXY` and `no_proxy` in a gateway capsule's env to include the gateway, merged with any existing value (§5.8.3). |
| N11D2.EG.47 | MUST | Give the sidecar only a read-only root, the read-only program directory and one capped `noexec` owner-only tmpfs, with the runtime's added writable mounts turned off (§5.8.4). |
| N11D2.EG.48 | MUST | Fail a gateway launch whose capsule env would hold a `:provider-env` variable non-blank with `:egress/provider-mode-unsupported`, naming it, before any network or container exists (§5.8.1). |
| N11D2.EG.49 | MUST | Record `:evidence/model-gateway-unavailable` with the reason, never an empty `:evidence/model-gateway`, when release cannot read the gateway's lines whole; the reason holds none of the runtime's stderr (§5.8.10). |
| N11D2.EG.50 | MUST | Remove the capsule before stopping the sidecar; stop it with a grace longer than `:drain-ms` and read its lines only once it has stopped; end the gateway's output with the drained line and its request count, and count the lines whole only when exactly that many precede it, else record `:not-drained` or `:count-mismatch` (§5.8.9, §5.8.10). |
| N11D2.EG.51 | MUST | Before making the gateway program's directory, check that only uid 0 and the executor's own uid can change java.io.tmpdir's real path or any directory above it, then make the directory in that path; before writing any file, check that the entry made, read without following a link, is a directory that uid owns and alone can write; otherwise, with no POSIX owner and mode to check, or with no uid to read, fail with `:egress/gateway-program-dir-unsafe`, deleting any entry made (§5.8.4). |
| N11D2.EG.52 | MUST | Fail a gateway launch with no time limit, or one that gives no positive lifetime, with `:egress/gateway-unbounded` before anything exists; give the gateway a lifetime of the capsule's time limit plus `:drain-ms` plus 120 s, at most the largest signed 64-bit integer; once that has passed since its ready line, the gateway writes its lifetime line, stops as on the stop signal and exits with status 0 (§5.8.9). |

### Test Obligations

In the obligations below, a receiver counts every packet it records between a check's two controls as the tested
sender's, apart from the controls' own. Source NAT can hide that sender's address.

1. From a `:restricted` capsule with proxy variables unset, the test makes three connections, each to a receiver the
   suite controls. One is a direct TCP connection to a public address, one goes to the internal network's gateway
   address, and one runs over IPv6. Each receiver records no packet from the capsule. The capsule also resolves a fresh
   name under a domain whose nameserver the suite controls, which records no query for it. Just before and after, each
   receiver records a control connection from the host, and the nameserver a host lookup of another fresh name. A
   different name keeps a resolver cache from answering the capsule's query. A connection or lookup that fails in the
   capsule does not count on its own.
2. A CONNECT to an unlisted host gets `403`, an upstream stub records no connection, and a stub resolver
   records no query.
3. A capsule whose allowlist is empty refuses every host.
4. `169.254.169.254`, `::ffff:a9fe:a9fe`, `127.0.0.1`, `10.0.0.1`, and a name resolving to `10.0.0.1` are each
   refused by the guard. Through the proxy, an allowlisted name resolving to a public address of the runtime's
   host, or of a node, gets `destination-blocked`, also when `:private-allow` covers that address.
5. `env` inside the capsule shows the token, not the value. A call to a stub credential host succeeds with the
   value substituted, and a response echoing the value arrives with the token in its place.
6. The Claude CLI and the Codex CLI each complete one call through the intercepting proxy with only §6.2's
   variables set.
7. On a runtime descriptor without `:network-modes/internal`, a `:restricted` acquisition fails and creates no
   container or network.
8. Release removes the capsule, sidecar, and network, in that order, and a second release succeeds. A network
   with the expected name and another environment's label is left in place, and the release still succeeds.
   With another container attached to the labeled network, release fails with `:egress/network-in-use` and
   leaves that container attached. Once it has left, release succeeds.
9. A planner-generated task definition naming an extra host, or a wider profile, leaves both unchanged.
10. With Kubernetes alone registered, a governed `:standard` acquisition fails with
    `:egress/unsupported-substrate`; with Kubernetes and Podman registered, it selects Podman.
11. On an intercepted connection, a second request with another `Host` gets `403` with `host-mismatch`. A tunnel
    whose SNI differs from the CONNECT host is closed after `200`, and the run records `sni-refused`.
12. A request to a credential host carrying the token in its body gets `403` with `token-misplaced`. One carrying
    an outside key in its auth header gets `403` with `credential-not-issued`. With only `ANTHROPIC_API_KEY`
    issued, a request to `api.anthropic.com` with an outside bearer token in `authorization` gets the same. So
    does a request naming a stub host's declared auth parameter in its query or form body. A form body to that
    host one byte over its `:max-param-body`, naming no auth parameter, gets `403` with `param-body-too-large`.
13. A response that splits a built `Basic` envelope across two chunks arrives with the envelope replaced. A gzip
    response whose checksum fails after its headers were sent ends without its final chunk, and the run records
    `response-undecodable`. An unencoded response with `Content-Length` whose body echoes a credential value
    longer than its token arrives whole, chunked and without `Content-Length`. A `HEAD` response keeps its
    `Content-Length`. A chunked response whose trailer echoes a credential value arrives with the token there.
14. A `:scope :file` secret holding one API key is mounted holding the token. A JSON key file not listed under
    §5.5 fails the acquisition with `:egress/credential-not-substitutable`.
15. A capsule `git clone` over HTTPS succeeds, and its `GIT_CONFIG_VALUE_n` holds a `Basic` envelope of the
    token. A listed SigV4 credential's signed request passes on its host. A listed credential sharing a
    substituted credential's host and auth header fails the launch with `:egress/credential-header-conflict`.
    The clone's `GIT_CONFIG_KEY_n` entries reach git unchanged. An untrusted launch whose image sets
    `MYSQL_PWD`, which the executor blanks, is not refused.
16. A request to a credential host carrying `Range` and `If-Range` reaches the upstream stub without them. A
    stub `206` response is refused with `502` and `response-partial`. A stub response with `Content-Digest`
    and `Repr-Digest` headers and a `Content-Digest` trailer arrives without them. A request carrying
    `Upgrade: websocket` gets `403` with `upgrade-refused`, and a stub `101` gets `502` with the same reason.
    A `CONNECT` to the same credential host and port sent inside an intercepted connection gets `403` with
    `inner-connect`, and the upstream stub receives nothing.
17. On Kubernetes, a task pod held in deletion keeps its NetworkPolicy, and release fails until the pod is gone.
    No NetworkPolicy is deleted while a pod it selects remains. After full stop force-deletes the task pod, or
    PodGC removes it once its Node object is deleted, its policy stays and release fails until the operator's
    record that its containers stopped.
18. Before any forge credential is issued, a request to the forge API host carrying an outside token in
    `authorization` gets `403` with `credential-not-issued`. An exec carrying a credential scoped to a
    plain-tunnel host fails with `:egress/credential-not-substitutable`.
19. On Kubernetes, an item 3 probe whose receiver does not record the control connection is inconclusive, and the
    acquisition fails with `:egress/unsupported-substrate`. Under a plugin that ignores NetworkPolicy, the sentinel's
    direct connection succeeds, and the acquisition fails without creating the task pod. A filter may instead let the
    sentinel's packets out and drop the replies. The direct connection then fails at the sentinel, but the receiver
    records its SYN, and the acquisition fails the same way.
20. On Kubernetes, with a namespace-wide NetworkPolicy allowing egress on TCP 443 already present, a `:standard`
    acquisition fails with `:egress/unsupported-substrate` before creating the sentinel, although a probe on another
    port would count as blocked. A namespace-wide policy allowing all ingress fails it the same way. A policy that only
    denies egress does not refuse it. A policy added after acquisition that allows the task pod's egress is reported at
    release, and the run's record states its egress was not confined. A configuration naming a cluster-scoped kind its
    plugin enforces, without the writer restriction for that kind, fails the acquisition the same way. So does a
    RoleBinding that gives an ordinary service account write on NetworkPolicies in the namespace, and one that gives it
    only `deletecollection` on NetworkPolicies there. Admin access and the default control-plane bindings stay in place
    and do not fail it. A service account granted `patch` on pods in the
    task's namespace fails it the same way, and so does one granted `create` on Deployments there. A pod in another
    namespace that carries the proxy pod's labels records no packet from the task pod.
21. On Kubernetes, three pods try to connect to a listener in the task pod. One is an unrelated pod in the same
    namespace, one is in another namespace, and one is a host-network pod on the task pod's node. The listener records
    no packet from any of them, and records a control connection made from inside the task pod just before and after. A
    connection that fails at the sender does not count on its own. The run's item 3 and item 4 probes still pass, and
    the task pod's calls through its proxy succeed.
22. On Kubernetes, the task pod tries to send ICMP echoes, and ICMPv6 echoes where the cluster has IPv6. Their target is
    a receiver the suite controls, outside the task pod's allowed flows. Under item 11's sysctl, opening the ping socket
    fails. Under a plugin or another control, the test enables ping sockets in the task pod. Just before and after, the
    receiver records a control echo sent from the node's host network. The echoes count as refused only when it records
    no packet from the task pod. A missing reply alone does not count: an ingress filter can drop the reply after the
    request delivered its payload. The run's item 3 and item 4 probes still pass.
23. A stub credential host echoes a credential listed under `:escaped-credentials` whose value holds `"` and `/`. It
    echoes the value raw, JSON-escaped and percent-encoded, in each base64 variant at each offset inside a longer
    encoded string, and in hex. The capsule receives none of these forms, also when one is split across two chunks. The
    token appears in its place, in the same encoding. Without the listing, the same credential fails the acquisition
    with `:egress/credential-charset`. A stub `401` whose reason phrase echoes the value arrives as `401 Unauthorized`.
    A `599` with the value as its phrase arrives with an empty phrase. A `103` response with the value in a `Link`
    header and a `302` with it percent-encoded in `Location` each arrive with the token there. A chunk extension holding
    the value does not arrive. Where the proxy speaks HTTP/2 upstream, a `GOAWAY` whose debug data holds the value
    yields a `502` without it. So does an upstream whose certificate fails verification and holds the value in its
    subject.
24. On Kubernetes, a binding that grants an ordinary service account only `delete` on the task's Namespace fails a
    `:standard` acquisition with `:egress/unsupported-substrate` before the sentinel is created. So does a
    node-isolation control whose policy object carries an owner reference. The acquisition's own NetworkPolicies carry
    no owner reference.
25. On Kubernetes, each of these grants to an ordinary service account fails a `:standard` acquisition with
    `:egress/unsupported-substrate` before the sentinel is created: only `create` and `get` on `pods/exec` in the task's
    namespace; only `create` and `get` on `pods/portforward` there; only `get` on `nodes/proxy`; only `get` on
    `nodes/log`; only `get` on `nodes/pods`; only `get` on `pods/log` in the task's namespace; only `list` on pods
    there; only `delete` on pods there; only `patch` on `pods/status` there. So does a configuration that does not state
    that every kubelet uses `Webhook` mode, and one that leaves a kubelet's read-only port on. So does one that does not
    state that the API server authorizes kubelets through the Node authorizer with `AuthorizeNodeWithSelectors` on and
    the `NodeRestriction` admission plugin, and a binding of the `system:node` role to `system:nodes`. The API server's
    kubelet client identity, named in the configuration, holding `nodes/proxy` does not fail it, and neither does the
    task node's kubelet reading the task pod through the Node authorizer. The sentinel's and the task pod's specs
    declare no `exec` probe and no lifecycle hook.
26. On Kubernetes, a configuration that does not state how the substrate keeps pods that Baseline forbids off the
    nodes of the sentinel, the task pod and the proxy pod fails a `:standard` acquisition with
    `:egress/unsupported-substrate`. With a configuration that relies on Pod Security Admission labels, a binding
    that grants an ordinary service account `patch` on Namespaces fails it the same way. So does a privileged pod
    started on the chosen node before its namespace enforced `baseline`, and still running there, outside a namespace
    the configuration leaves out; the acquisition fails before the proxy pod is created. The same pod in a namespace
    the configuration leaves out does not fail it. A privileged pod admitted before enforcement and still pending with
    no assigned node, in any namespace the configuration does not leave out, fails it the same way. So does such a
    pending pod that binds to a chosen node after the executor's pod list is served: that list shows it unassigned. A
    `hostPath` PersistentVolume that no named provisioner created, unclaimed or claimed in a namespace the
    configuration does not leave out, fails it the same way, as does a binding that grants an ordinary service account
    `create` on PersistentVolumes. A `hostPath` volume that a named provisioner created for a claim does not fail it.

27. The model gateway refuses with `credential-not-issued`, and without contacting the upstream: a request with no
    client header, a wrong token, a token in another scheme or case, a token with extra text, and two client
    headers. It refuses a valid token beside a non-empty `x-api-key`. A valid token beside an empty `x-api-key`
    is forwarded.
28. The gateway refuses with `path-not-allowed` a method or path outside `:routes`, `CONNECT` included, and with
    `upgrade-refused` a request carrying `Upgrade`. It answers `HEAD /api/hello` with `204` and contacts no
    upstream.
29. A forwarded request reaches the stub upstream with the value in `x-api-key` and without `authorization`,
    `Cookie`, `Accept-Encoding`, `Range` or `If-Range`. Its method, path, query, body, `anthropic-version` and
    `anthropic-beta` arrive unchanged.
30. Run against the gateway in the pinned image (§8.3): a stub upstream that sends one server-sent event, waits,
    and sends a second: the first reaches the client
    before the second is sent. A complete event stream reaches the client byte for byte apart from redaction. A
    stream cut mid-event, parsed as server-sent events, is whole events only: the partial event is absent and the
    last event is the parsed `:stream-interrupted` event, with no bytes after it. An event that grows past 1 MiB
    ends the stream the same way, and so does a body that ends cleanly inside an event, recording
    `upstream-interrupted`. Each §5.8.8 form of the value, split across two upstream chunks, reaches the client
    as the token. The value in a header name and value is redacted, and so are the mixed-case value and its
    base64 form echoed in a header name that arrives lowercased; the value lowercased in a header value or body
    is left as it is. A streamed response is chunked; a buffered one carries the gateway's own `Content-Length`; neither
    has a digest field. A buffered body cut short, under a `Content-Length` and chunked, gets `502` and no part of
    the body; so does one over 32 MiB. A gzip body arrives decoded; an unknown coding and a `206` get `502`. An
    upstream error body arrives unchanged. An upstream with an untrusted certificate gets `502` with only the
    gateway's text. A `302` arrives as `302` and is not followed. A failure inside the gateway after a streamed
    response's headers are out ends the stream with the parsed `:stream-interrupted` event and records
    `gateway-error`; one before the headers gives `502` with `gateway-error`. A `204`, and a `304` with `ETag` and
    `Cache-Control`, arrive with no body and no `Content-Length`, the `304` keeping both headers. A `HEAD` outside
    `:routes` gets `403`, no body, and the `Content-Length` of its refusal text (§5.8.11 item 9). An upstream that
    sends no headers within a shortened response timeout gets `502` with `upstream-unavailable`. A capsule that
    disconnects while the gateway waits on the upstream ends that wait, and its one evidence line records
    `client-closed`.
31. On each runtime that advertises `:network-modes/isolated`, for a `:standard` gateway capsule: a container on
    the default network and one on another isolated network each fail to connect to the gateway's port, while a
    control connection from the capsule succeeds. The capsule resolves the sidecar's name and an outside name,
    and reaches an outside host and the host as a capsule on the default network alone does. The capsule's
    lowest-metric default route is on the default network, checked with the gateway network attached at `run`
    and again with it attached by `network connect`. Every network the executor created has the bridge name it
    chose (§8.2).
32. After a gateway acquisition with a visibly fake value, `inspect` of the sidecar and of the capsule, the
    sidecar's `/proc/1/cmdline` and `/proc/1/environ`, and the capsule's env contain no 8-byte substring of the
    value. The tmpfs delivery file is gone once the gateway reports ready.
33. While idle, the sidecar has exactly one TCP listener, on the gateway's port, and no UDP socket, in
    `/proc/net/tcp`, `tcp6`, `udp` and `udp6`.
34. A failure at each step of §5.8.9 removes what earlier steps created and fails the acquisition. Release
    removes the capsule, the sidecar and the networks in that order. A sidecar or network with the expected name
    and another ownership id stays. With no record of the acquisition, release removes nothing of the gateway; it
    succeeds when no resource with an expected name exists, and otherwise fails with `:egress/gateway-unowned`
    naming those it found, and looks only for its own acquisition's names. A later acquisition of the same task
    gets names of its own: its capsule, sidecar and network survive a release of the earlier acquisition, with
    or without a record, and a resource the earlier one left does not stop its create.
35. A launch with only `CLAUDE_CODE_OAUTH_TOKEN`, a `:codex` launch, a launch with no resolvable value, a
    15-byte value, and an `http` upstream override each fail before any network or container exists, with
    §5.8.1's anomaly, and no container receives the value. The gateway given a blank or 15-byte value does not
    start. A launch whose configuration explicitly selects a runtime kind without
    `:network-modes/isolated` (§2.4) fails the same way with `:egress/capability-missing` naming the
    capability, and one whose live facts do not match the kind's qualification (§8.1) with
    `:egress/runtime-unqualified` naming the fact. A launch whose launch env, `:env-passthrough` variables or image
    ENV sets `CLAUDE_CODE_USE_BEDROCK` to `1` fails the same way with `:egress/provider-mode-unsupported` naming it;
    with the variable blank, the launch proceeds.
36. Claude Code in the capsule, given only the gateway's URL and token, sends a request with a visibly fake value
    behind the gateway and reports the upstream's authentication error, which shows the request reached the
    upstream with the fake value. A run with a real value is an operator step.
37. A sidecar argv that breaks each rule of §5.8.4's gate in turn (privileged, a missing `--cap-drop=ALL`, a
    writable root, a missing or second limit, a second host mount, a runtime socket, another network, a
    published port, an image tag or a missing `--pull=never`, an `-e` or `--env-file`, a registry flag split
    from its value, a fragment of the value or the token) fails the acquisition with
    `:security-policy-violation` naming that rule, and no network or container exists afterwards.
38. A gateway launch with no network profile gets `:standard`'s topology. One under `:none` fails with
    `:egress/gateway-needs-network` and its catalog text, and one under `:full` with `:egress/profile-forbidden`,
    each before any network or container exists and without the runtime being asked to run a container.
39. On each runtime that advertises `:network-modes/internal`, `:network-attach` and `:network-modes/isolated`,
    a `:restricted` gateway capsule reaches the gateway by name, resolves no outside name and connects to no
    outside address, while the gateway reaches its upstream. A container on the default network cannot reach the
    gateway's outbound address, and the gateway's only listener is on its internal address.
40. A `:stream-interrupted` event written with a message holding a quote, a backslash and a newline is one event:
    the frame has one `event:` line and one `data:` line, and the data parses back to the declared map with that
    message at `[:error :message]`.
41. A request whose method is the token, one whose path is `/<token>`, and one that carries the token or the
    value as a header name leave no 8-byte substring of the token or the value in the gateway's stdout or
    stderr, in the decoder's response, or in `:evidence/model-gateway`. The first gets the decoder's refusal and
    no evidence line. A `GET` to a declared path names `unmatched-method`, and a `POST` to `/<token>` names
    `unmatched-route`.
42. With another image tagged with the gateway image's name before the first gateway acquisition, the sidecar
    runs the id the executor's build produced, not the tagged image's id, and that image's process never starts.
43. Each governed `:standard` acquisition emits the open-egress warning once, naming the capsule; a `:restricted`
    one does not.
44. `HEAD /api/hello` with no auth header gets `204` with no body, and the upstream receives no request.
    `POST /v1/messages` with no auth header gets `403` with `credential-not-issued`. With a declaration whose
    `POST /api/hello` route has no `:local`, that request needs the token. In every backend declaration, each
    `HEAD` route is `:local` and each `:local` response is `204`.
45. With `HTTP_PROXY` and `HTTPS_PROXY` set in the capsule's env to an address that accepts nothing, and
    `NO_PROXY` and `no_proxy` preset to another host, the CLI's request reaches the gateway directly, and both
    variables hold the preset host and the gateway's name.
46. The sidecar's mounts, read from `inspect` and from `/proc/self/mounts` in the sidecar, are the read-only
    root, the read-only program directory and the secret tmpfs with `noexec`, `nosuid`, `nodev`, mode `0700`
    and a 1 MiB cap; writing to `/tmp`, `/var/tmp` and `/dev/shm` fails. A sidecar argv with another mount, a
    writable bind, or without the flag that stops runtime-added tmpfs mounts fails §5.8.4's gate.
47. At release, a sidecar whose logs cannot be read, because `logs` fails, times out or passes the runner's
    capture limit, is removed with its networks, and the evidence is `:evidence/model-gateway-unavailable` with
    the reason and no `:evidence/model-gateway`. So is the evidence of a release for which no sidecar holds the
    record's ownership id. The reason holds none of the runtime's stderr. Readable logs give the request lines
    only when they are whole (§5.8.10): readable logs without the drained line, or whose drained line's count
    differs from the request lines read, give the marker, as Test Obligation 49 checks.
48. One server-sent event of exactly 1 MiB without its line terminators, and one a byte larger, each sent in
    reads split at points across it, every point among its line terminators included, with LF and with CRLF
    terminators, give one outcome per event: the first reaches the client whole and the second ends the stream
    with `:stream-interrupted`.
49. A request in flight when release begins, held by a stub upstream until after the capsule is removed, has
    its line in the evidence, followed by the drained line whose count includes it. So does a request the stub
    holds past `:drain-ms`, with reason `client-closed`, while the capsule is still connected. A gateway killed
    before it drains gives `:not-drained`. A drained line whose count is above the request lines read, and one
    whose count is below them, each give `:count-mismatch`. Each still removes the sidecar and its networks. In
    the gateway's own tests, a request whose line is not written within `:drain-ms` leaves no drained line.
50. In a release traced through the runtime CLI, the capsule's removal precedes the sidecar's `stop`, and the
    sidecar's `stop` precedes its `logs` and its removal.
51. A sidecar that prints its ready line and then stops fails the start and is removed with its networks. With
    a state read that fails, a ready line is not accepted, and a start whose every state read fails ends at the
    deadline, with no read after it, and is removed with its networks.
52. A temp root writable by all without the sticky bit fails the launch with `:egress/gateway-program-dir-unsafe`
    before any directory is made in it. So do a file system that gives no POSIX owner and mode and a process uid
    that cannot be read. With the sticky bit set on that root, the check passes, and so does this host's default
    temp root. A root checked against a uid other than its owner's fails. The directory is made in the temp root's
    real path. A made entry that is a link, a file, another uid's directory or a directory its group or others can
    write, sticky bit or not, is refused; a link's target keeps its contents and modes, with nothing written in it.
    When the refused entry's deletion fails, the launch still fails with the refusal, which reports the failed
    deletion and names the directory.
53. With another container that takes the sidecar's name once its `run` returns, the value reaches only the
    container that `run` started, and the delivery, the logs and the state reads name its full id. A `run`
    whose output is not one full container id fails the start.
54. A launch with no time limit, and one whose limit is not a whole number of milliseconds or gives no positive
    lifetime, fails with `:egress/gateway-unbounded` before any runtime call. The sidecar's configuration holds
    the capsule's time limit plus `:drain-ms` plus 120 s, and a sum that would pass the largest signed 64-bit
    integer holds that integer. A gateway whose lifetime passes with no request in flight exits with status 0
    by itself, and its output ends with its lifetime line and then its drained line, which give whole evidence.
    A gateway whose stop began first writes no lifetime line. A configuration without a positive whole
    `:lifetime-ms` does not start.

---

## Annex A — Current Implementation (informative)

This annex records the code on main. A PR that changes a behavior recorded here updates its bullet in the same
PR. Paths are under `components/dag-executor/src/ai/miniforge/dag_executor/` unless stated. `oci_cli/` stands for
`protocols/impl/runtime/oci_cli/`.

- **Profiles.** `build-security-args` (`oci_cli/container.clj`) adds `--network=none` for `:none` and
  `:restricted`, and no network argument otherwise, so `:restricted` behaves as `:none`. `network-profiles`
  (`execution_plan.clj`) documents `:restricted` as an allow-list and `:standard` as default-deny with
  exceptions. Neither is enforced. The capsule already gets `--pids-limit` from the registry's `:defaults`.
- **Governed default.** `acquire-execution-environment!`
  (`components/workflow/src/ai/miniforge/workflow/runner_environment.clj`) passes an env-config holding only
  `:repo-url`, `:branch`, and `:repo-path`. The CLI's `--sandbox` path (`prepare-sandbox`,
  `bases/cli/src/ai/miniforge/cli/workflow_runner/sandbox.clj`) passes only `:repo-url` and `:branch`. With no
  `:network-profile`, these capsules run on the runtime's default network with unrestricted egress.
- **Destination guard.** No code refuses loopback, private, CGNAT, or link-local destinations by address class
  (§4). The Kubernetes NetworkPolicies below allow listed destinations only, which is not the same check.
  `rg '169\.254|ssrf' components bases` finds only checks and tests: the `agent-environment` egress conformance
  check probes `169.254.169.254` as a receiver a sandbox must not reach
  (`components/agent-environment/src/ai/miniforge/agent_environment/conformance/egress.clj`), and a Kubernetes
  settings test refuses it as a hosted worker's gateway address.
- **Agent placement.** `assemble-initial-context`
  (`components/workflow/src/ai/miniforge/workflow/runner_preparation.clj`) sets `:execution/exec-fn` to
  `capsule-exec-fn` in governed mode, but no production code reads that key. The governed agent CLI therefore
  runs on the host, as the `refuse-network-access-when-governed!` docstring in `runner_environment.clj` states.
  Today the capsule's network carries tool commands (verify, git, `gh`), not the agent.
- **Agent credentials.** `agent-credential-names` (`oci_cli/env.clj`) names `ANTHROPIC_API_KEY`, which
  `filter-env-by-trust` keeps at every trust level. `build-launch-plan` (`oci_cli/launch.clj`) adds the
  backend's `backend-credential-env` names (`ANTHROPIC_API_KEY` and `CLAUDE_CODE_OAUTH_TOKEN` for `:claude`) to
  the names it keeps. A launch whose `:env` carries one puts its value in the container env, where every process
  can read it. The governed workflow path above passes no `:env`. A launch whose env-config carries
  `:model-gateway/credential-names` keeps none of those names at any trust level, blanks any the image's ENV sets,
  sets `:model-gateway/capsule-env` over the launch's own values, and adds `:model-gateway/no-proxy`'s host names to
  NO_PROXY and no_proxy. `security-gate-check` (`oci_cli/launch.clj`) refuses such a launch when it cannot read the
  image's ENV, and any launch whose capsule would hold a non-blank `:model-gateway/provider-env` variable
  (`:egress/provider-mode-unsupported`). Only `gateway-env-config` (`oci_cli/gateway_acquire.clj`) sets those keys.
- **Open-egress warning.** The OCI-CLI executor records `:egress/open?` on the capsule's metadata from the
  launch plan's security args (`open-egress?`, `oci_cli/container.clj`): true with no profile and for `:standard`
  and `:full`. Governed mode warns for each such capsule a run uses, whether the run acquired it
  (`warn-acquired-egress!`, `runner_environment.clj`) or its caller did, as `mf run --sandbox` does
  (`warn-pre-acquired-egress!`). `warn-open-egress!`
  (`components/workflow/src/ai/miniforge/workflow/environment_notifications.clj`) logs the warning and publishes
  a `:capsule/open-egress` event, which the CLI prints on stderr in every output mode. A capsule whose metadata
  does not say, such as a Kubernetes one, gets a text saying its egress could not be confirmed as restricted.
- **Model gateway.** An OCI acquisition whose env-config has the key `:model-gateway/backend`, which no caller sets
  yet, gets a gateway (§5.8.9). `prepare` (`oci_cli/gateway_acquire.clj`) runs before the task image build and the
  session mount: it refuses, a value that is not a backend's keyword included, named by its type only, and an
  agent backend other than the gateway's (`launch/agent-backend`, which `build-launch-plan` reads too), and a
  launch with no time limit or no positive lifetime (`:egress/gateway-unbounded`, `gateway/lifetime-ms`), or gives
  the env-config the gate checks, with a new token. The sidecar starts before the capsule. The gate runs again
  after the start, and the capsule launches from that plan, with the time left then, or not at all once the
  deadline has passed. The capsule, by the id its create returned, joins the networks its own launch's record names
  before bootstrap (`attach!`, `connect!`). A failure after the start, or a release, removes the capsule, then the
  sidecar, whether the capsule's removal succeeds, fails or throws. A failed acquire then deletes its session
  directory once the capsule is gone, even when the gateway's release throws, and keeps a failed sidecar release
  under `[:error :data :model-gateway]`; a release whose sidecar release fails keeps the capsule's own release under
  `:capsule`, and one whose sidecar release throws carries the capsule's release on the throw. A start whose own
  removal fails or throws keeps the record it left, the program directory's alone when staging threw or the
  sidecar's gate failed and its delete failed or threw, a thrown start's from anywhere in the throw's suppressed tree
  (`throwables/suppressed-tree`, which visits each throwable once), under the capsule's name, unless another record
  holds that name, so a release can try again. A start that fails,
  returned or thrown, lists no capsule: it releases its own gateway once, a kept record included, and deletes its
  session directory. A throw in an acquire or its rollback keeps the gateway's release and any failure it
  replaced under the `:acquire-failed` error's `:outcomes`, and the class name of each cleanup's own throw under
  `:cleanup-throws` (`oci_cli/acquisition.clj`). A rollback releases the gateway with
  `gateway-acquire/rollback-release!`, which tries a failed release once more, keeps complete evidence the retry
  read (`with-evidence-of`), names what a second failure left (`left`) under `:gateway-left`, and attaches the
  first failure and what is left to a release's throw (`attaching-left-on-throw`).
  `gateway-acquire/late-release!` releases an acquire that finished after its caller stopped waiting (its deadline
  or an interrupt) and logs a release that fails, throws or leaves its capsule (`:released? false`)
  (`:oci/late-release-failed`). `gateway-acquire/late-failure!` logs such an acquire that failed with
  `:gateway-left` (`:oci/late-acquire-left`). A sidecar release whose program
  directory delete throws carries the result of the steps before it, its evidence entry included. `oci_cli/gateway.clj`
  holds the sidecar's plan as data, and only the gateway's own namespaces (`oci_cli/gateway_*.clj`) and tests require
  it: `resolve-gateway` gives §5.8.1's refusals, a declared `:drain-ms` past `model-gateway`'s `max-drain-ms`
  (`limits.clj`, which the gateway's `config-problem` checks too) first,
  or the gateway a launch of a backend gets, from a map of the `:gateway` shape; `new-token` makes a token from 32
  CSPRNG bytes as base64url (§5.8.3); `capsule-env` and `sidecar-run-args` build the capsule's gateway env and the
  sidecar's `run` arguments; `secret-bytes` and `deliver-args` deliver the secret on the sidecar's stdin;
  `gateway-config` builds the gateway's config, whose drain time is the declaration's `:drain-ms`, else
  `default-drain-ms`, 5000 (`drain-ms`), and whose lifetime is the one `lifetime-ms` gives (§5.8.9); and `ready?`
  and `evidence` read its stdout. `topology`
  (`oci_cli/gateway_topology.clj`) gives the `:standard` profile's gateway
  network, which the sidecar and the capsule join, and refuses `:none` and `:full`; `check-sidecar`
  (`oci_cli/gateway_gate.clj`) checks a sidecar's `run` argv against §5.8.4. Only `gateway_acquire.clj` and tests
  require `gateway_topology.clj`; only `gateway_sidecar.clj` and tests require `gateway_gate.clj`. `create-network!`,
  `check-isolated` and `remove-network!` (`oci_cli/network.clj`) create a capsule's isolated network, check the
  runtime's qualification for it (§8.1) and remove it; only `gateway_sidecar.clj` and tests call `create-network!` and
  `remove-network!`, and only `check-qualified` (`oci_cli/gateway_acquire.clj`) and tests call `check-isolated`.
  `components/model-gateway` holds the gateway's request
  checks (`request.clj`), response rules
  (`response.clj`), redaction (`redact.clj`), the relay (`http/relay.clj`, with `sse.clj`'s event framing), which
  forwards an accepted request to the upstream with the credential header swapped in and returns its response whole,
  decoded and redacted, or as events each redacted as it completes (§5.8.6, §5.8.7), the HTTP server
  (`http/server.clj`), which checks each request, answers a `:local` route itself, hands an accepted one to `relay!`
  and writes at most one evidence line per request, with no header, body, query, token or value, and the entry point
  (`main.clj`), which reads and deletes the secret file before it listens and then prints its ready line. The server's
  own error and warning lines name only an exception's class, never a request's method or path (§5.8.10). Outside
  tests, no sidecar runs the program yet. Each project that includes `dag-executor` lists the component, and only
  `gateway_acquire.clj` requires it. `backends.edn` declares the `:claude` backend's `:gateway` map (§5.8.1), for
  `ANTHROPIC_API_KEY`, which `prepare` reads. `load-backend-data`
  (`components/llm/src/ai/miniforge/llm/protocols/impl/llm_client/settings.clj`) validates it as the file loads;
  `request.clj` and `resolve-gateway` take a map of its shape. Its `:drain-ms` is 5000 and its `:build-timeout-ms`
  900000.
  `images.edn`
  declares the gateway image, `:gateway`, built from `Dockerfile.task-gateway`: the eclipse-temurin 21 JDK base
  and babashka 1.13.231, both pinned. It is never pulled, and `task-runner-images` leaves it out, so
  `ensure-all-images!` does not build it. `ensure-image!` (`oci_cli/gateway_image.clj`) builds it from the Dockerfile
  alone with `--iidfile`, for at most the ceiling it is given (`resolve-gateway`'s `:build-timeout-ms`: the
  declaration's, else `default-build-timeout-ms`, 15 minutes, in `gateway.clj`), and keeps the id the build wrote,
  per runtime kind, executable and Dockerfile sha256, reusing
  it only while `image inspect` finds that id. `start!` (`oci_cli/gateway_sidecar.clj`) calls it with the resolved
  gateway's `:build-timeout-ms` and runs the image as a sidecar (§5.8.9 steps 1 to 3): it stages the program
  directory in the temp root's real path once `dir-trust/check-root` (`oci_cli/dir_trust.clj`) passes that path and
  its parents, and once `dir-trust/check-made-dir` passes the directory it made, gates
  the `run` argv, creates the networks, runs
  the sidecar with the acquisition's ownership label, delivers the secret on its stdin and waits for the ready line,
  then for the runtime to report the sidecar running, naming the sidecar in each by the full id its `run` printed
  (`run-sidecar!`).
  `release!` stops the sidecar, reads its evidence lines, then removes it, the networks that carry the label and the
  program directory. Only `gateway_acquire.clj` and tests call either. The stop's grace is the drain time rounded
  up to whole seconds, plus one (`stop-grace-s`), and `release!` keeps the request lines only when the drained line
  ends the output and its
  count equals them (`evidence`); otherwise it records the evidence as unavailable, with `:not-drained` or
  `:count-mismatch`. On the stop signal the gateway program stops accepting, waits up to its config's `:drain-ms` for
  requests in flight, and prints its drained line with the request count (`drain!`, `http/server.clj`, §5.8.10).
  Once its config's `:lifetime-ms` has passed since its ready line, it prints its lifetime line and exits with
  status 0, which runs the same drain (`end-lifetime!`, `main.clj`, §5.8.9).
- **Forge credentials.** `gh-exec-opts`
  (`components/release-executor/src/ai/miniforge/release_executor/core.clj`) puts `GH_TOKEN` in the env of
  each release `gh` exec, and of the in-capsule `git push` and `ls-remote`. The OCI-CLI executor passes the git
  remote credential only on git commands that contact the remote: the bootstrap clone, fetch, push and
  `ls-remote` (`git-network-command?`, `oci_cli/git_credentials.clj`). It arrives as `GIT_CONFIG_*` env that sets an
  `http.<origin>.extraheader`. `bootstrap-workspace!` clones over HTTPS only when a credential resolves; an SSH
  `:repo-url` otherwise stays on SSH. The Kubernetes executor's `exec-in-pod`
  (`protocols/impl/kubernetes_exec.clj`) reads only `:timeout-ms` from its options, so neither credential reaches
  a Kubernetes pod.
- **Proxy variables.** For an untrusted plan, `untrusted-env-blanks` gives every proxy variable an empty value,
  under any env-config value, which survives with its userinfo stripped. A trusted plan gets no blanks.
  `create-container` passes an untrusted plan's proxy variables with `-e`. §2.1's routing replaces them.
- **Backend data.** In `components/llm/resources/llm/backends.edn`, the CLI backends declare `:credential-env`
  and the HTTP backends `:api-key-env`. `:claude` and `:codex` also declare `:probe-endpoint-routes`, whose
  `:base-url-env` names the base-URL override. No backend declares §5.2's credential hosts. Only the `:claude`
  backend's `:gateway` map declares auth header names and an upstream, for the model gateway (§5.8.1).
- **Registry.** `components/dag-executor/resources/config/dag-executor/runtime/registry.edn` advertises
  `:network-modes/none` and `:network-modes/bridge` for Docker and Podman. Of §8.1's three capabilities, Podman
  declares two: `:network-modes/isolated`, with its `:isolated-network-create` options and its
  `:isolated-network-qualified` facts (rootful Podman 5.8.3 or later with netavark 1.17.2 on Fedora CoreOS 44, kernel
  7.0.9-205.fc44.aarch64), and `:network-attach`, checked on Podman 5.8.3. `:network-modes/internal` is not declared.
  `check-isolated` (`oci_cli/network.clj`) checks the isolated capability and its facts. `prepare` calls it through
  `check-qualified` for a gateway launch whose profile needs `:network-modes/isolated`, once every earlier check
  passes, with the executor's facts (`runtime-facts`). The executor keeps the first read that succeeds
  (`network/kept-once-read`); a read that fails is not kept, and the next such launch reads again.
  `check-capabilities` (`oci_cli/gateway_topology.clj`) checks the capabilities a gateway profile needs, and
  `prepare` calls it for a launch with `:model-gateway/backend`, before anything exists. `descriptor/capable?` is
  used for the `:rootless` finding in `plan_security.clj`, in `check-isolated` and in
  `check-capabilities`. Podman's `:flags` also hold the gateway sidecar's `:no-host-proxy-env` and `:no-runtime-tmpfs`
  run flags and its `:private-tmpfs-options` (§5.8.4), which only `sidecar-run-args` and `check-sidecar` read, and the
  gateway network's `:gateway-route-metric` options (§5.8.2), which only `topology` names.
- **Naming and release.** The capsule's name, which is also its environment id, is `miniforge-task-`, the first
  8 characters of the task id, `-`, and the launch attempt's UUID as 25 base-36 characters (`attempt-slug`,
  `container-name-prefix`, `container-name-uuid-slice`, `container-name-for`, `oci_cli/container.clj`), so no
  two acquisitions share a name. Each launch attempt labels its container `ai.miniforge.launch-attempt` with that
  UUID (`new-attempt`, `attempt-label`), and a create that fails or throws removes every container of the capsule's
  name with that attempt's label (`remove-attempt-containers`). The environment record keeps `:container-id` and
  `:container-name`, not the launch-attempt id. `release-environment!` (`protocols/impl/runtime/oci_cli.clj`)
  stops and removes the capsule by its name, then the gateway its acquisition recorded
  (`gateway-acquire/release!`). With no record, it removes nothing of a gateway and fails with
  `:egress/gateway-unowned` while a container or network has a name its own acquisition's gateway would have
  (`check-unowned`, `oci_cli/gateway_sidecar.clj`). Only an acquisition with
  `:model-gateway/backend` creates a network or a sidecar: `gateway_sidecar.clj`'s `start!` and `release!` are the
  only callers of `create-network!` and `remove-network!` (`oci_cli/network.clj`).
- **Kubernetes.** Governed selection uses the dag-executor's `KubernetesExecutor`. Its Job spec
  (`protocols/impl/kubernetes.clj`) sets `automountServiceAccountToken: false`, and before it accepts the
  environment the executor checks that the Job template the API server returns and the running Pod both still set
  it and carry only what §10 item 5 allows (`mount-disabled?`,
  `protocols/impl/kubernetes_task_token.clj`), which meets that item. The Job spec carries no network restriction, and
  the executor creates no NetworkPolicy. The separate
  `components/agent-environment-kubernetes`, which `projects/agent-environments` and `projects/job-service` use,
  builds one Namespace and one Pod per environment, and its pod sets `automountServiceAccountToken: false`. A
  keyed namespace (`room.clj`) gets a NetworkPolicy that allows traffic only within the namespace plus DNS to
  `kube-dns`, and one that lets the keyed workload reach the configured API endpoints. A hosted placement gets one
  NetworkPolicy, `miniforge-worker` (`worker_policy.clj`), that allows egress only to the configured gateway and
  DNS addresses; `worker_guard.clj` creates it and checks that it is the namespace's only policy. Neither
  component creates a proxy pod (§10 item 1) or a node-isolation control (§10 item 4).

N11 Annex A.2 already lists network policy enforcement (§8.2) as specified and not implemented.

---

## Open Questions

- **Proxy implementation.** The sidecar needs a CONNECT proxy with selective TLS termination and streaming
  redaction. Whether it is a miniforge program (bb or JVM) in its own image, or an existing proxy configured
  per capsule, is open. §2–§7 bind its behavior either way.
- **Rootless Podman.** Internal networks and multi-network attach under rootless Podman with netavark need
  confirming per setup (§8.1's facts) before Podman advertises §8.1's capabilities. Rootful Podman 5.8
  on macOS (libkrun, netavark) passed the checks §5.8.2 records: multi-network attach, container-name DNS, and
  `isolate=strict`.
- **Gateway for other credentials.** `CLAUDE_CODE_OAUTH_TOKEN` is a bearer token the Anthropic API reads from
  `authorization`, the same header the gateway's client token uses, and the Codex CLI's base-URL handling is
  not yet checked. Each needs its own `:gateway` declaration and a run of Test Obligation 36.
- **Baseline contents.** §3.1's baseline list is to be agreed with the operator before `:standard` becomes the
  governed default.
- **CLI side traffic.** Agent CLIs contact hosts besides their API (telemetry, update checks). Those are refused
  unless listed. Whether `backends.edn` also carries each CLI's switch for turning such traffic off is open.

---

## References

- N11 §2.2, §5, §7.3, §8, §10 — base contract.
- N11 §4.4 — full-stop containment, which isolates the runtime from egress and revokes credential authority.
- N11-delta-runtime-adapter §2, §4, §5, §6 — runtime descriptor, capabilities, images, policies.
- N3 §4.2, §8 — throttling and credential redaction.
- PAODO-Workspaces ADRs named under Source, and `lib/infra/proxy/` `destinationGuard.ts`, `credentialProxy.ts`.

---

**Version History:** 0.1.0-draft (2026-12-09), the initial egress-control delta.
