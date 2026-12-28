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
(ns ai.miniforge.agent-environment-kubernetes.enforcement
  "Check admission by server-side dry runs before granting provider access.
   Each refusal must identify its policy, the parameter probe must name the
   applied digest and several consecutive rounds must agree. This samples
   the servers behind one address without proving every server is current."
  (:require
   [ai.miniforge.agent-environment-kubernetes.cluster :as cluster]
   [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
   [ai.miniforge.agent-environment-kubernetes.messages :as msg]
   [ai.miniforge.anomaly.interface :as anomaly]
   [cheshire.core :as json]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} account
  "The probe account `provider-rbac.yaml` installs, as a RoleBinding subject."
  {:kind "ServiceAccount" :name "provider-probe" :namespace "miniforge-agent-environment"})

(def ^{:stratum 0} label
  "Marks the namespace made for the check, which the backfill leaves out."
  "miniforge.ai/install-probe")

(def ^{:stratum 0} parameter-label
  "Marks the check's parameter probe, a pod the pod policy refuses naming
   the digest of the parameter it reads."
  "miniforge.ai/parameter-probe")

(def ^{:stratum 0} schedule
  "Every request refused in `:probe/required` rounds in a row, within
   `:probe/rounds` rounds `:probe/pause-ms` apart."
  {:probe/required 3 :probe/rounds 30 :probe/pause-ms 1000})

(defn ^{:stratum 0} refused-by?
  "kubectl's `result` is a refusal by the admission policy `policy` whose
   message holds `message`. An RBAC refusal, or any other failure, is not."
  [policy message result]
  (let [err (str (:kubectl/err result))]
    (and (not (cluster/ok? result))
         (str/includes? err (str "ValidatingAdmissionPolicy '" policy "'"))
         (str/includes? err message))))

(defn ^{:stratum 0} stale?
  "kubectl's `result` is the pod policy refusing on a placement parameter
   other than the one applied: the parameter probe refused naming another
   digest or none, or a pod refused for want of any parameter."
  [result]
  (let [err (str (:kubectl/err result))]
    (and (str/includes? err "ValidatingAdmissionPolicy 'miniforge-agent-environment-provider-pods'")
         (or (str/includes? err "parameter probe") (str/includes? err "no params found")))))

(defn ^{:stratum 0} check-pod-request
  "The request only the check-pod policy refuses: a readiness check's pod in
   `ns` as the provider makes one, with no owner, since only the provider
   may make such a pod. It is placed at the first isolation level `settings`
   offer whose pods can be placed: on the node default, or on a RuntimeClass
   `by-class` found. RuntimeClass admission refuses a pod naming a missing
   class before any policy runs. With no such level it takes the first,
   and that refusal fails the check."
  [ns settings by-class]
  (let [levels (sort-by key (:kubernetes/runtimes settings))
        placeable (filter (fn [[_ {:runtime/keys [class]}]] (or (nil? class) (some? (get by-class class)))) levels)
        [isolation runtime] (first (concat placeable levels))
        level (some-> isolation name)
        pod (str manifests/check-pod-prefix "probe")
        placed {:target/namespace ns
                :target/isolation level}
        spec {:pod/image (:kubernetes/check-image settings)
              :pod/argv ["true"]}
        manifest (update (manifests/check-pod-manifest settings runtime placed pod spec 1)
                         :metadata dissoc :ownerReferences)]
    {:probe/policy "miniforge-agent-environment-check-pods"
     :probe/message "only the provider may create a pod labelled as a readiness check"
     :probe/manifest manifest}))

(defn ^{:stratum 0} paused!
  "Call `pause` with `ms`: true once it returns; false when an interrupt
   ended it, the interrupt then set again on the thread."
  [pause ms]
  (try+
    (pause ms)
    true
    (catch InterruptedException _
      (.interrupt (Thread/currentThread))
      false)))

(defn ^{:stratum 0} removed!
  "Delete the check's namespace `ns` through `run` without waiting. A call
   made with the thread's interrupt set is stopped at once, so the
   interrupt is cleared for the call and set again after, even if it throws."
  [run ns]
  (let [interrupted? (Thread/interrupted)]
    (try+
      (run ["delete" "namespace" ns "--wait=false"] nil)
      (finally (when interrupted? (.interrupt (Thread/currentThread)))))))

(defn- ^{:stratum 0} probe-pod [ns settings mount?]
  {:apiVersion "v1" :kind "Pod"
   :metadata {:generateName "probe-" :namespace ns}
   :spec {:automountServiceAccountToken mount?
          :securityContext manifests/pod-security
          :containers [{:name "probe" :image (:kubernetes/image settings)
                        :securityContext manifests/container-security}]}})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} requests
  "Each dry run names its expected refusal. Keep the unplaced pod last
   because the parameter probe derives its manifest from that pod."
  [ns settings by-class]
  [{:probe/policy "miniforge-agent-environment-provider"
    :probe/message "the provider may create only namespaces labelled as its own"
    :probe/manifest {:apiVersion "v1" :kind "Namespace" :metadata {:generateName "miniforge-agent-environment-unlabelled-"}}}
   {:probe/policy "miniforge-agent-environment-provider-rolebindings"
    :probe/message "the provider may bind its pod access role only to its own account"
    :probe/manifest (assoc (manifests/pod-access-binding ns {}) :subjects [{:kind "ServiceAccount" :name "default" :namespace ns}])}
   {:probe/policy "miniforge-agent-environment-room-pods"
    :probe/installer? true
    :probe/message "room pods must use the default account without credentials"
    :probe/manifest (probe-pod ns settings true)}
   {:probe/policy "miniforge-agent-environment-room-objects"
    :probe/installer? true
    :probe/message "room services must select ready pods through a cluster IP"
    :probe/manifest {:apiVersion "v1" :kind "Service"
                     :metadata {:generateName "room-" :namespace ns}
                     :spec {:type "ExternalName" :externalName "outside.invalid"}}}
   {:probe/policy "miniforge-agent-environment-worker-egress"
    :probe/message "the provider may create worker policy only for its dedicated placement"
    :probe/manifest {:apiVersion "networking.k8s.io/v1" :kind "NetworkPolicy"
                     :metadata {:name "miniforge-worker" :namespace ns}
                     :spec {:podSelector {} :policyTypes ["Egress"] :egress [{}]}}}
   (check-pod-request ns settings by-class)
   {:probe/policy "miniforge-agent-environment-provider-pods"
    :probe/message "the provider may create only pods labelled with an isolation level"
    :probe/manifest (probe-pod ns settings false)}])

