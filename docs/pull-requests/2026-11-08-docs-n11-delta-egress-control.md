<!--
  Title: Miniforge.ai
  Author: Christopher Lester (christopher@miniforge.ai)
  Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
-->

# docs(specs): N11-delta-2 capsule egress control

## Overview

Adds `specs/normative/N11-delta-2-egress-control.md`, a draft amendment to N11 and the N11 runtime-adapter
delta, and indexes it in `specs/SPEC_INDEX.md`. Spec only; no code changes.

## Motivation

A 2026-11-08 review of PAODO-Workspaces against miniforge found egress control the largest gap. Governed
capsules are hardened (`--cap-drop=ALL`, read-only root, no-new-privileges, non-root, memory and CPU caps). But
networking is either off or unrestricted, and the agent holds its own API key. The operator chose to adopt
PAODO's design where it goes further than miniforge's.

## Changes in Detail

1. **Profiles (§1).** `:restricted` becomes an exact-host allowlist; `:standard` adds a baseline list and is the
   governed default; `:full` is refused in governed mode. Only operator configuration sets the profile.
2. **Topology (§2).** One internal network and one proxy sidecar per capsule. No host reachability and no
   outside name resolution. Acquisition order, fail-closed cleanup, and substrate selection. Removal runs
   capsule, then sidecar, then network, on release and after a failed acquisition. It removes only resources
   labeled with the acquisition's ownership id, never one found by name alone, and never detaches a container
   from a network. Release succeeds only when none of its labeled resources remains: a labeled network with
   another container attached fails it with `:egress/network-in-use`. `N11D2.EG.17` and Test Obligation 8
   cover this.
3. **Allowlist (§3).** Sources are derived hosts, operator config, and baseline. Agent-produced artifacts
   cannot add entries. An empty list refuses everything. Checked before DNS, per request, with SNI matching on
   plain tunnels. The SNI check runs after `200 Connection Established`, so that refusal closes the tunnel
   rather than answering `403`.
4. **Destination guard (§4).** Checks the address dialed, covering private, loopback, CGNAT,
   link-local and embedded-IPv4 forms. The miniforge host's, the runtime host's and every node's own addresses
   are refused even when public or under `:private-allow` (`N11D2.EG.6`, Test Obligation 4).
5. **Credentials (§5).** Every credential reaching the capsule becomes an opaque token. That covers env
   credentials, forge tokens, and `:scope :file` secrets whose file holds one value. An empty value, such as an
   image credential the executor blanks, and an executor-built `GIT_CONFIG_KEY_n` are not credentials by name;
   a `GIT_CONFIG_VALUE_n` holding the `Basic` header still is (`N11D2.EG.7`, Test Obligation 15). The hosts the
   proxy intercepts are fixed at acquisition, forge hosts included before any forge credential is issued. A
   credential added later for any other host fails its exec, since a tunnel opened earlier would stay opaque
   (`N11D2.EG.8`, Test Obligation 18). Each credential host declares every auth header it accepts. Any value
   there but a token issued for that header is refused, so an outside OAuth token in `authorization` beside an
   issued `x-api-key` fails (`N11D2.EG.15`, Test Obligation 12). A host also declares its auth parameters
   (query or body field names), and a request naming one is refused; GitHub's and Anthropic's hosts declare
   none. The proxy substitutes only in a credential's own auth headers and binds each request to its CONNECT
   host.
   It redacts values and built `Basic` envelopes from response headers, bodies and trailers, raw and
   JSON-escaped, percent-encoded, base64-encoded or hex-encoded. It holds back at most the longest of those forms
   minus one byte. A substituted credential may hold only `A`–`Z`, `a`–`z`, `0`–`9`, `.`, `_`, `~` and `-`, which
   JSON escaping and percent-encoding leave unchanged. Any other fails with `:egress/credential-charset` unless the
   operator lists it under `:escaped-credentials` (`N11D2.EG.26`, Test Obligation 23).
   It writes every status line itself with the registered reason phrase, never the upstream's. It also redacts interim
   `1xx` headers and forwards no upstream chunk extension (`N11D2.EG.28`).
   A token can differ in length from the value it replaces, so every intercepted response with a body is sent chunked
   without `Content-Length`; a response with no body keeps its headers. `N11D2.EG.9` and Test Obligation 13 cover this.
   The proxy also removes `Range` and `If-Range` from
   intercepted requests, refuses a `206` that arrives anyway, and removes digest fields such as
   `Content-Digest` and `Repr-Digest` from responses, since redaction breaks byte offsets and digests. It
   refuses a request carrying `Upgrade`, and a `101`, because WebSocket frames after a `101` pass neither the
   request checks nor redaction. For the same reason it refuses a `CONNECT` sent inside an intercepted
   connection, whose `2xx` would open an opaque tunnel. `N11D2.EG.18`, `N11D2.EG.20` and Test Obligation 16
   cover this.
   Signed-request credentials, and credential files it cannot substitute, are refused unless the operator lists
   them. A listed credential's own header is exempt from the outside-credential check, and it may not share a
   host and auth header with a substituted one. A wrapper such as git's `Basic` header env entry is built from
   the token, not replaced. Self-refreshing credentials are always refused. `CLAUDE_CODE_OAUTH_TOKEN` is
   treated as a static bearer token.
