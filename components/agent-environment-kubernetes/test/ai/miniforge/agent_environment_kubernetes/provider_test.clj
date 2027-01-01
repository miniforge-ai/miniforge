;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns ai.miniforge.agent-environment-kubernetes.provider-test
  (:require
   [ai.miniforge.agent-environment-kubernetes.boundary.kubectl :as kubectl]
   [ai.miniforge.agent-environment-kubernetes.boundary.process :as process]
   [ai.miniforge.agent-environment-kubernetes.cluster :as cluster]
   [ai.miniforge.agent-environment-kubernetes.fixtures :as fx]
   [ai.miniforge.agent-environment-kubernetes.handle :as handle]
   [ai.miniforge.agent-environment-kubernetes.interface :as kubernetes]
   [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
   [ai.miniforge.agent-environment.interface.protocol :as protocol]
   [ai.miniforge.anomaly.interface :as anomaly]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} read-only "sh: can't create /work/report.txt: Read-only file system")

(def ^{:stratum 0} probe-command {:exec/argv ["true"] :exec/timeout-ms 1000})

(def ^{:stratum 0} lost
  "A runner answer for a kubectl call that outlived its deadline."
  (anomaly/anomaly :timeout "kubectl deadline" {}))

(def ^{:stratum 0} healthy
  [[["config" "view"] (fx/result 0 fx/server)]
   [["get" "--raw"] (fx/result 0 "ok")]
   [["get" "runtimeclass"] (fx/result 0 "runtimeclass.node.k8s.io/kata-test")]
   [["get" "nodes"] (fx/result 0 "node/sandbox-1")]
   [["get" "namespace"] (fx/namespace-read fx/uid)]
   [["get" "pod"] (fx/result 0 (fx/pod-json "dedicated-kernel" fx/kata "True"))]
   [["create"] (fx/created fx/uid)]])

(def ^{:stratum 0} serviced-settings
  "The fixture settings with two declared services."
  (assoc (fx/settings) :kubernetes/services fx/services))

(defn- ^{:stratum 0} serviced-pod
  "The dedicated-kernel pod with Ready `ready` and `containers` (name to ready)."
  [ready containers]
  (fx/result 0 (fx/pod-json "dedicated-kernel" fx/kata ready containers)))

(def ^{:stratum 0} elsewhere
  "A namespace read that reached another cluster, which has no namespace of that name."
  (fx/result 0 (fx/listing fx/other-cluster-uid nil)))

(def ^{:stratum 0} unbound-target
  "A target whose UID is a bare namespace UID, naming no cluster."
  (assoc fx/target :target/uid fx/uid))

(def ^{:stratum 0} unseen-failures
  "What the kubectl boundary returns when a call it started ends without
   kubectl seeing the command finish."
  [(anomaly/sub-anomaly :timeout :anomalies.agent-environment-kubernetes/kubectl-timeout "deadline" {})
   (anomaly/sub-anomaly :unavailable :anomalies.agent-environment-kubernetes/kubectl-interrupted "interrupted" {})
   (anomaly/sub-anomaly :exhausted :anomalies.agent-environment-kubernetes/output-limit-exceeded "overflow" {})])

(def ^{:stratum 0} dropped-stream
  "kubectl ending nonzero without the command's exit line: its stream to the
   pod dropped mid-command."
  {:kubectl/exit 1 :kubectl/out "" :kubectl/err "started\nerror: lost connection to pod\n"})

(def ^{:stratum 0} spoofed-exit-line
  "A command that printed kubectl's closing line itself before its stream
   dropped: the line is not last, so it reports nothing."
  {:kubectl/exit 1 :kubectl/out "" :kubectl/err "command terminated with exit code 1\nerror: unexpected EOF\n"})

(def ^{:stratum 0} never-started
  "What the boundary returns when kubectl could not be started at all."
  (anomaly/sub-anomaly :unavailable :anomalies.agent-environment-kubernetes/kubectl-unavailable "no kubectl" {}))

(defn- ^{:stratum 0} answered-at
  "A namespace read at `server` lists only its kube-system; a create succeeds."
  [server args]
  (if (= ["get" "namespace"] (take 2 args))
    (fx/result 0 (fx/listing (get {fx/server fx/cluster-uid fx/other-server fx/other-cluster-uid} server) nil))
    (fx/created fx/uid)))

(defn- ^{:stratum 0} calls-recorded
  "`run`, recording in `calls` each call's arguments and operation deadline."
  [calls run]
  (fn [settings args stdin]
    (swap! calls conj {:args args :deadline (:kubernetes/deadline-nanos settings)})
    (run settings args stdin)))

(defn- ^{:stratum 0} one-deadline?
  "True when every recorded call carries one deadline, set between `earliest` and `latest`."
  [{:keys [calls earliest latest]}]
  (let [deadline (:deadline (first calls))]
    (boolean (and deadline (apply = (map :deadline calls)) (<= earliest deadline latest)))))

(defn- ^{:stratum 0} marked? [result] (true? (get-in result [:anomaly/data :call/may-still-run?])))

(defn- ^{:stratum 0} provider
  [calls answers]
  (kubernetes/create-provider (fx/settings) (fx/provider-runner calls answers)))

(defn- ^{:stratum 0} outcomes [steps] (mapv :step/outcome steps))

(defn- ^{:stratum 0} verbs [calls] (set (map (comp first :args) @calls)))