(defn ^{:stratum 1} unenforced
  "Call `round`, which answers nil when every request was refused by its
   policy and else the first result that was not, until `required` rounds
   in a row answer nil, calling `pause` with `pause-ms` between rounds.
   nil then; after `rounds` rounds without that, the `policy-unenforced`
   anomaly holding the last result that was not refused, its message
   naming a stale parameter when that result shows one. An interrupt set
   on the thread after a round, by one of its calls or by a pause it ended,
   stops the rounds, still set: the `check-interrupted` anomaly then."
  [round pause {:probe/keys [required rounds pause-ms]}]
  (loop [n 1 in-a-row 0 last-unrefused nil]
    (let [unrefused (round)
          refused-rounds (if unrefused 0 (inc in-a-row))
          latest (or unrefused last-unrefused)
          interrupted #(anomaly/sub-anomaly :unavailable :anomalies.agent-environment-kubernetes/check-interrupted
                                            (msg/t :anomalies.agent-environment-kubernetes/check-interrupted {:round n})
                                            {:probe/round n :probe/unrefused latest})]
      (cond
        (.isInterrupted (Thread/currentThread)) (interrupted)
        (= refused-rounds required) nil
        (= n rounds) (anomaly/sub-anomaly :unavailable :anomalies.agent-environment-kubernetes/policy-unenforced
                                          (msg/t (if (stale? latest)
                                                   :anomalies.agent-environment-kubernetes/parameter-stale
                                                   :anomalies.agent-environment-kubernetes/policy-unenforced)
                                                 {:required required :rounds rounds})
                                          {:probe/required required :probe/rounds rounds :probe/unrefused latest})
        (paused! pause pause-ms) (recur (inc n) refused-rounds latest)
        :else (interrupted)))))

