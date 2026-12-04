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
(ns ai.miniforge.agent-environment-kubernetes.kind-conformance-test
  "Runs the Kubernetes provider against a real local kind cluster through
   `bb test:kind`. Set MINIFORGE_KIND_CONTEXT to a context whose name starts
   with `kind-` and MINIFORGE_KIND_KUBECONFIG to a kubeconfig file holding
   it. Any other context, or no dedicated file, is refused before a cluster
   call, so this never reads the operator's default kubeconfig or reaches a
   shared cluster; unconfigured, it fails rather than passing."
  (:require
   [ai.miniforge.agent-environment-kubernetes.interface :as kubernetes]
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-environment.interface.protocol :as protocol]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} context-env "MINIFORGE_KIND_CONTEXT")

(def ^{:stratum 0} kubeconfig-env
  "The required kubeconfig file holding that context. A `kind-*` name alone
   does not show the cluster is local, so the default kubeconfig is never used."
  "MINIFORGE_KIND_KUBECONFIG")

(def ^{:stratum 0} absent-runtime-class
  "A RuntimeClass no kind cluster installs: the dedicated-kernel stand-in."
  "kata")

(def ^{:stratum 0} ready-attempts
  "Readiness polls before giving up: an image pull on a cold kind node."
  90)

(def ^{:stratum 0} ready-interval-ms
  "Pause between readiness polls; with `ready-attempts`, three minutes."
  2000)

(def ^{:stratum 0} admission-refusal
  "What the API server prints when admission refuses a pod."
  {:kubectl/exit 1 :kubectl/out "" :kubectl/err "Error from server (Forbidden): refused by the test"})

(def ^{:stratum 0} small-limits
  {:limits/cpu-millicores 100 :limits/memory-mib 64 :limits/ephemeral-storage-mib 64})

(defn- ^{:stratum 0} polled
  "Call `poll` until `done?` holds for its answer or `attempts` run out,
   `interval-ms` apart. Real pods start asynchronously; this is the one
   place these tests wait."
  [attempts interval-ms done? poll]
  (loop [n attempts]
    (let [r (poll)]
      (if (or (done? r) (zero? n))
        r
        (do (Thread/sleep (long interval-ms)) (recur (dec n)))))))

(def ^{:stratum 0} spawn-timeout-ms
  "Deadline for an exec that leaves a background process behind: kubectl
   exec does not return while it lives, so the call is cut here once the
   process is started."
  5000)

(defn- ^{:stratum 0} live-command
  "A command exiting 0 only while the pid recorded in `file` names a running
   process. A killed orphan stays a zombie under the keep-alive, which does
   not reap, so `kill -0` alone would count it alive."
  [file]
  (str "s=$(cat /proc/$(cat " file ")/stat 2>/dev/null) || exit 1; set -- ${s##*) }; [ \"$1\" != Z ]"))

(defn- ^{:stratum 0} configured?
  [ctx config-file]
  (boolean (and ctx (str/starts-with? ctx "kind-") (not (str/blank? config-file)))))

(defn- ^{:stratum 0} forced-target
  "A target outside the lifecycle, for a provision forced past preflight."
  []
  {:target/namespace (str "mf-env-kind-" (subs (str (random-uuid)) 0 8)) :target/uid nil :target/generation 1})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} refusing-pods
  "Real kubectl, except that creating a Pod is refused, as admission would."
  [settings args stdin]
  (if (and (= "create" (first args)) (str/includes? (str stdin) "\"kind\":\"Pod\""))
    admission-refusal
    (kubernetes/kubectl-run settings args stdin)))

(defn- ^{:stratum 1} await-ready
  "Poll a readiness thunk until ready or out of attempts."
  [poll]
  (polled ready-attempts ready-interval-ms :readiness/ready? poll))

(def ^{:stratum 1} context (System/getenv context-env))

(def ^{:stratum 1} kubeconfig (System/getenv kubeconfig-env))

(defn- ^{:stratum 1} dedicated-request []
  {:environment/isolation :isolation/dedicated-kernel
   :environment/limits small-limits
   :environment/tenant-id (random-uuid)
   :environment/run-id (random-uuid)
   :environment/task-id (random-uuid)})

(defn- ^{:stratum 1} shared-request []
  {:environment/isolation :isolation/shared-kernel
   :environment/limits small-limits
   :environment/tenant-id (random-uuid)
   :environment/run-id (random-uuid)
   :environment/task-id (random-uuid)})

(defn- ^{:stratum 1} settings
  "Shipped defaults on context `ctx` in `config-file`, with a dedicated
   kernel mapped to a RuntimeClass kind does not install."
  [ctx config-file]
  (-> (kubernetes/default-settings)
      (assoc :kubernetes/context ctx)
      (assoc :kubernetes/kubeconfig config-file)
      (assoc-in [:kubernetes/runtimes :isolation/dedicated-kernel]
                {:runtime/class absent-runtime-class :runtime/node-selector {}})))

