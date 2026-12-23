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
(ns ai.miniforge.agent-environment-kubernetes.access
  "Installing the provider account's access: the policies and grants in
   `provider-rbac.yaml`, and the placement parameter its pod policy reads,
   derived from the runtime settings the provider builds its pods from,
   with each RuntimeClass's own scheduling merged in as the API server
   merges it into a pod. Cluster calls go through a `run` port shaped like
   the provider's; failures are data."
  (:require
   [ai.miniforge.agent-environment-kubernetes.cluster :as cluster]
   [ai.miniforge.agent-environment-kubernetes.enforcement :as enforcement]
   [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
   [ai.miniforge.agent-environment-kubernetes.messages :as msg]
   [ai.miniforge.agent-environment-kubernetes.step :as step]
   [ai.miniforge.agent-environment-kubernetes.worker-policy :as policy]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.content-hash.interface :as content-hash]
   [cheshire.core :as json]
   [clojure.java.io :as io]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} rbac-resource "config/agent-environment-kubernetes/provider-rbac.yaml")

(def ^{:stratum 0} max-lease-entry
  "The parameter entry naming the longest deadline a keyed workload may carry."
  "room.max-lease-seconds")

(def ^{:stratum 0} parameter-name
  "The ConfigMap the pod policy's binding names as its parameter."
  "miniforge-agent-environment-provider-placement")

(def ^{:stratum 0} install-step-label "miniforge.ai/install-step")

(def ^{:stratum 0} policies
  "The admission policies in `provider-rbac.yaml`, each bound by a binding of the same name."
  ["miniforge-agent-environment-provider"
   "miniforge-agent-environment-provider-pods"
   "miniforge-agent-environment-worker-egress"
   "miniforge-agent-environment-provider-rolebindings"
   "miniforge-agent-environment-check-pods"
   "miniforge-agent-environment-room-pods"
   "miniforge-agent-environment-room-objects"])

(def ^{:stratum 0} minimum-server
  "The oldest Kubernetes `[major minor]` the install accepts: the first to
   serve ValidatingAdmissionPolicy v1. Each policy reads `object` untyped,
   so a field named like a CEL keyword, such as a subject's `namespace`,
   is read by its own name on every version from this one."
  [1 30])