6. **CA trust (§6).** A per-capsule CA generated in the sidecar, plus a combined bundle and per-backend trust
   declarations. Codex trust must be shown by test before Codex runs under the delta.
7. **Refusals (§7).** A `403` with a reason header when the connection can carry HTTP, and a closed tunnel for an SNI
   refusal. An undecodable response gets a `502` if its headers are not yet sent. Otherwise the connection closes before
   the final chunk. A `206` gets a `502` with `response-partial`, an upgrade request a `403` with `upgrade-refused`, and
   an inner `CONNECT` a `403` with `inner-connect`. A table names the reason for each refusal, and every refusal is
   recorded. The agent context lists allowed hosts and says a refusal is final. A response the proxy generates, a
   refusal or a `502` for an upstream it could not reach or verify, quotes no upstream text.
8. **Registry (§8).** Two new capabilities and `:flags` vectors, including the ownership label vectors; no
   `:runtime/kind` branches, no daemon API.
9. **Kubernetes (§10).** Proxy in its own pod, NetworkPolicy with an enforcement probe, no service-account token.
   NetworkPolicy leaves a pod's own node reachable, so a separate node-isolation control and a probe of the node's
   addresses are required too. Only the proxy pod may reach the operator's `:private-allow` CIDRs. Fail closed
   until implemented, and selection moves to the next substrate. The NetworkPolicies exist before the pods, and
   teardown deletes a policy only when no pod it selects remains, with no force delete. A pod that disappears
   without the kubelet's report that its containers terminated, after a force delete or after PodGC removes it once
   its Node object is deleted, still counts as remaining until an operator records that its containers stopped.
   Teardown does not rely on namespace deletion, which sets no order among the objects it removes. `N11D2.EG.19`
   and Test Obligation 17 cover this. A probe counts as blocked only when its receiver records a control
   connection before and after it, and no packet from the probing pod. A connection that fails at the sender
   proves nothing alone, and an inconclusive probe fails the acquisition (`N11D2.EG.21`). A pod
   can start unprotected while the plugin processes a new policy, so a sentinel pod that the task pod's policies
   select passes the probes on the task pod's node before the task pod is created. The substrate must name a plugin
   that isolates each new pod from its first container's start (`N11D2.EG.22`). Test Obligation 19 covers both.
   Only the executor's account, the cluster's administrators, and the control plane's and network plugin's own
   components may write a task's policy object, deleting a collection included (`N11D2.EG.23`). That is any object of
   a kind the plugin enforces that selects the task's pods or their traffic. The same principals alone may create,
   update or patch pods and pod-creating objects in the task's namespace. Pods there are selected by podSelector
   alone, and other namespaces only by `kubernetes.io/metadata.name`, so no outside pod can claim the proxy's labels
   (`N11D2.EG.27`). They alone may delete the task's Namespace, which removes its policies in no set order, and the
   acquisition's policies carry no owner reference the garbage collector could act on (`N11D2.EG.29`). They alone
   hold any verb on exec, attach, port-forward, the proxy subresources and ephemeral containers in the task's
   namespace. Only they may read pods, their logs or their status there, which carry a task's output. On any node
   they alone hold a node subresource that returns pod objects or container output, runs a command or saves a
   container's state: `nodes/proxy`, `nodes/log`, `nodes/pods` and `nodes/checkpoint`. Every kubelet must authorize
   through the API server and keep its read-only port off. The kubelets of the task's nodes read its pods through the
   Node authorizer, which must limit each kubelet to its own node's pods (`N11D2.EG.30`). Only the principals above
   may run a pod that the Baseline Pod Security level forbids on the task's nodes, and the configuration states how
   the substrate enforces that. Pod Security Admission leaves running pods in place and skips scheduling, so the
   executor binds the proxy pod and the sentinel to nodes it chose. It reads every pod in one list and refuses the
   acquisition when such a pod runs there or waits anywhere unscheduled. Only the principals above and named
   provisioners may write PersistentVolumes, and a `hostPath` or `local` volume no named provisioner made must be held
   for a namespace the configuration leaves out (`N11D2.EG.31`).