(defn- ^{:stratum 0} created-kinds
  "The kind of each manifest the recorded `calls` created, in order."
  [calls]
  (keep #(when (= "create" (first (:args %))) (get (json/parse-string (:stdin %)) "kind")) calls))

(defn- ^{:stratum 0} binding-create?
  [args stdin]
  (and (= "create" (first args)) (str/includes? (str stdin) "\"kind\":\"RoleBinding\"")))

(deftest ^{:stratum 0} test-create-provider-refuses-invalid-settings
  (is (= :anomalies.agent-environment-kubernetes/invalid-settings
         (anomaly/subtype (kubernetes/create-provider (kubernetes/default-settings))))))

;; A kubeconfig may dial a local port-forward or tunnel as its server and
;; name the API server certificate's hostname in tls-server-name.
(def ^{:stratum 0} tunnel "https://127.0.0.1:9443")

(def ^{:stratum 0} certificate-name "sandbox.example.invalid")

(def ^{:stratum 0} certificate-mismatch
  "What kubectl prints when it checks the certificate against the dialled
   address instead of the hostname the certificate names."
  (fx/failed-with (str "Unable to connect to the server: tls: failed to verify certificate: "
                       "x509: certificate is valid for sandbox.example.invalid, not 127.0.0.1")))

(defn- ^{:stratum 0} pod-create-answered
  "A provider over `answers` whose pod create answers `answer` instead."
  [answers answer]
  (let [run (fx/provider-runner (atom []) answers)
        runner (fn [settings args stdin] (if (fx/pod-create? args stdin) answer (run settings args stdin)))]
    (kubernetes/create-provider (fx/settings) runner)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} provision-observing [created seen-uid]
  (let [answer (fx/result 0 (json/generate-string created))
        pod (json/parse-string (fx/pod-json "dedicated-kernel" fx/kata "True") true)
        seen (fx/result 0 (json/generate-string (assoc-in pod [:metadata :uid] seen-uid)))
        provider (pod-create-answered (into [[["get" "pod"] seen]] healthy) answer)]
    (protocol/provision! provider fx/target fx/request)))

(defn- ^{:stratum 1} serviced
  "A provider over `answers` whose settings declare `fx/services`."
  [answers]
  (kubernetes/create-provider serviced-settings (fx/provider-runner (atom []) answers)))

(defn- ^{:stratum 1} retargeting-runner
  "kubectl whose context changes endpoint after the first namespace read.
   Record the server and TLS hostname used for each cluster call."
  [calls]
  (let [current (atom [fx/server "a.cluster.example"])]
    (fn [settings args _stdin]
      (let [[server tls-name] @current
            reached (get settings :kubernetes/server server)
            verified (get settings :kubernetes/tls-server-name tls-name)
            config? (= ["config" "view"] (take 2 args))
            names-tls? (and config? (str/includes? (last args) "tls-server-name"))
            configured (cond-> server names-tls? (str "\n" tls-name))]
        (when-not config? (swap! calls conj [reached verified (first args)]))
        (when (= ["get" "namespace"] (take 2 args))
          (reset! current [fx/other-server "b.cluster.example"]))
        (if config? (fx/result 0 configured) (answered-at reached args))))))

(defn- ^{:stratum 1} tunneled-runner
  "kubectl whose context dials `server` and, when `tls-name` is given,
   verifies the certificate against that hostname. A cluster call answers
   like `healthy` only when pinned to both; otherwise the certificate
   check fails. Records each cluster call's server, TLS hostname and first
   two arguments in `calls`."
  [calls server tls-name]
  (let [run  (fx/provider-runner (atom []) healthy)
        view (cond-> server tls-name (str "\n" tls-name))]
    (fn [settings args stdin]
      (let [config? (= ["config" "view"] (take 2 args))
            pinned  [(:kubernetes/server settings) (:kubernetes/tls-server-name settings)]]
        (when-not config? (swap! calls conj (conj pinned (vec (take 2 args)))))
        (cond
          config?                      (fx/result 0 view)
          (= pinned [server tls-name]) (run settings args stdin)
          :else                        certificate-mismatch)))))

(defn- ^{:stratum 1} file-calls
  "Exec, write and read through `p` on the fixture target."
  [p]
  [(protocol/exec! p fx/target probe-command)
   (protocol/write-file! p fx/target "/work/out.txt" "text")
   (protocol/read-file p fx/target "/work/out.txt")])

(deftest ^{:stratum 1} test-preflight-requires-the-runtime-class-and-its-nodes
  (testing "given a healthy cluster → no failures"
    (is (= [] (protocol/probe (provider (atom []) healthy) fx/request))))
  (testing "given each missing piece → its own reason, never a weaker runtime"
    (is (= [:anomalies.agent-environment-kubernetes/cluster-unreachable]
           (protocol/probe (provider (atom []) (into [[["get" "--raw"] fx/not-found]] healthy)) fx/request)))
    (is (= [:anomalies.agent-environment-kubernetes/runtime-class-missing]
           (protocol/probe (provider (atom []) (into [[["get" "runtimeclass"] fx/not-found]] healthy)) fx/request)))
    (is (= [:anomalies.agent-environment-kubernetes/no-eligible-nodes]
           (protocol/probe (provider (atom []) (into [[["get" "nodes"] (fx/result 0 "")]] healthy)) fx/request)))))

(deftest ^{:stratum 1} test-preflight-accepts-zero-nodes-for-an-opted-in-runtime
  (let [settings (assoc-in (fx/settings) [:kubernetes/runtimes :isolation/dedicated-kernel :runtime/allow-scale-from-zero?] true)
        calls (atom [])
        probe #(protocol/probe (kubernetes/create-provider settings (fx/provider-runner calls (into % healthy))) fx/request)]
    (testing "an empty list passes, and the configured selector scopes the read"
      (is (= [] (probe [[["get" "nodes"] (fx/result 0 "")]])))
      (is (= [["get" "nodes" "-o" "name" "-l" "sandbox.example/kata=true"]]
             (filter #(= ["get" "nodes"] (take 2 %)) (map :args @calls)))))
    (testing "a refused or interrupted read does not count as empty"
      (doseq [failure [(fx/failed-with "(Forbidden)") lost]]
        (is (= [:anomalies.agent-environment-kubernetes/no-eligible-nodes]
               (probe [[["get" "nodes"] failure]])))))
    (testing "the named RuntimeClass must still exist"
      (is (= [:anomalies.agent-environment-kubernetes/runtime-class-missing]
             (probe [[["get" "runtimeclass"] fx/not-found]]))))))

(deftest ^{:stratum 1} test-capabilities-offer-only-mapped-isolation
  (let [shared-only {:isolation/shared-kernel {:runtime/class nil :runtime/node-selector {}}}
        unmapped (kubernetes/create-provider (assoc (fx/settings) :kubernetes/runtimes shared-only)
                                             (fx/provider-runner (atom []) healthy))]
    (is (= #{:isolation/shared-kernel} (:capabilities/isolation (protocol/capabilities unmapped))))
    (is (= #{:isolation/shared-kernel :isolation/dedicated-kernel}
           (:capabilities/isolation (protocol/capabilities (provider (atom []) healthy)))))))

(deftest ^{:stratum 1} test-a-failed-file-command-keeps-its-path-and-output
  (let [failing (provider (atom []) (into [[["exec"] (fx/remote-exit 1 read-only)]] healthy))
        written (protocol/write-file! failing fx/target "/work/report.txt" "text")
        read (protocol/read-file failing fx/target "/work/missing.txt")]
    (is (= :anomalies.agent-environment-kubernetes/file-write-failed (anomaly/subtype written)))
    (is (= read-only (get-in written [:anomaly/data :exec/stderr])))
    (is (= :anomalies.agent-environment-kubernetes/file-read-failed (anomaly/subtype read)))
    (is (= "/work/missing.txt" (get-in read [:anomaly/data :file/path])))))

(deftest ^{:stratum 1} test-a-file-call-outside-scratch-makes-no-cluster-call
  (let [calls (atom [])
        scoped (provider calls healthy)]
    (testing "given a path outside the scratch volumes → refused before any kubectl call"
      (is (= :anomalies.agent-environment-kubernetes/path-outside-scratch
             (anomaly/subtype (protocol/write-file! scoped fx/target "/etc/passwd" "text"))))
      (is (= :anomalies.agent-environment-kubernetes/path-outside-scratch
             (anomaly/subtype (protocol/read-file scoped fx/target "/work/../etc/passwd"))))
      (is (empty? @calls)))))

(deftest ^{:stratum 1} test-cancel-is-applied-only-when-nothing-is-left-running
  (let [cancel-with #(first (outcomes (:cancel/steps (protocol/cancel! (provider (atom []) (into [[["exec"] %]] healthy)) fx/target))))]
    (testing "given nothing left, something left, or the script failing"
      (is (= [:outcome/applied :outcome/uncertain :outcome/failed]
             (mapv cancel-with [(fx/result 0 "") (fx/remote-exit 3 "") (fx/remote-exit 1 "")]))))
    (testing "given kubectl ending without reporting the script's exit → uncertain, the signal may have gone out"
      (is (= :outcome/uncertain (cancel-with dropped-stream))))
    (testing "given the call sent but its answer lost → uncertain, the signal may have gone out"
      (is (= :outcome/uncertain (cancel-with lost))))
    (testing "given the call never started → failed, nothing was sent"
      (is (= :outcome/failed (cancel-with fx/unsent))))
    (testing "given a refusal before dispatch → both steps failed, nothing was sent"
      (is (= [:outcome/failed :outcome/failed]
             (outcomes (:cancel/steps (protocol/cancel! (provider (atom []) (into [[["get" "namespace"] (fx/namespace-read fx/other-uid)]] healthy))
                                                        fx/target))))))))

(deftest ^{:stratum 1} test-cancel-deletes-every-check-pod-and-waits-until-each-is-gone
  (let [calls (atom [])
        cancelled #(outcomes (:cancel/steps (protocol/cancel! (provider calls (into [[["delete" "pods"] %]] healthy)) fx/target)))]
    (testing "given the check pods deleted and gone → applied, after the workload's stop, found by the check label"
      (is (= [:outcome/applied :outcome/applied] (cancelled (fx/result 0 ""))))
      (is (= ["delete" "pods" "-n" fx/namespace-name "-l" "miniforge.ai/readiness-check=true" "--ignore-not-found=true"
              "--grace-period=1" "--wait=true"]
             (:args (peek @calls))))
      (is (= "exec" (first (:args (peek (pop @calls)))))))
    (testing "given the delete refused, or never started → failed: none was deleted"
      (is (= [[:outcome/applied :outcome/failed] [:outcome/applied :outcome/failed]] (mapv cancelled [(fx/refusal "Forbidden") fx/unsent]))))
    (testing "given its answer lost, or its wait ending before the pods were gone → uncertain: one may still run"
      (is (= [[:outcome/applied :outcome/uncertain] [:outcome/applied :outcome/uncertain]]
             (mapv cancelled [lost (fx/failed-with "error: timed out waiting for the condition on pods/check-x")]))))))

(deftest ^{:stratum 1} test-calls-reach-only-the-pod-bound-to-the-target-uid
  (let [calls (atom [])]
    (protocol/exec! (provider calls healthy) fx/target probe-command)
    (is (some #(= ["exec" "-i" "-n" fx/namespace-name fx/pod] (take 5 (:args %))) @calls))))

(deftest ^{:stratum 1} test-ready-only-on-the-namespaces-own-mapped-isolation
  (let [observed #(:observed/ready? (protocol/observe (provider (atom []) (into [[["get" "namespace"] %1] [["get" "pod"] (fx/result 0 %2)]] healthy))
                                                      fx/target))
        dedicated (fx/labelled-read fx/uid "dedicated-kernel")]
    (testing "given a dedicated-kernel namespace and its pod Ready on the mapped RuntimeClass → ready"
      (is (true? (observed dedicated (fx/pod-json "dedicated-kernel" fx/kata "True")))))
    (testing "given a replacement pod labelled for the shared kernel, without the RuntimeClass → not ready"
      (is (false? (observed dedicated (fx/pod-json "shared-kernel" nil "True")))))
    (testing "given the right label on the wrong RuntimeClass, or a pod not Ready → not ready"
      (is (false? (observed dedicated (fx/pod-json "dedicated-kernel" nil "True"))))
      (is (false? (observed dedicated (fx/pod-json "dedicated-kernel" fx/kata "False")))))
    (testing "given a namespace with no isolation label, or one the settings do not map → not ready"
      (is (false? (observed (fx/unlabelled-read fx/uid) (fx/pod-json "dedicated-kernel" fx/kata "True"))))
      (is (false? (observed (fx/labelled-read fx/uid "unmapped") (fx/pod-json "unmapped" nil "True")))))
    (testing "given a namespace made under another profile, its pod Ready on the mapped RuntimeClass → not ready"
      (is (false? (observed (fx/profiled-read fx/uid fx/stale-profile) (fx/pod-json "dedicated-kernel" fx/kata "True")))))))

(deftest ^{:stratum 1} test-model-observation-preserves-identity-while-refusing-terminating-targets
  (let [namespace (fx/namespace-read fx/uid)
        pod (json/parse-string (fx/pod-json "dedicated-kernel" fx/kata "True") true)
        stamp "2026-12-15T12:00:00Z"]
    (doseq [terminating [:pod :namespace]]
      (let [ns-result (if (= :namespace terminating)
                        (update namespace :kubectl/out
                                #(-> (json/parse-string % true)
                                     (assoc-in [:items 1 :metadata :deletionTimestamp] stamp)
                                     json/generate-string))
                        namespace)
            pod-result (fx/result 0 (json/generate-string
                                     (cond-> pod (= :pod terminating) (assoc-in [:metadata :deletionTimestamp] stamp))))
            p (provider (atom []) (into [[["get" "namespace"] ns-result] [["get" "pod"] pod-result]] healthy))]
        (is (= {:observed/uid (:target/uid fx/target)
                :observed/generation fx/generation :observed/ready? false}
               (protocol/observe-model-target p fx/target 5000)))))))

(deftest ^{:stratum 1} test-model-observation-rechecks-namespace-after-reading-the-pod
  (let [r (atom 0)
        identity! cluster/namespace-identity
        p (provider (atom []) healthy)]
    (with-redefs [cluster/namespace-identity
                  (fn [run namespace]
                    (let [known (identity! run namespace)]
                      (cond-> known (= 2 (swap! r inc)) (assoc :namespace/terminating? true))))]
      (is (= {:observed/uid (:target/uid fx/target)
              :observed/generation fx/generation :observed/ready? false}
             (protocol/observe-model-target p fx/target 5000)))
      (is (= 2 @r)))))

(deftest ^{:stratum 1} test-observe-reports-the-labelled-generation-and-unreadable-namespaces
  (testing "given the namespace → its UID joined to the cluster's, and its labelled generation"
    (is (= {:observed/uid (:target/uid fx/target) :observed/generation fx/generation}
           (select-keys (protocol/observe (provider (atom []) healthy) fx/target) [:observed/uid :observed/generation]))))
  (testing "given a target with no UID yet → the UID joined to the cluster the read reached"
    (is (= (:target/uid fx/target) (:observed/uid (protocol/observe (provider (atom []) healthy) (assoc fx/target :target/uid nil))))))
  (testing "given the read reaching another cluster, or a UID naming none → cluster-mismatch, never an absent namespace"
    (is (= :anomalies.agent-environment-kubernetes/cluster-mismatch
           (anomaly/subtype (protocol/observe (provider (atom []) (into [[["get" "namespace"] elsewhere]] healthy)) fx/target))))
    (is (= :anomalies.agent-environment-kubernetes/cluster-mismatch
           (anomaly/subtype (protocol/observe (provider (atom []) healthy) unbound-target)))))
  (testing "given an unreachable API server → an anomaly, never an absent namespace"
    (is (= :anomalies.agent-environment-kubernetes/cluster-read-failed
           (anomaly/subtype (protocol/observe (provider (atom []) (into [[["get" "namespace"] fx/unreachable]] healthy)) fx/target))))))

(deftest ^{:stratum 1} test-calls-run-only-on-the-target-uid
  (testing "given the name recreated under another UID → refused, nothing runs"
    (let [calls (atom [])
          replaced (provider calls (into [[["get" "namespace"] (fx/namespace-read fx/other-uid)]] healthy))]
      (is (= :anomalies.agent-environment-kubernetes/target-missing (anomaly/subtype (protocol/exec! replaced fx/target probe-command))))
      (is (not (contains? (verbs calls) "exec")))))
  (testing "given an unreadable namespace → the read's anomaly, nothing runs"
    (let [calls (atom [])
          unreadable (provider calls (into [[["get" "namespace"] fx/unreachable]] healthy))]
      (is (= :anomalies.agent-environment-kubernetes/cluster-read-failed
             (anomaly/subtype (protocol/exec! unreadable fx/target probe-command))))
      (is (not (contains? (verbs calls) "exec")))))
  (testing "given a target with no UID, even with the name absent → refused"
    (let [calls (atom [])
          absent (provider calls (into [[["get" "namespace"] fx/absent-read]] healthy))]
      (is (= :anomalies.agent-environment-kubernetes/target-missing
             (anomaly/subtype (protocol/exec! absent (assoc fx/target :target/uid nil) probe-command))))
      (is (not (contains? (verbs calls) "exec"))))))

(deftest ^{:stratum 1} test-release-deletes-only-under-the-target-uid
  (let [deprovisioned #(outcomes (:deprovision/steps (protocol/deprovision! (provider %1 (into %2 healthy)) %3)))]
    (testing "given the namespace then absent → applied"
      (is (= [:outcome/applied] (deprovisioned (atom []) [[["get" "namespace"] fx/absent-read]] fx/target))))
    (testing "given it lingering after the wait → uncertain; a refused delete → failed"
      (is (= [:outcome/uncertain] (deprovisioned (atom []) [] fx/target)))
      (is (= [:outcome/failed] (deprovisioned (atom []) [[["delete"] (fx/refusal "Forbidden")]] fx/target))))
    (testing "given a target with no UID, or one naming no cluster → failed, and nothing is deleted by name"
      (doseq [target [(assoc fx/target :target/uid nil) unbound-target]]
        (let [calls (atom [])]
          (is (= [:outcome/failed] (deprovisioned calls [] target)))
          (is (not (contains? (verbs calls) "delete"))))))
    (testing "given the read reaching another cluster → failed, and no delete is sent"
      (let [calls (atom [])]
        (is (= [:outcome/failed] (deprovisioned calls [[["get" "namespace"] elsewhere]] fx/target)))
        (is (not (contains? (verbs calls) "delete")))))))

(deftest ^{:stratum 1} test-submit-before-returning-the-owned-readiness-wait
  (let [calls (atom [])
        runtime (provider calls (into [[["get" "namespace"] fx/absent-read]] healthy))
        verbs #(mapv (comp first :args) @calls)
        handle (protocol/start-provision! runtime fx/target fx/request)]
    (is (= ["config" "get" "create" "create" "create"] (verbs)))
    (is (not (realized? handle)))
    (is (= (:target/uid fx/target) (:provision/uid @handle)))
    (is (identical? @handle @handle))
    (is (= ["config" "get" "create" "create" "create" "wait" "get"] (verbs)))))

(deftest ^{:stratum 1} test-provision-binds-the-uid-to-the-cluster-and-records-the-profile
  (let [calls (atom [])
        runtime (provider calls (into [[["get" "namespace"] fx/absent-read]] healthy))
        provisioned (protocol/provision! runtime fx/target fx/request)
        namespace-create (some #(when (= "create" (first (:args %))) (json/parse-string (:stdin %))) @calls)]
    (is (= (:target/uid fx/target) (:provision/uid provisioned)))
    (is (= "Namespace" (get namespace-create "kind")))
    (is (= (handle/profile-hash (fx/settings) :isolation/dedicated-kernel)
           (kubernetes/expected-profile runtime :isolation/dedicated-kernel)
           (get-in namespace-create ["metadata" "annotations" handle/profile-annotation])))))

(deftest ^{:stratum 1} test-expected-profile-uses-the-configured-provider-without-probing
  (let [calls (atom [])
        make #(kubernetes/create-provider % (fx/provider-runner calls []))
        level :isolation/shared-kernel
        runtime (make serviced-settings)
        profile (kubernetes/expected-profile runtime level)
        changed (assoc-in serviced-settings [:kubernetes/services 0 :service/env "A_USER"] "other")]
    (is (re-matches #"[0-9a-f]{64}" profile))
    (is (= profile (handle/profile-hash serviced-settings level)))
    (is (not= profile (kubernetes/expected-profile (make changed) level)))
    (is (nil? (kubernetes/expected-profile runtime :isolation/unmapped)))
    (is (nil? (kubernetes/expected-profile runtime "shared-kernel")))
    (is (nil? (kubernetes/expected-profile {:settings serviced-settings} level)))
    (is (nil? (kubernetes/expected-profile (make {}) level)))
    (is (nil? (kubernetes/expected-profile (update runtime :settings dissoc :kubernetes/context) level)))
    (is (empty? @calls))))

(defn- ^{:stratum 1} recorded
  "The kubectl calls `operation` makes through a provider on a healthy
   cluster, with the deadlines `budget-ms` from just before and just after it."
  [budget-ms operation]
  (let [calls (atom [])
        provider (kubernetes/create-provider (fx/settings) (calls-recorded calls (fx/provider-runner (atom []) healthy)))
        earliest (kubectl/deadline-in budget-ms)]
    (operation provider)
    {:calls @calls :earliest earliest :latest (kubectl/deadline-in budget-ms)}))

(deftest ^{:stratum 1} test-pod-access-is-bound-before-the-pod
  (testing "given a healthy cluster → the namespace, then the provider's pod access in it, then the pod"
    (let [calls (atom [])]
      (protocol/provision! (provider calls (into [[["get" "namespace"] fx/absent-read]] healthy)) fx/target fx/request)
      (is (= ["Namespace" "RoleBinding" "Pod"] (created-kinds @calls)))))
  (testing "given the binding refused, or its answer lost → that step failed or uncertain, and no pod created"
    (doseq [[answer outcome] [[(fx/refusal "Forbidden") :outcome/failed] [fx/policy-refusal :outcome/failed] [lost :outcome/uncertain]]]
      (let [calls (atom [])
            run (fx/provider-runner calls healthy)
            runner (fn [settings args stdin] (if (binding-create? args stdin) answer (run settings args stdin)))
            provisioned (protocol/provision! (kubernetes/create-provider (fx/settings) runner) fx/target fx/request)]
        (is (= [:outcome/applied outcome] (outcomes (:provision/steps provisioned))))
        (is (= ["Namespace"] (created-kinds @calls)))))))

(deftest ^{:stratum 1} test-provision-step-outcomes
  (let [steps #(outcomes (:provision/steps (protocol/provision! (provider (atom []) (into % healthy)) fx/target fx/request)))]
    (testing "given the namespace, pod access and pod created and the pod ready → every step applied"
      (is (= [:outcome/applied :outcome/applied :outcome/applied :outcome/applied :outcome/applied] (steps []))))
    (testing "given the pod refused, as admission would → a partial provision"
      (is (= [:outcome/applied :outcome/applied :outcome/failed]
             (outcomes (:provision/steps (protocol/provision! (pod-create-answered healthy (fx/refusal "Forbidden")) fx/target fx/request))))))
    (testing "given a refused namespace create, or one that never started → failed"
      (is (= [:outcome/failed] (steps [[["create"] (fx/refusal "AlreadyExists")]])))
      (is (= [:outcome/failed] (steps [[["create"] fx/unsent]]))))
    (testing "given a lost answer → uncertain, even with the name then absent, since the request may still commit"
      (is (= [:outcome/uncertain] (steps [[["create"] lost] [["get" "namespace"] fx/absent-read]])))
      (is (= [:outcome/uncertain] (steps [[["create"] lost]]))))
    (testing "given the cluster's UID unreadable → failed, and nothing is created"
      (let [calls (atom [])
            provisioned (protocol/provision! (provider calls (into [[["get" "namespace"] fx/unreachable]] healthy)) fx/target fx/request)]
        (is (= {:provision/uid nil :provision/steps [{:step/name :step/namespace :step/outcome :outcome/failed}]} provisioned))
        (is (not (contains? (verbs calls) "create")))))))

(deftest ^{:stratum 1} test-a-lost-pod-create-is-uncertain-not-failed
  (let [result (protocol/provision! (pod-create-answered healthy lost) fx/target fx/request)]
    (is (= [:outcome/applied :outcome/applied :outcome/uncertain] (outcomes (:provision/steps result))))))

(deftest ^{:stratum 1} test-bound-workload-input
  (doseq [mode [:changed :expired :missing :slow :ok]]
    (let [now (java.time.Instant/parse "2026-12-31T00:00:00Z")
          clock (atom now)
          expires (.plusSeconds now 5)
          observed (atom [])
          deadlines (atom [])
          opened (atom false)
          input (atom nil)
          scripts (fx/provider-runner (atom []) healthy)
          run (fn [settings args data]
                (swap! deadlines conj (:kubernetes/deadline-nanos settings))
                (case (vec (take 2 args))
                  ["get" "pod"]
                  (let [uid (if (and @opened (= :changed mode)) "replacement" "original")
                        pod (json/parse-string (fx/pod-json "dedicated-kernel" fx/kata "True"))]
                    (swap! observed conj uid)
                    (fx/result 0 (json/generate-string (assoc-in pod ["metadata" "uid"] uid))))
                  ["exec" "-i"]
                  (do
                    (reset! opened true)
                    (when (= mode :expired) (reset! clock expires))
                    (let [argv (vec (rest (drop-while #(not= "--" %) args)))
                          child (.start (ProcessBuilder. ^java.util.List argv))
                          limits {:max-bytes 128 :deadline-ms 1500 :grace-ms 100}
                          result (process/awaited child data limits)]
                      (if (= 0 (:exit result))
                        (do (reset! input (:out result)) (fx/result 0 "ok"))
                        lost)))
                  (do
                    (when (= mode :slow) (reset! clock expires))
                    (scripts settings args data))))
          p (assoc (kubernetes/create-provider (fx/settings) run) :clock #(deref clock))
          target (assoc fx/target :target/workload-uid (when-not (= mode :missing) "original"))
          command (assoc probe-command :exec/argv ["cat"] :exec/stdin "sample")
          result (protocol/exec-on-workload! p target command expires)]
      (is (= (when (= mode :ok) "sample") @input))
      (is (= (contains? #{:changed :expired :ok} mode) @opened))
      (is (every? int? @deadlines))
      (is (<= (count (set @deadlines)) 1))
      (is (= (= mode :ok) (= 0 (:exec/exit result))))
      (when (= :changed mode) (is (= ["original" "replacement"] @observed))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-preflight-through-a-tunnel-reaches-the-runtime-and-node-checks
  (let [checks [["get" "--raw"] ["get" "runtimeclass"] ["get" "nodes"]]
        probe (fn [calls server tls-name]
                (protocol/probe (kubernetes/create-provider (fx/settings) (tunneled-runner calls server tls-name))
                                fx/request))]
    (testing "given a context that dials a tunnel and names the certificate's hostname → every check is pinned to both and passes"
      (let [calls (atom [])]
        (is (= [] (probe calls tunnel certificate-name)))
        (is (= (mapv #(vector tunnel certificate-name %) checks) @calls))))
    (testing "given a context with no separate hostname → the checks are pinned to the server alone and pass"
      (let [calls (atom [])]
        (is (= [] (probe calls fx/server nil)))
        (is (= (mapv #(vector fx/server nil %) checks) @calls))))))

(deftest ^{:stratum 2} test-calls-run-only-on-the-handles-cluster-and-profile
  (testing "given the read reaching another cluster, even one showing the same namespace UID → refused, nothing runs"
    (let [calls (atom [])
          same-uid-elsewhere (fx/result 0 (fx/listing fx/other-cluster-uid (fx/namespace-metadata fx/uid "dedicated-kernel" nil)))]
      (doseq [answer [elsewhere same-uid-elsewhere]
              result (file-calls (provider calls (into [[["get" "namespace"] answer]] healthy)))]
        (is (= :anomalies.agent-environment-kubernetes/cluster-mismatch (anomaly/subtype result))))
      (is (= [:outcome/failed :outcome/failed] (outcomes (:cancel/steps (protocol/cancel! (provider calls (into [[["get" "namespace"] elsewhere]] healthy)) fx/target)))))
      (is (not (contains? (verbs calls) "exec")))))
  (testing "given a UID naming no cluster → refused, nothing runs"
    (let [calls (atom [])]
      (is (= :anomalies.agent-environment-kubernetes/cluster-mismatch
             (anomaly/subtype (protocol/exec! (provider calls healthy) unbound-target probe-command))))
      (is (not (contains? (verbs calls) "exec")))))
  (testing "given the namespace made under another profile, or recording none → exec and file calls refused, nothing runs"
    (let [calls (atom [])]
      (doseq [answer [(fx/profiled-read fx/uid fx/stale-profile) (fx/unlabelled-read fx/uid)]
              result (file-calls (provider calls (into [[["get" "namespace"] answer]] healthy)))]
        (is (= :anomalies.agent-environment-kubernetes/profile-changed (anomaly/subtype result))))
      (is (not (contains? (verbs calls) "exec")))))
  (testing "given the namespace made under another profile → a cancel still stops its work"
    (is (= [:outcome/applied :outcome/applied]
           (outcomes (:cancel/steps (protocol/cancel! (provider (atom []) (into [[["get" "namespace"] (fx/profiled-read fx/uid fx/stale-profile)]] healthy))
                                                      fx/target)))))))

(deftest ^{:stratum 2} test-a-call-whose-end-kubectl-did-not-see-may-still-run
  (testing "given the dispatched call timing out, interrupted or overflowing → each failure marked"
    (doseq [failure unseen-failures
            result (file-calls (provider (atom []) (into [[["exec"] failure]] healthy)))]
      (is (marked? result) (anomaly/subtype failure))))
  (testing "given kubectl never starting for the call → not marked"
    (doseq [result (file-calls (provider (atom []) (into [[["exec"] never-started]] healthy)))]
      (is (anomaly/anomaly? result))
      (is (not (marked? result))))))

(deftest ^{:stratum 2} test-a-failure-before-dispatch-is-never-marked
  (testing "given the namespace check timing out before the call → not marked, and nothing sent into the pod"
    (let [calls (atom [])]
      (doseq [result (file-calls (provider calls (into [[["get" "namespace"] (first unseen-failures)]] healthy)))]
        (is (anomaly/anomaly? result))
        (is (not (marked? result))))
      (is (not (contains? (verbs calls) "exec")))))
  (testing "given a refused path or a command that exited nonzero → not marked"
    (is (not (marked? (protocol/read-file (provider (atom []) healthy) fx/target "/etc/passwd"))))
    (is (not (marked? (protocol/read-file (provider (atom []) (into [[["exec"] (fx/remote-exit 1 "")]] healthy))
                                          fx/target "/work/out.txt"))))))

(deftest ^{:stratum 2} test-an-exit-kubectl-did-not-report-may-still-run
  (testing "given the stream dropping, or the closing line spoofed before a drop → each call marked, status unknown"
    (doseq [answer [dropped-stream spoofed-exit-line]
            result (file-calls (provider (atom []) (into [[["exec"] answer]] healthy)))]
      (is (marked? result))
      (is (= :anomalies.agent-environment-kubernetes/exec-status-unknown (anomaly/subtype result)))))
  (testing "given the command's own nonzero exit → its exit and stderr, kubectl's line removed, not marked"
    (is (= {:exec/exit 2 :exec/stdout "" :exec/stderr "err"}
           (protocol/exec! (provider (atom []) (into [[["exec"] (fx/remote-exit 2 "err")]] healthy)) fx/target probe-command)))))

(deftest ^{:stratum 2} test-every-call-of-an-operation-reaches-one-api-server
  (testing "given the context retargeted between the cluster read and the creates → every call still reaches the first server"
    (let [calls (atom [])
          provisioned (protocol/provision! (kubernetes/create-provider (fx/settings) (retargeting-runner calls)) fx/target fx/request)]
      (is (= (:target/uid fx/target) (:provision/uid provisioned)))
      (is (= (mapv #(vector fx/server "a.cluster.example" %) ["get" "create" "create" "create" "wait" "get"])
             @calls))))
  (testing "given a kubeconfig naming no server → refused before any cluster call"
    (let [calls (atom [])
          unresolved (provider calls (into [[["config" "view"] (fx/result 0 "")]] healthy))]
      (is (= :anomalies.agent-environment-kubernetes/server-unresolved (anomaly/subtype (protocol/exec! unresolved fx/target probe-command))))
      (is (= #{"config"} (verbs calls))))))

(deftest ^{:stratum 2} test-an-acquire-waits-for-every-declared-service
  (let [provisioned #(protocol/provision! (serviced (into [[["get" "pod"] %]] healthy)) fx/target fx/request)
        steps #(outcomes (:provision/steps (provisioned %)))
        applied :outcome/applied
        failed :outcome/failed]
    (testing "given the workload and both services ready → a step per service, every step applied"
      (is (= [:step/namespace :step/pod-access :step/workload :step/workload-ready :service-ready/db :service-ready/cache :step/pod-ready]
             (mapv :step/name (:provision/steps (provisioned (serviced-pod "True" {"workload" true "db" true "cache" true}))))))
      (is (= [applied applied applied applied applied applied applied] (steps (serviced-pod "True" {"workload" true "db" true "cache" true})))))
    (testing "given a service that never passes its probe → its step and the pod's failed, the others applied"
      (is (= [applied applied applied applied applied failed failed] (steps (serviced-pod "False" {"workload" true "db" true "cache" false})))))
    (testing "given every container ready but a readiness gate holding the pod not Ready → the pod step failed"
      (is (= [applied applied applied applied applied applied failed] (steps (serviced-pod "False" {"workload" true "db" true "cache" true})))))
    (testing "given every container ready but the pod off the mapped RuntimeClass → the workload step failed"
      (is (= [applied applied applied failed applied applied applied]
             (steps (fx/result 0 (fx/pod-json "dedicated-kernel" nil "True" {"workload" true "db" true "cache" true}))))))
    (testing "given a Running pod whose containers report no status, or a pod that cannot be read → every readiness step failed"
      (is (= [applied applied applied failed failed failed failed] (steps (serviced-pod "False" {}))))
      (is (= [applied applied applied failed failed failed failed] (steps fx/unreachable))))))

(deftest ^{:stratum 2} test-an-acquire-and-a-release-each-end-within-one-deadline
  (let [{:kubernetes/keys [ready-timeout-seconds delete-timeout-seconds command-timeout-ms]} (fx/settings)
        acquired (recorded (+ (* 1000 ready-timeout-seconds) command-timeout-ms) #(protocol/provision! % fx/target fx/request))
        released (recorded (+ (* 1000 delete-timeout-seconds) command-timeout-ms) #(protocol/deprovision! % fx/target))
        executed (recorded command-timeout-ms #(protocol/exec! % fx/target probe-command))]
    (testing "given an acquire → a wait bounded by the ready timeout, and every call sharing one deadline set at its start"
      (is (= [["wait" "--for=condition=Ready" (str "pod/" fx/pod) "-n" fx/namespace-name (str "--timeout=" ready-timeout-seconds "s")]]
             (filter #(= "wait" (first %)) (map :args (:calls acquired)))))
      (is (one-deadline? acquired)))
    (testing "given a release → every call sharing one deadline on the delete timeout"
      (is (one-deadline? released)))
    (testing "given an exec → each call bounded on its own, with no operation deadline"
      (is (every? (comp nil? :deadline) (:calls executed))))))

(deftest ^{:stratum 2} test-observe-requires-every-declared-service
  (let [read (fx/result 0 (fx/listing fx/cluster-uid (fx/namespace-metadata fx/uid "dedicated-kernel" (handle/profile-hash serviced-settings :isolation/dedicated-kernel))))
        ready? #(:observed/ready? (protocol/observe (serviced (into [[["get" "namespace"] read] [["get" "pod"] %]] healthy)) fx/target))]
    (testing "given the pod Ready with every declared service's container ready → ready"
      (is (true? (ready? (serviced-pod "True" {"workload" true "db" true "cache" true})))))
    (testing "given a declared service's container not ready, or not listed → not ready, even with the pod Ready"
      (is (false? (ready? (serviced-pod "True" {"workload" true "db" true "cache" false}))))
      (is (false? (ready? (serviced-pod "True" {"workload" true "db" true})))))
    (testing "given every declared service ready but no workload container → not ready"
      (is (false? (ready? (serviced-pod "True" {"db" true "cache" true})))))))

(deftest ^{:stratum 2} test-only-the-exact-workload-create-can-supply-a-pod-uid
  (let [settings (fx/settings)
        runtime (get-in settings [:kubernetes/runtimes (:environment/isolation fx/request)])
        placed (assoc fx/target :target/uid fx/uid)
        uid (str (random-uuid))
        created (assoc-in (manifests/pod-manifest settings runtime placed fx/request (java.time.Instant/now)) [:metadata :uid] uid)
        retained-pod-uid #(:provision/workload-uid (provision-observing % uid))
        original (provision-observing created uid)
        replaced (provision-observing created fx/other-uid)]
    (is (= uid (:provision/workload-uid original) (:provision/workload-uid replaced)))
    (is (every? #{:outcome/applied} (outcomes (:provision/steps original))))
    (is (= :outcome/failed (last (outcomes (:provision/steps replaced)))))
    (doseq [path [[:apiVersion] [:kind] [:metadata :name] [:metadata :namespace]
                  [:metadata :ownerReferences 0 :uid] [:metadata :ownerReferences 0 :controller]
                  [:metadata :labels "miniforge.ai/run-id"] [:metadata :labels "miniforge.ai/lease-generation"]
                  [:metadata :deletionTimestamp]]]
      (is (nil? (retained-pod-uid (assoc-in created path fx/other-uid))) (str path)))
    (doseq [invalid [nil "" " " false "foreign/uid"]]
      (is (nil? (retained-pod-uid (assoc-in created [:metadata :uid] invalid)))))))