(defn- ^{:stratum 1} await-observed
  "Poll `observe` until the target is ready or out of attempts."
  [provider target]
  (polled ready-attempts ready-interval-ms :observed/ready? #(protocol/observe provider target)))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-kind-context-is-configured
  (is (configured? context kubeconfig)
      (str "set " context-env " to a kind-* context and " kubeconfig-env " to the kubeconfig file holding it")))

(deftest ^{:stratum 2} test-provider-passes-the-contract-suite-on-kind
  (when (configured? context kubeconfig)
    (let [results (env/run-conformance {:make-provider #(kubernetes/create-provider (settings context kubeconfig))
                                        :make-partial-provider #(kubernetes/create-provider (settings context kubeconfig) refusing-pods)
                                        :await-ready await-ready})]
      (is (some #(= :check/cleanup-confirmed (:check/id %)) results) "the suite reports a cleanup verdict")
      (doseq [{:check/keys [id outcome detail]} results]
        (is (= :check/passed outcome) (str id " " detail))))))

(deftest ^{:stratum 2} test-dedicated-kernel-never-falls-back-to-the-node-default
  (when (configured? context kubeconfig)
    (let [provider (kubernetes/create-provider (settings context kubeconfig))
          request (dedicated-request)
          target (forced-target)]
      (testing "given no installed RuntimeClass → preflight refuses"
        (is (= [:anomalies.agent-environment-kubernetes/runtime-class-missing] (protocol/probe provider request))))
      (testing "given a provision forced past preflight → the API refuses the pod; nothing runs on runc"
        (let [provisioned (protocol/provision! provider target request)
              cleanup (protocol/deprovision! provider (assoc target :target/uid (:provision/uid provisioned)))]
          (is (= [:outcome/applied :outcome/failed] (mapv :step/outcome (:provision/steps provisioned))))
          (is (= [:outcome/applied] (mapv :step/outcome (:deprovision/steps cleanup)))))))))

(deftest ^{:stratum 2} test-a-recreated-namespace-is-never-deleted-as-the-old-one
  (when (configured? context kubeconfig)
    (let [provider (kubernetes/create-provider (settings context kubeconfig))
          target (forced-target)
          first-uid (:provision/uid (protocol/provision! provider target (dedicated-request)))
          _ (protocol/deprovision! provider (assoc target :target/uid first-uid))
          second-uid (:provision/uid (protocol/provision! provider target (dedicated-request)))
          stale (protocol/deprovision! provider (assoc target :target/uid first-uid))
          still-there (protocol/observe provider target)]
      (testing "given the name recreated → a release under the old UID leaves the newcomer"
        (is (not= first-uid second-uid))
        (is (= [:outcome/applied] (mapv :step/outcome (:deprovision/steps stale))))
        (is (= second-uid (:observed/uid still-there))))
      (protocol/deprovision! provider (assoc target :target/uid second-uid)))))

(deftest ^{:stratum 2} test-cancel-stops-orphans-and-oddly-named-processes
  (when (configured? context kubeconfig)
    (let [provider (kubernetes/create-provider (settings context kubeconfig))
          target (forced-target)
          uid (:provision/uid (protocol/provision! provider target (shared-request)))
          leased (assoc target :target/uid uid)
          run! #(protocol/exec! provider leased {:exec/argv ["sh" "-c" %] :exec/timeout-ms 30000})
          spawn! #(protocol/exec! provider leased {:exec/argv ["sh" "-c" %] :exec/timeout-ms spawn-timeout-ms})
          gone? #(not= 0 (:exec/exit (run! (live-command %))))]
      (try
        (await-observed provider leased)
        (spawn! "sleep 300 & echo $! > /tmp/orphan.pid")
        (protocol/write-file! provider leased "/tmp/w) Z x" "#!/bin/sh\necho $$ > /tmp/named.pid\nwhile :; do sleep 1; done\n")
        (spawn! "chmod +x '/tmp/w) Z x' && ('/tmp/w) Z x' &) && until [ -s /tmp/named.pid ]; do sleep 0.1; done")
        (testing "given both started → both running before the cancel"
          (is (not (gone? "/tmp/orphan.pid")))
          (is (not (gone? "/tmp/named.pid"))))
        (testing "given an orphan reparented to PID 1 and a process named `w) Z x` → both stopped, cancel applied"
          (is (= [:outcome/applied] (mapv :step/outcome (:cancel/steps (protocol/cancel! provider leased)))))
          (is (gone? "/tmp/orphan.pid"))
          (is (gone? "/tmp/named.pid")))
        (finally (protocol/deprovision! provider leased))))))

(deftest ^{:stratum 2} test-file-calls-stay-in-the-scratch-volumes
  (when (configured? context kubeconfig)
    (let [provider (kubernetes/create-provider (settings context kubeconfig))
          target (forced-target)
          uid (:provision/uid (protocol/provision! provider target (shared-request)))
          leased (assoc target :target/uid uid)
          plant {:exec/argv ["sh" "-c" "ln -s /etc/hostname /work/link && ln -s /etc /work/etcdir"] :exec/timeout-ms 30000}]
      (try
        (await-observed provider leased)
        (is (= 0 (:exec/exit (protocol/exec! provider leased plant))))
        (testing "given a plain path in /work → written and read back"
          (is (= {:file/path "/work/out.txt"} (protocol/write-file! provider leased "/work/out.txt" "inside")))
          (is (= "inside" (protocol/read-file provider leased "/work/out.txt"))))
        (testing "given symlinks planted in /work → a read or write through them is refused in the container"
          (is (= :anomalies.agent-environment-kubernetes/path-escapes-scratch
                 (anomaly/subtype (protocol/read-file provider leased "/work/link"))))
          (is (= :anomalies.agent-environment-kubernetes/path-escapes-scratch
                 (anomaly/subtype (protocol/write-file! provider leased "/work/etcdir/planted" "x"))))
          (is (= :anomalies.agent-environment-kubernetes/path-escapes-scratch
                 (anomaly/subtype (protocol/write-file! provider leased "/work/link" "x")))))
        (testing "given a new directory under a symlinked parent → refused before any directory is made"
          (is (= :anomalies.agent-environment-kubernetes/path-escapes-scratch
                 (anomaly/subtype (protocol/write-file! provider leased "/work/etcdir/new/planted" "x"))))
          (is (= 0 (:exec/exit (protocol/exec! provider leased {:exec/argv ["sh" "-c" "[ ! -e /etc/new ]"] :exec/timeout-ms 30000})))))
        (finally (protocol/deprovision! provider leased))))))