(defn ^{:stratum 0} server-version
  "`[major minor]` of the API server from `kubectl version -o json`, digits
   only, since a managed cluster can print a minor such as `30+`; nil when
   the output names no server version."
  [out]
  (let [{:keys [major minor]} (:serverVersion (json/parse-string out true))
        number #(some-> (re-find #"^[0-9]+" (str %)) parse-long)]
    (when (and (number major) (number minor))
      [(number major) (number minor)])))

(defn ^{:stratum 0} called
  "A step's failure from one kubectl call's `result`: nil when it succeeded."
  [result]
  (when-not (cluster/ok? result) result))

(defn ^{:stratum 0} performed
  "Run `steps`, each `[step-name f]` whose `(f)` returns nil when the step
   succeeded or else its failure, stopping at the first failure.
   `{:install/steps [...]}`, with `:install/failure` holding that failure."
  [steps]
  (reduce (fn [install [step-name f]]
            (if-let [failure (f)]
              (reduced (-> install
                           (update :install/steps conj (step/named step-name :outcome/failed))
                           (assoc :install/failure failure)))
              (update install :install/steps conj (step/named step-name :outcome/applied))))
          {:install/steps []}
          steps))

(defn ^{:stratum 0} level-data
  "One isolation level's parameter entries: its RuntimeClass, empty for the
   node default; its node selector, as `key=value` lines in key order; and
   its tolerations, each once, as `key|operator|value|effect|seconds` lines
   with absent fields empty. `scheduling`, the class's own, is added to
   both. Between the exact tolerations the pod policy allows, dropping
   duplicates is all the API server's merge does. A selector key the class
   gives another value never reaches here: `placement-conflict` stops the
   install first."
  [isolation runtime scheduling]
  (let [level (name isolation)
        selector (merge (:runtime/node-selector runtime) (:nodeSelector scheduling))
        tolerations (distinct (for [t (concat (:runtime/tolerations runtime) (:tolerations scheduling))]
                                (str/join "|" (map #(str (get t %)) [:key :operator :value :effect :tolerationSeconds]))))]
    {(str level ".runtime-class") (str (:runtime/class runtime))
     (str level ".node-selector") (str/join "\n" (map (fn [[k v]] (str k "=" v)) (sort selector)))
     (str level ".tolerations") (str/join "\n" tolerations)}))

(defn ^{:stratum 0} placement-conflict
  "The `placement-conflict` anomaly for the first isolation level in
   `settings` whose node selector gives a key another value than its
   RuntimeClass's own scheduling in `by-class` does; nil when none does.
   The RuntimeClass admission plugin refuses every pod of such a level, and
   a parameter naming the class's value would let the provider place pods
   outside the nodes the settings name."
  [settings by-class]
  (first (for [[isolation runtime] (sort-by key (:kubernetes/runtimes settings))
               [k class-value] (sort (get-in by-class [(:runtime/class runtime) :nodeSelector]))
               :let [value (get (:runtime/node-selector runtime) k)]
               :when (and (some? value) (not= value class-value))
               :let [found {:level (name isolation) :class (:runtime/class runtime) :key k :value value :class-value class-value}]]
           (anomaly/sub-anomaly :conflict :anomalies.agent-environment-kubernetes/placement-conflict
                                (msg/t :anomalies.agent-environment-kubernetes/placement-conflict found)
                                {:runtime/isolation isolation :runtime/class (:runtime/class runtime)
                                 :selector/key k :selector/value value :selector/class-value class-value}))))

(defn ^{:stratum 0} schedulings
  "Each RuntimeClass `settings` name, by name, with its own scheduling as
   `cluster/runtime-class-scheduling` reads it (nil when not installed); or
   the first failed read's anomaly."
  [run settings]
  (let [classes (distinct (keep :runtime/class (vals (:kubernetes/runtimes settings))))
        reads (mapv (juxt identity #(cluster/runtime-class-scheduling run %)) classes)]
    (or (some (fn [[_ scheduling]] (when (anomaly/anomaly? scheduling) scheduling)) reads)
        (into {} reads))))

(defn ^{:stratum 0} managed-namespaces
  "The names of the namespaces labelled as the provider's that are not
   being deleted, other than the one made for the enforcement check, or
   the read's anomaly, never an empty list for a read that confirms
   nothing."
  [run]
  (let [selector (str "app.kubernetes.io/managed-by=" manifests/managed-by ",!" enforcement/label)
        result (run ["get" "namespaces" "-l" selector "-o" "json"] nil)
        listed (cluster/parsed result)]
    (cond
      (not (cluster/ok? result)) (cluster/unreadable result)
      (anomaly/anomaly? listed) listed
      :else (into [] (comp (remove #(= "Terminating" (get-in % [:status :phase]))) (map #(get-in % [:metadata :name])))
                  (:items listed)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} backfill-failure
  "Bind `manifests/pod-access-role` to the provider in each namespace
   labelled as its own, as the provider binds it in each one it creates,
   so an environment made under an earlier grant of cluster-wide pod access
   stays readable once the grant step replaces that grant. An existing
   binding is applied again with the same role and subject. The provider
   may bind that role there itself, so this grants nothing it could not.
   nil when every binding applied, else the read's anomaly or the first
   failed apply."
  [run]
  (let [found (managed-namespaces run)
        managed {"app.kubernetes.io/managed-by" manifests/managed-by}]
    (if (anomaly/anomaly? found)
      found
      (some #(called (run ["apply" "-n" % "-f" "-"] (json/generate-string (manifests/pod-access-binding % managed)))) found))))

(defn ^{:stratum 1} server-unsupported
  "nil when the API server `run` reaches is `minimum-server` or later; else
   the reason: the read's anomaly, or `server-unsupported` with the version
   found."
  [run]
  (let [result (run ["version" "-o" "json"] nil)
        found (when (cluster/ok? result) (server-version (:kubectl/out result)))]
    (cond
      (not (cluster/ok? result)) (cluster/unreadable result)
      (and found (not (neg? (compare found minimum-server)))) nil
      :else (anomaly/sub-anomaly :unsupported :anomalies.agent-environment-kubernetes/server-unsupported
                                 (msg/t :anomalies.agent-environment-kubernetes/server-unsupported
                                        {:minimum (str/join "." minimum-server)})
                                 {:server/version found :server/minimum minimum-server}))))

(def ^{:stratum 1} installed
  "What must exist before the grant step: each policy, its binding, and the parameter."
  (conj (vec (for [policy policies
                   kind ["validatingadmissionpolicy" "validatingadmissionpolicybinding"]]
               (str kind "/" policy)))
        (str "configmap/" parameter-name)))

(defn ^{:stratum 1} parameter
  "The placement parameter for `settings`: a ConfigMap holding each offered
   isolation level's entries, `by-class` giving each RuntimeClass's own
   scheduling by name, hosted worker destinations, the room's longest lease, empty when none is set,
   and under `digest` the content hash of those
   entries. The pod policy names that digest when it refuses the
   enforcement check's parameter probe, so the check can tell whether the
   API server reads this parameter or an older one."
  [settings by-class]
  (let [entries (into (sorted-map max-lease-entry (str (get-in settings [:kubernetes/room-limits :room/max-lease-seconds])))
                      (mapcat (fn [[isolation runtime]]
                                (level-data isolation runtime (get by-class (:runtime/class runtime)))))
                      (:kubernetes/runtimes settings))
        destinations (policy/destinations (:kubernetes/worker-egress settings))
        lines (for [[ip port protocol] destinations] (str ip "/32|" protocol "|" port))
        entries (cond-> entries (seq lines) (assoc "worker.egress" (str/join "\n" lines)))]
    {:apiVersion "v1"
     :kind "ConfigMap"
     :metadata {:name parameter-name
                :namespace (:namespace manifests/provider-account)
                :labels {install-step-label "policy"}}
     :data (assoc entries "digest" (content-hash/content-hash entries))}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} install!
  "Install the provider's access through `run`, stopping at the first step
   that fails: check that the API server is `minimum-server` or later, read
   each RuntimeClass `settings` name, refuse a node selector conflicting
   with a class's own, apply the policy step, apply the
   parameter, look up every policy, binding and the parameter, check that
   the API server enforces each policy and reads the parameter applied,
   calling `pause` between the check's rounds, bind the provider's pod access in each of its
   namespaces, then apply the grant step. `{:install/steps [...]}`, with
   `:install/failure` holding the failed call's result, the conflict, or
   the check's anomaly."
  [run settings pause]
  (let [found (delay (schedulings run settings))
        placement (delay (parameter settings @found))
        manifest (slurp (io/resource rbac-resource))
        applied #(called (run ["apply" "-f" "-" "-l" (str install-step-label "=" %)] manifest))]
    (performed
     [[:step/server-version-checked #(server-unsupported run)]
      [:step/runtime-classes-read #(when (anomaly/anomaly? @found) @found)]
      [:step/placement-checked #(placement-conflict settings @found)]
      [:step/policy-applied #(applied "policy")]
      [:step/parameter-applied #(called (run ["apply" "-f" "-"] (json/generate-string @placement)))]
      [:step/policy-found #(called (run (into ["get" "-n" (:namespace manifests/provider-account) "-o" "name"] installed) nil))]
      [:step/policy-enforced #(enforcement/failure run settings @found (get-in @placement [:data "digest"]) pause)]
      [:step/pod-access-backfilled #(backfill-failure run)]
      [:step/grant-applied #(applied "grant")]])))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (level-data :isolation/dedicated-kernel
              {:runtime/class "kata" :runtime/node-selector {"pool" "sandbox"}}
              {:nodeSelector {"katacontainers.io/kata-runtime" "true"} :tolerations []})
  :rcf)