10. **Annex A.** Current state at `21deea8fe` (main on 2026-12-09), including that the governed agent CLI still
    runs on the host.

## Testing Plan

Spec-only. The author checked Annex A and §11 against the code and N11 at `ea407dfc3`. An independent review
pass then found three Annex errors and several design holes, all fixed. The Annex errors were agent placement,
the proxy-variable merge order, and the credential-name keep list.

After merging main on 2026-12-09, every Annex A claim and every N11 and N11-delta section reference was checked
again against `21deea8fe`. The re-check corrected the Kubernetes inventory: the separate
`agent-environment-kubernetes` component now exists. It also corrected the forge-credential scope, the
`backends.edn` keys, the base-URL override source, the CLI `--sandbox` path, and the `--pids-limit` default.
The six Copilot findings on the first push are fixed in the spec, and Test Obligations 11–14 and EG.16 cover
them. The four on the second push are fixed too, covered by Test Obligations 13 and 15. The git wrapper finding
was checked against `git_credentials.clj` and `push_auth.clj`, which build the `Basic` header into
`GIT_CONFIG_VALUE_n`.

A second merge of main, at `008b938f0`, changed only the namespace labels of `agent-environment-kubernetes`
among the files Annex A cites, and no Annex claim depends on them. The six findings of the third review round
are fixed, covered by `N11D2.EG.8`, `.9`, `.15` and `.20`–`.22` and Test Obligations 12, 13, 16, 18 and 19.
§10 item 8 follows the Pod lifecycle section of the Kubernetes NetworkPolicy documentation. It says a pod
created before the plugin has handled a new policy may start unprotected, and the API does not show when
handling ends. The two findings of the fourth round are fixed too, covered by `N11D2.EG.7` and `.20` and Test
Obligations 15 and 16. The `credential-word-pattern` claim was checked against `oci_cli/env.clj` and
`oci_cli/git_credentials.clj`. `KEY` matches every `GIT_CONFIG_KEY_n` name that `git-credential-env` builds,
and `untrusted-env-blanks` sets empty values under credential names. The three findings of the fifth round
are fixed too, covered by `N11D2.EG.6`, `.15` and `.19` and Test Obligations 4, 12 and 17. To offset the
fifth round, text that repeated other sections was cut from §1, §2.3, §3.3, §5.4, §7.1 and §11.
The sixth round found that NetworkPolicies are additive, so a broader policy already in the namespace could allow
a flow the per-task policy omits. §10 item 9 now has the executor read every policy before the sentinel, before the
task pod and at release, and refuse one that widens the task's flows, covered by `N11D2.EG.23` and Test
Obligation 20.

The seventh round found that no policy isolated the task pod for ingress. NetworkPolicy allows the replies of each
connection it allows, so another pod could connect to a listener in the task pod and read the workspace outside the
proxy while every probe still passed. §10 item 10 now has the acquisition's own policies isolate the sentinel and
the task pod for ingress, allowing none. NetworkPolicy cannot refuse traffic from a pod's own node, so item 4's
node-isolation control refuses connections from the node into both pods too, and neither pod declares a network
probe. Item 9 also refuses another policy that allows ingress to either pod. `N11D2.EG.23`, `N11D2.EG.24` and Test
Obligations 20 and 21 cover this. The Kubernetes claims were checked against the NetworkPolicy documentation.
The same round added `fec0::/10` to the blocked IPv6 ranges: site-local addresses are deprecated but still route on
legacy networks, and no other listed range or embedded-IPv4 check covered them.

