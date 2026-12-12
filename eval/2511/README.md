# Native Jobs API qualification on real Kubernetes hardware

Run on an approved disposable cluster with dedicated hardware or nodes. The fixture installs cluster-scoped resources. A namespace on a shared runner or production cluster is insufficient. Use synthetic requests and the cluster's existing admission and security policies. If a required operation is refused, record the refusal.

## Prepare a clean checkout

From a clone of miniforge-ai/miniforge with Bash, Git, sha256sum, kubectl, a JDK, Clojure CLI and Babashka:

```bash
set -euo pipefail
git fetch origin eval/2511-native-jobs-hardware
git worktree add --detach ../miniforge-2511-eval FETCH_HEAD
cd ../miniforge-2511-eval
git rev-parse HEAD
base=bda6ae4f23e0bebdb4fd28a5712c5dacfc0b4e38
git merge-base --is-ancestor "$base" HEAD
git diff --exit-code "$base" HEAD -- . ':(exclude)eval/2511'
echo 'ed6cd3e080126849ab85566692a0d3e07af765e590018cccb7d1994e59b3d272  eval/2511/native-http.patch' | sha256sum -c -
git apply --check eval/2511/native-http.patch
git apply eval/2511/native-http.patch
```

## Select the cluster

Supply the dedicated kubeconfig and context, and independently obtain the expected API URL from the disposable cluster's provisioning record. In the same Bash session:

```bash
: "${MINIFORGE_NATIVE_CONTEXT:?set the approved disposable context}"
: "${MINIFORGE_NATIVE_KUBECONFIG:?set the absolute disposable kubeconfig path}"
: "${MINIFORGE_NATIVE_SERVER:?set the expected API URL}"
export MINIFORGE_NATIVE_CONTEXT MINIFORGE_NATIVE_KUBECONFIG MINIFORGE_NATIVE_SERVER
unset MINIFORGE_KIND_CONTEXT MINIFORGE_KIND_KUBECONFIG MINIFORGE_NATIVE_SETTINGS
export KUBECONFIG="$MINIFORGE_NATIVE_KUBECONFIG"
test -f "$KUBECONFIG"
k=(kubectl --kubeconfig "$KUBECONFIG" --context "$MINIFORGE_NATIVE_CONTEXT")
test "$("${k[@]}" config view --minify -o jsonpath='{.clusters[0].cluster.server}')" = "$MINIFORGE_NATIVE_SERVER"
"${k[@]}" version -o yaml
```

Keep endpoint and kubeconfig details local. Record a before-inventory of namespaces, cluster roles, bindings and other cluster-scoped objects touched by the fixture. Capture pod watches and Kubernetes events locally before launching a focused run, since short-lived check pods can disappear during cleanup.

## Run the controls first

Run each block separately. Record its output and exit code even when it fails. From the worktree root:

```bash
(cd projects/agent-environments && clojure -Sdeps '{:aliases {:control {:extra-paths ["../../components/agent-environment/test"]}}}' -M:control -e "
(require '[clojure.test :as t] 'ai.miniforge.agent-environment.conformance-test)
(let [r (t/run-tests 'ai.miniforge.agent-environment.conformance-test)]
  (System/exit (if (and (pos? (:test r)) (t/successful? r)) 0 1)))")
```

Then run the lifecycle contract on the selected native cluster:

```bash
(cd projects/agent-environments && clojure -M:kind -e "
(require '[clojure.test :as t] 'ai.miniforge.agent-environment-kubernetes.kind-conformance-test)
(binding [t/*report-counters* (ref t/*initial-report-counters*)]
  (t/test-vars [#'ai.miniforge.agent-environment-kubernetes.kind-conformance-test/test-provider-passes-the-contract-suite-on-the-cluster])
  (let [r @t/*report-counters*] (prn r)
    (System/exit (if (and (= 1 (:test r)) (t/successful? r)) 0 1))))")
```

Run the six HTTP cases:

```bash
(cd projects/agent-environments && clojure -M:kind -e "
(require '[clojure.test :as t] 'ai.miniforge.agent-environment-kubernetes.http-checks-test)
(let [r (t/run-tests 'ai.miniforge.agent-environment-kubernetes.http-checks-test)]
  (System/exit (if (and (= 6 (:test r)) (pos? (:pass r)) (t/successful? r)) 0 1)))")
```

The `:kind` alias supplies the cluster-test classpath for both targets. Keep the 15-second full-call bound unchanged. Correlate the first unexpected acquire refusal for a valid synthetic request with its receipt, decision reason, request ID and stage. Mark a missing receipt explicitly. Capture call-boundary timestamps and pod transitions on synchronized clocks. For each case record setup, create-to-scheduled, scheduled-to-container-start, result collection, cleanup and total caller-observed time. Mark unavailable or unreached phases explicitly and say which phases fell inside the measured call.

When focused results justify a full run, use the original entry point from the worktree root: `bb test:native`. Preserve its exit status and the HTTP fixture summary. For independent egress evidence, use a disposable synthetic source and destination: observe allowed traffic, denial under an egress-only NetworkPolicy, then restored connectivity after deleting that test policy. Record each observation. The fixture's cross-namespace denial covers ingress.

## Return results to #2511

- Baseline SHA, eval HEAD, fixture SHA-256, distribution/server version, architecture, container runtime and CNI/version.
- Per command: exit code, executed tests, assertions passed/failed/errors, skips with reasons, and timeout or unrun stages. For full-suite timeouts report observed counts as partial.
- One timing row per HTTP case, the first unexpected refusal and sanitized receipt, and independent egress observations.
- Cleanup: compare namespaced and cluster-scoped resources against the before-inventory, report any residue and confirm disposable cluster teardown.
- Keep raw logs local. Omit organization identifiers, addresses, credentials, private manifests and protected payloads from shared results.
- The two-tenant Tilt gate in #2511 remains outstanding unless separately executed.

Prior comparison: two Kind versions each reported 33 tests and 239 assertions with a conditional RuntimeClass skip. The disposable K3s v1.37.3+k3s1 retry exceeded the HTTP bound and the full run exited 124. Those results are historical only.
