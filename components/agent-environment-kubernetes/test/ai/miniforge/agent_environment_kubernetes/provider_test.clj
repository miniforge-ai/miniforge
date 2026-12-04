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
   [ai.miniforge.agent-environment-kubernetes.fixtures :as fx]
   [ai.miniforge.agent-environment-kubernetes.interface :as kubernetes]
   [ai.miniforge.agent-environment.interface.protocol :as protocol]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} read-only "sh: can't create /work/report.txt: Read-only file system")

(def ^{:stratum 0} probe-command {:exec/argv ["true"] :exec/timeout-ms 1000})

(def ^{:stratum 0} lost
  "A runner answer for a kubectl call that outlived its deadline."
  (anomaly/anomaly :timeout "kubectl deadline" {}))

(def ^{:stratum 0} healthy
  [[["get" "--raw"] (fx/result 0 "ok")]
   [["get" "runtimeclass"] (fx/result 0 "runtimeclass.node.k8s.io/kata-test")]
   [["get" "nodes"] (fx/result 0 "node/sandbox-1")]
   [["get" "namespace"] (fx/namespace-read fx/uid)]
   [["create"] (fx/namespace-read fx/uid)]])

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

(defn- ^{:stratum 0} marked? [result] (true? (get-in result [:anomaly/data :call/may-still-run?])))

(defn- ^{:stratum 0} provider
  [calls answers]
  (kubernetes/create-provider (fx/settings) (fx/provider-runner calls answers)))

(defn- ^{:stratum 0} outcomes [steps] (mapv :step/outcome steps))

(defn- ^{:stratum 0} verbs [calls] (set (map (comp first :args) @calls)))

(defn- ^{:stratum 0} pod-create?
  "True for the call creating the workload pod; the namespace create sends
   the same arguments, so only the manifest body tells them apart."
  [args stdin]
  (and (= "create" (first args)) (str/includes? (str stdin) "\"kind\":\"Pod\"")))

(deftest ^{:stratum 0} test-create-provider-refuses-invalid-settings
  (is (= :anomalies.agent-environment-kubernetes/invalid-settings
         (anomaly/subtype (kubernetes/create-provider (kubernetes/default-settings))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} file-calls
  "Exec, write and read through `p` on the fixture target."
  [p]
  [(protocol/exec! p fx/target probe-command)
   (protocol/write-file! p fx/target "/work/out.txt" "text")
   (protocol/read-file p fx/target "/work/out.txt")])

(defn- ^{:stratum 1} pod-create-answered
  "A provider over `answers` whose pod create answers `answer` instead."
  [answers answer]
  (let [run (fx/provider-runner (atom []) answers)
        runner (fn [settings args stdin] (if (pod-create? args stdin) answer (run settings args stdin)))]
    (kubernetes/create-provider (fx/settings) runner)))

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
  (let [cancel-with #(protocol/cancel! (provider (atom []) (into [[["exec"] %]] healthy)) fx/target)]
    (testing "given nothing left, something left, or the script failing"
      (is (= [:outcome/applied] (outcomes (:cancel/steps (cancel-with (fx/result 0 ""))))))
      (is (= [:outcome/uncertain] (outcomes (:cancel/steps (cancel-with (fx/remote-exit 3 ""))))))
      (is (= [:outcome/failed] (outcomes (:cancel/steps (cancel-with (fx/remote-exit 1 "")))))))
    (testing "given kubectl ending without reporting the script's exit → uncertain, the signal may have gone out"
      (is (= [:outcome/uncertain] (outcomes (:cancel/steps (cancel-with dropped-stream))))))
    (testing "given the call sent but its answer lost → uncertain, the signal may have gone out"
      (is (= [:outcome/uncertain] (outcomes (:cancel/steps (cancel-with lost))))))
    (testing "given a refusal before dispatch → failed, nothing was sent"
      (is (= [:outcome/failed]
             (outcomes (:cancel/steps (protocol/cancel! (provider (atom []) (into [[["get" "namespace"] (fx/namespace-read fx/other-uid)]] healthy))
                                                        fx/target))))))))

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
      (is (false? (observed (fx/namespace-read fx/uid) (fx/pod-json "dedicated-kernel" fx/kata "True"))))
      (is (false? (observed (fx/labelled-read fx/uid "unmapped") (fx/pod-json "unmapped" nil "True")))))))

(deftest ^{:stratum 1} test-observe-reports-the-labelled-generation-and-unreadable-namespaces
  (testing "given the namespace → its UID and labelled generation"
    (is (= {:observed/uid fx/uid :observed/generation fx/generation}
           (select-keys (protocol/observe (provider (atom []) healthy) fx/target) [:observed/uid :observed/generation]))))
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
    (testing "given a target with no UID → failed, and nothing is deleted by name"
      (let [calls (atom [])]
        (is (= [:outcome/failed] (deprovisioned calls [] (assoc fx/target :target/uid nil))))
        (is (not (contains? (verbs calls) "delete")))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-provision-step-outcomes
  (let [steps #(outcomes (:provision/steps (protocol/provision! (provider (atom []) (into % healthy)) fx/target fx/request)))]
    (testing "given the namespace and pod created → both applied"
      (is (= [:outcome/applied :outcome/applied] (steps []))))
    (testing "given the pod refused, as admission would → a partial provision"
      (is (= [:outcome/applied :outcome/failed]
             (outcomes (:provision/steps (protocol/provision! (pod-create-answered healthy (fx/refusal "Forbidden")) fx/target fx/request))))))
    (testing "given a refused namespace create → failed"
      (is (= [:outcome/failed] (steps [[["create"] (fx/refusal "AlreadyExists")]]))))
    (testing "given a lost answer → uncertain, even with the name then absent, since the request may still commit"
      (is (= [:outcome/uncertain] (steps [[["create"] lost] [["get" "namespace"] fx/absent-read]])))
      (is (= [:outcome/uncertain] (steps [[["create"] lost]])))
      (is (= [:outcome/uncertain] (steps [[["create"] lost] [["get" "namespace"] fx/unreachable]]))))))

(deftest ^{:stratum 2} test-a-lost-pod-create-is-uncertain-not-failed
  (let [result (protocol/provision! (pod-create-answered healthy lost) fx/target fx/request)]
    (is (= [:outcome/applied :outcome/uncertain] (outcomes (:provision/steps result))))))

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