The eighth round found that a deny-all NetworkPolicy is guaranteed to deny only TCP, UDP and SCTP, so a plugin may
pass ICMP, and a task with unprivileged ping sockets could carry data in echo payloads. §10 item 11 now requires
the substrate to refuse every packet from the sentinel and the task pod other than TCP to the proxy pod, ICMP and
ICMPv6 included, through its plugin or another named control. An empty `net.ipv4.ping_group_range` with every
capability dropped is an accepted control for ICMP and ICMPv6 echo only. `N11D2.EG.25` and Test Obligation 22 cover
this. The protocol claim was checked against the NetworkPolicy documentation, the sysctl claim against the
Kubernetes sysctl page, and the IPv6 claim against the kernel's `ping_init_sock`.

The ninth round found two gaps. §10 item 9 kept only NetworkPolicies to the executor's account, although it also reads
other policy kinds, cluster-wide ones included. Another account could then widen the task's flows through one of those
after the last check before the task pod, unseen until release. Item 9 now lets only the executor's account create,
update, patch or delete a policy object that selects the task's pods or their traffic. That covers NetworkPolicies in
the namespace, each other kind the configuration names, and a plugin policy used as the item 4 or item 11 control. A
configuration that does not state this for each kind fails the acquisition (`N11D2.EG.23`, Test Obligation 20). The
round also found that Test Obligation 22 counted a missing echo reply as a refusal. An ingress filter can drop the reply
after the request delivered its payload. Every probe that inferred blocking from a failed connection or a missing reply
now counts only what a receiver records. That changed the item 3 and item 4 probes (`N11D2.EG.21`) and Test Obligations
1, 19, 21 and 22. A receiver records every packet that reaches it, a lone TCP SYN included, and must record a control
connection or echo just before and after. Source NAT can hide a pod's address, so every packet it records between the
two controls, other than theirs, counts as the probe's. Test Obligation 2 already counted receipt at an upstream stub
and a stub resolver, and was left as it was.

A follow-up in the same round exempts the cluster's administrators, who can write every resource and are trusted. It
also exempts the control plane's and the network plugin's own components. Kubernetes's default roles let the garbage
collector and the namespace controller delete every resource, so without that no real cluster could pass. The executor
now reads the RBAC bindings. It refuses any other principal that can write, or gain the right to write, a task's policy
object (`N11D2.EG.23`, Test Obligation 20).

The tenth round found two more gaps. An upstream that echoed a substituted credential JSON-escaped could pass redaction,
which matched raw bytes only. §5.4 now names the encoded forms the proxy matches and adds the character set a
substituted credential must use (`N11D2.EG.9`, `N11D2.EG.26`, Test Obligation 23). The round also found that relabeling
a pod, or creating one with the proxy's labels, changed what the policies select without touching a policy. §10 item 12
restricts who may write pods and pod-creating objects in the task's namespace. The policies select the proxy by
podSelector alone. That holds for the whole run, while a count of matching pods holds only when read (`N11D2.EG.27`,
Test Obligation 20). The label claim was checked against the Kubernetes NetworkPolicy and well-known labels pages.

The eleventh round found that an HTTP/1.1 reason phrase, such as `401 invalid API key <value>`, could echo a credential
past redaction, which covered headers, bodies and trailers only. The proxy now writes every status line itself with the
IANA-registered phrase, or an empty one; HTTP/2 and HTTP/3 carry no phrase. The other places upstream text could reach
the capsule were checked too. The spec now names interim `1xx` headers and header names, and forbids forwarding an
upstream chunk extension. Trailers were already redacted, and `Location` is a header value whose percent-encoded form
the tenth round covers. An upstream the proxy cannot reach or verify now gets a stated `502`. A response the proxy
generates quotes no upstream text, including TLS alerts, connection errors and HTTP/2 `GOAWAY` debug data
(`N11D2.EG.28`, Test Obligation 23). The grammar and registry claims were checked against RFC 9112, RFC 9113, RFC 9114
and the IANA HTTP Status Code Registry.

