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
(ns ai.miniforge.agent-environment-kubernetes.fixtures
  "Settings, targets, requests and a scripted kubectl for provider tests."
  (:require
   [ai.miniforge.agent-environment-kubernetes.interface :as kubernetes]
   [cheshire.core :as json]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} kata "kata-test")

(def ^{:stratum 0} kata-nodes {"sandbox.example/kata" "true"})

(def ^{:stratum 0} uid "ns-uid-1")

(def ^{:stratum 0} cluster-uid "The UID of the fixture cluster's kube-system namespace." "cluster-uid-1")

(def ^{:stratum 0} stale-profile
  "A profile hash other than the one any fixture settings give: a namespace
   made under older settings."
  "stale-profile")

(def ^{:stratum 0} other-uid
  "The UID of a namespace recreated under the environment's name."
  "ns-uid-2")

(def ^{:stratum 0} namespace-name "mf-env-0123456789abcdef01234567")

(def ^{:stratum 0} generation 1)

(def ^{:stratum 0} delete-timeout-seconds 5)

(def ^{:stratum 0} request
  {:environment/tenant-id #uuid "00000000-0000-0000-0000-00000000000a"
   :environment/run-id #uuid "00000000-0000-0000-0000-00000000000b"
   :environment/task-id #uuid "00000000-0000-0000-0000-00000000000c"
   :environment/isolation :isolation/dedicated-kernel
   :environment/limits {:limits/cpu-millicores 500 :limits/memory-mib 512 :limits/ephemeral-storage-mib 1024}})

(defn ^{:stratum 0} result [exit out] {:kubectl/exit exit :kubectl/out out :kubectl/err ""})

(defn ^{:stratum 0} remote-exit
  "What kubectl exec returns when the command itself exited with nonzero
   `exit`, its stderr `err`: kubectl appends its own closing line."
  [exit err]
  {:kubectl/exit exit :kubectl/out "" :kubectl/err (str err "command terminated with exit code " exit "\n")})

(defn ^{:stratum 0} failed-with
  "A kubectl call that exited nonzero with `err`."
  [err]
  {:kubectl/exit 1 :kubectl/out "" :kubectl/err err})

(def ^{:stratum 0} pod
  "The workload pod's name for the fixture namespace UID."
  "workload-ns-uid-1")

(defn ^{:stratum 0} namespace-json
  "What `kubectl get namespace -o json` prints for a namespace with `ns-uid`
   labelled with lease `gen`, and with `isolation` when given."
  ([ns-uid gen] (namespace-json ns-uid gen nil))
  ([ns-uid gen isolation]
   (let [labels (cond-> {:miniforge.ai/lease-generation (str gen)} isolation (assoc :miniforge.ai/isolation isolation))]
     (json/generate-string {:metadata {:uid ns-uid :labels labels}}))))

(defn ^{:stratum 0} pod-json
  "What `kubectl get pod -o json` prints for a pod labelled `isolation` on
   `runtime-class` whose Ready condition has `ready`."
  [isolation runtime-class ready]
  (json/generate-string {:metadata {:labels {:miniforge.ai/isolation isolation}}
                         :spec (cond-> {} runtime-class (assoc :runtimeClassName runtime-class))
                         :status {:phase "Running" :conditions [{:type "Ready" :status ready}]}}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} scripted
  "A runner answering by the first kubectl argument words; unmatched calls
   succeed with no output. Records every call in `calls`."
  [calls answers]
  (fn [args stdin]
    (swap! calls conj {:args args :stdin stdin})
    (or (some (fn [[prefix answer]] (when (= prefix (take (count prefix) args)) answer)) answers)
        (result 0 ""))))

(def ^{:stratum 1} not-found (failed-with "Error from server (NotFound): namespaces \"x\" not found"))

(def ^{:stratum 1} absent-read
  "What `get namespace --ignore-not-found` answers for a namespace that does not exist."
  (result 0 ""))

(def ^{:stratum 1} unreachable
  "What kubectl prints when it cannot reach the API server at all."
  (failed-with "Unable to connect to the server: dial tcp 127.0.0.1:6443: connect: connection refused"))

(defn ^{:stratum 1} refusal [reason] (failed-with (str "Error from server (" reason "): refused")))

(def ^{:stratum 1} target
  {:target/namespace namespace-name :target/uid uid :target/generation generation})

(defn ^{:stratum 1} namespace-read
  "A `get namespace` answer showing `ns-uid` at the fixture generation."
  [ns-uid]
  (result 0 (namespace-json ns-uid generation)))

(defn ^{:stratum 1} labelled-read
  "A `get namespace` answer showing `ns-uid` provisioned for `isolation`."
  [ns-uid isolation]
  (result 0 (namespace-json ns-uid generation isolation)))

(defn ^{:stratum 1} settings
  "Defaults plus a test context, with `:isolation/dedicated-kernel` mapped
   to the `kata` RuntimeClass on `kata-nodes`."
  []
  (-> (kubernetes/default-settings)
      (assoc :kubernetes/context "kind-test")
      (assoc-in [:kubernetes/runtimes :isolation/dedicated-kernel]
                {:runtime/class kata :runtime/node-selector kata-nodes})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} provider-runner
  "A provider's `(runner settings args stdin)` over `scripted`."
  [calls answers]
  (let [run (scripted calls answers)]
    (fn [_settings args stdin] (run args stdin))))