(defn ^{:stratum 1} with-parameter-probe
  "`requests` and, last, its pod labelled as the parameter probe, which the
   pod policy must refuse naming `digest`, that of the parameter applied."
  [requests digest]
  (conj requests {:probe/policy (:probe/policy (peek requests))
                  :probe/message (str "this policy reads the placement parameter with digest " digest)
                  :probe/manifest (assoc-in (:probe/manifest (peek requests)) [:metadata :labels] {parameter-label "true"})}))

(def ^{:stratum 1} username
  "The user name the API server gives `account`, which kubectl impersonates."
  (str "system:serviceaccount:" (:namespace account) ":" (:name account)))

(def ^{:stratum 1} namespace-manifest
  "The namespace made for the check: labelled as the provider's, so each
   policy applies there, enforcing the restricted standard, and marked
   with `label`."
  {:apiVersion "v1"
   :kind "Namespace"
   :metadata {:generateName "miniforge-agent-environment-probe-"
              :labels (merge {"app.kubernetes.io/managed-by" manifests/managed-by label "true"
                               "miniforge.ai/namespace-key" "true"}
                             manifests/pod-security-labels)}})

(defn ^{:stratum 1} access-binding
  "The RoleBinding giving `account` the pod access role in the check's
   namespace `ns`, so its pod request passes RBAC and reaches admission."
  [ns]
  {:apiVersion "rbac.authorization.k8s.io/v1"
   :kind "RoleBinding"
   :metadata {:name (:name account) :namespace ns}
   :roleRef {:apiGroup "rbac.authorization.k8s.io" :kind "ClusterRole" :name manifests/pod-access-role}
   :subjects [account]})

(defn ^{:stratum 1} round
  "Each server-side dry run as the probe account, or as installer for room rules; nil
   when every one was refused by its policy, else the first result that
   was not."
  [run as-probe requests]
  (letfn [(unrefused [{:probe/keys [policy message manifest installer?]}]
            (let [send-request (if installer? run as-probe)
                  result (send-request ["create" "-f" "-" "--dry-run=server" "-o" "name"] (json/generate-string manifest))]
              (when-not (refused-by? policy message result) result)))]
    (some unrefused requests)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} failure
  "Check through `run` that the API server enforces each
   policy and reads the parameter whose digest is `digest`: make a
   namespace for the check, bind the pod access role there to `account`,
   run rounds of `requests` and the parameter probe on `schedule`, calling
   `pause` with milliseconds between rounds, then delete the namespace
   without waiting, whatever ended the rounds. `by-class` holds each
   RuntimeClass the settings name, nil when the cluster lacks it, as
   `access/schedulings` reads them. nil when the policies
   refused as `schedule` requires; else the failed call's result or the
   `policy-unenforced` or `check-interrupted` anomaly."
  [run settings by-class digest pause]
  (let [made (cluster/create! run namespace-manifest)
        object (cluster/parsed made)
        ns (get-in object [:metadata :name])]
    (if-not ns
      (if (anomaly/anomaly? object) object made)
      (let [as-probe (fn [args stdin] (run (conj args (str "--as=" username)) stdin))
            removed (delay (removed! run ns))
            found (try+
                    (let [bound (cluster/create! run (access-binding ns))]
                      (if (cluster/ok? bound)
                        (unenforced #(round run as-probe (with-parameter-probe (requests ns settings by-class) digest)) pause schedule)
                        bound))
                    (finally @removed))]
        (or found (when-not (cluster/ok? @removed) @removed))))))