The twelfth round found that a principal allowed only to delete the task's Namespace passed the writer rule. The
namespace controller, which the rule trusts, does the deleting, in no set order, so a policy could be deleted while
its pod still ran. §10 item 13 gives that right to the same principals only. It also closes the same path through
the garbage collector: the acquisition's policies carry no owner reference (`N11D2.EG.29`, Test Obligation 24). The
RBAC and garbage collection claims were checked against the Kubernetes RBAC and garbage collection pages.

The same round found that exec, attach, port-forward and the API server's proxy subresources reach a pod with no
policy or label change, so the probes still pass. Exec into the proxy pod can read its credential values, and a
port-forward to a listener in the task pod carries workspace data outside the proxy. §10 item 14 gives every verb on
those subresources, on `pods/ephemeralcontainers`, and on `nodes/proxy`, which reaches the kubelet API, to the same
principals. Every verb counts: a WebSocket request is an HTTP GET, which API servers before 1.35 authorize as `get`
alone, and `get` on `nodes/proxy` allows exec. The configuration must state that each kubelet uses `Webhook` mode,
since its default mode allows every request (`N11D2.EG.30`, Test Obligation 25). These claims were checked against the
Kubernetes kubelet authorization and RBAC good-practice pages and the `AuthorizePodWebsocketUpgradeCreatePermission`
feature gate entry.

Review of those fixes found two more points. A pod that the Baseline Pod Security level forbids, such as a privileged
or `hostPID` pod, can reach the proxy pod's processes or files from the node without any right item 14 restricts. RBAC
cannot limit a pod's spec, so §10 item 15 has the configuration state how the substrate keeps such pods off the task's
nodes, for example Pod Security Admission at `baseline` or stricter, and fails the acquisition when it does not. When
that relies on namespace labels, only item 9's principals may create, update or patch a Namespace (`N11D2.EG.31`,
Test Obligation 26). Item 14 also notes that a cluster whose metrics scraper holds `get` on `nodes/proxy` fails
acquisition. The kubelet authorizes `/metrics` and `/stats` as `nodes/metrics` and `nodes/stats`, which a scraper can
hold instead, and scrapers get no exemption. These claims were checked against the Kubernetes Pod Security Standards,
Pod Security Admission and kubelet authorization pages.

The thirteenth round found three more gaps. Kubernetes authorizes deleting a collection as the separate verb
`deletecollection`, which item 9's list of writer rights left out; it now counts (`N11D2.EG.23`, Test Obligation 20).
A task can write workspace data to its standard output or its termination message, and a reader of `pods/log` or of
the pod's status takes it out without the proxy. Item 14 now gives `get`, `list` and `watch` on pods and every pod
subresource in the task's namespace to item 9's principals only. The sentinel and the task pod declare no `exec`
probe or lifecycle hook, whose output the kubelet can put in an Event (`N11D2.EG.30`, Test Obligation 25). Pod
Security Admission does not remove pods that were running when enforcement began. Before creating the proxy pod,
the executor now binds it and the sentinel to nodes it chose and refuses the acquisition when a pod there has a field
that Baseline forbids, outside a namespace the configuration leaves out (`N11D2.EG.31`, Test Obligation 26). These
claims were checked against the Kubernetes authorization, Pod API reference, pod failure, and namespace-label
enforcement pages. §0.1 now names covert channels through shared resources, such as usage in node stats or timing,
as out of scope: they carry little data per second, and closing them needs dedicated nodes.

The fourteenth round found four more ways to read task output or reach a pod through the kubelet. The kubelet's
read-only port serves `/pods` with no authentication, so the configuration must state `readOnlyPort: 0`. In
`Webhook` mode `/logs/` is authorized as `nodes/log` and serves the node's `/var/log`, container logs included.
With `KubeletFineGrainedAuthz`, `/pods` is authorized as `nodes/pods`. Item 14 now restricts every node subresource
that returns pod objects or container output, runs a command or saves a container's state, naming `nodes/proxy`,
`nodes/log`, `nodes/pods` and `nodes/checkpoint`, and covers a later one of that kind (`N11D2.EG.30`, Test
Obligation 25). Pod Security Admission skips a pod's `binding` subresource, so a privileged pod admitted before
enforcement and still unscheduled could land on the proxy's node later. Item 15 now also refuses the acquisition
when any pod in the cluster with no assigned node has a field Baseline forbids, outside the namespaces the
configuration leaves out (`N11D2.EG.31`, Test Obligation 26). The same pass corrected item 14's kubelet default:
`AlwaysAllow` and port 10255 are the flag defaults, while the configuration file defaults to `Webhook` and 0. These
claims were checked against the kubelet's `server.go`, `auth.go` and `kubelet.go`, Pod Security Admission's
`admission.go`, the kubelet flag and configuration references, and the checkpoint API page.

The fifteenth round found three more gaps in items 14 and 15. Kubelets read pods through the Node authorizer, not
RBAC, so a cluster could not meet item 14's pod-read restriction as written. The kubelets of the task's nodes now
count among item 9's principals for that access. The configuration must state the Node authorizer with
`AuthorizeNodeWithSelectors` on and the `NodeRestriction` admission plugin, and an RBAC binding of `system:node` to
`system:nodes` refuses the acquisition (`N11D2.EG.30`, Test Obligation 25). With the gate off, the default before
1.32, the Node authorizer's static rules let every kubelet read every pod. Pod Security Admission checks only the
volumes a pod declares, so a `hostPath` or `local` PersistentVolume mounted through a claim passed it. Only item 9's
principals and provisioners the configuration names may now write PersistentVolumes. Each named provisioner must
choose its own host paths, and the acquisition fails on a host-path volume no named provisioner made that is
unclaimed or claimed outside the namespaces left out. Last, the two pod lists became one list at a single
resourceVersion, so a pod cannot bind to a chosen node between them unseen (`N11D2.EG.31`, Test Obligation 26).
These claims were checked against the Node authorizer's `node_authorizer.go` at the commit Copilot cited, its static
node rules in `bootstrappolicy/policy.go`, the commit that added selector authorization, and the
`AuthorizeNodeWithSelectors` gate's versions in `kube_features.go` before the gate was removed.

The sixteenth round found that writes return the pod too. The API server answers `delete`, `update` and `patch` on a
pod, and a write to `pods/status`, `pods/ephemeralcontainers` or `pods/resize`, with the whole pod, status and
termination message included, and `deletecollection` with every pod it deleted. A principal allowed only to delete
pods, or only to patch their status, therefore read the task's output past item 14's read restriction. Item 14 now
gives every verb on pods and pod subresources in the task's namespace to item 9's principals only, apart from
`create` on pods, `pods/binding` and `pods/eviction`: a new pod's response holds only that pod, and the other two
answer with a status alone (`N11D2.EG.30`, Test Obligation 25 with delete-only and status-patch-only cases). These
claims were checked against `pkg/registry/core/pod/storage/storage.go` and `eviction.go` and the generic store's
`DeleteCollection` at the commit Copilot cited: pod storage sets `ReturnDeletedObject: true`, the status, ephemeral
container and resize subresources return the updated pod, and binding and eviction return a `metav1.Status`.

`bb fmt:md` and the commit budget run in the pre-commit hook. The delta's own Test Obligations bind the
implementation PRs.

## Deployment Plan

None. Implementation follows in separate PRs, one stratum each: registry capabilities and EDN config first,
then the proxy image, then executor lifecycle, then agent context.

## Related Issues/PRs

- N11 Annex A.2 already lists network policy enforcement as not implemented.
- N11 §4.4 full-stop containment can use the sidecar as its egress control (§2.3).
- The N13 rule-graph delivery delta (#2053) merged first with `SPEC_INDEX.md` at `0.30.0-draft`, so this PR's
  entry is `0.31.0-draft`.

## Checklist

- [x] Spec file with header, metadata, conformance IDs, and test obligations
- [x] Indexed in `SPEC_INDEX.md`
- [x] Annex A claims checked against the code at `21deea8fe`
- [x] Every Copilot finding fixed in the spec
