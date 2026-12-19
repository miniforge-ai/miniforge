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
(ns ai.miniforge.agent-environment.lease
  "The ledger's rules: one environment per tenant/run/task key, a lease
   generation that only grows, the claim a controller holds on a
   reservation while it provisions, and which calls each ledger state
   admits. Pure functions over ledger entries; the controller applies them."
  (:require
   [ai.miniforge.agent-environment.lease-digest :as lease-digest])
  (:import
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} namespace-prefix
  "Marks namespaces this contract derived, so an operator's own namespace
   is never mistaken for one."
  "mf-env-")

(def ^{:stratum 0} namespace-hash-chars
  "Hex digits of the key hash kept in a namespace name: 96 bits, well
   inside the 63-character label limit."
  24)

(def ^{:stratum 0 :private true} retained-cleanup-states
  #{:state/provisioned :state/cancelled :state/cleanup-uncertain :state/releasing})

(def ^{:stratum 0} cleanup-operations
  "Calls still admitted after an environment expires: audit and cleanup."
  #{:environment/persist-artifacts :environment/artifacts :environment/cancel
    :environment/enforce-revocation :environment/release})

(def ^{:stratum 0} state->refusal
  "Why a call is refused when the ledger entry is in this state."
  {:state/provisioning :anomalies.agent-environment/acquire-in-flight
   :state/cancelled :anomalies.agent-environment/environment-cancelled
   :state/released :anomalies.agent-environment/environment-released
   :state/cleanup-uncertain :anomalies.agent-environment/cleanup-uncertain
   :state/releasing :anomalies.agent-environment/environment-releasing})

(def ^{:stratum 0} default-claim-ttl-ms
  "How long a controller's claim on a reservation lasts when `:claim-ttl-ms`
   is not given: the pilot's 15-minute readiness target. A provision still
   running past it may be reconciled by another controller, so the value
   must exceed the slowest provision plus its cleanup."
  (* 15 60 1000))

(defn ^{:stratum 0} request-key
  [request]
  [(:environment/tenant-id request) (:environment/run-id request) (:environment/task-id request)])

(defn ^{:stratum 0} lease-key
  [lease]
  [(:lease/tenant-id lease) (:lease/run-id lease) (:lease/task-id lease)])

(defn ^{:stratum 0} current-lease
  [entry]
  (get-in entry [:entry/environment :environment/lease]))

(defn ^{:stratum 0} contract-generation?
  "True for a generation this contract writes: a positive integer, since a
   key's first reservation takes 1. Anything else on an environment marks
   it as not this contract's, and it is never deleted as one."
  [generation]
  (pos-int? generation))

(defn ^{:stratum 0} artifacts-path
  "Where `entry` keeps the artifact references its acquiring principal
   stored: one list per principal, so another principal that later takes
   the released key never reads them."
  [entry]
  [:entry/artifacts (get-in entry [:entry/request :environment/principal-id])])

(defn ^{:stratum 0} ->instant
  "Any `inst?` value as an Instant. Instants and Timestamps keep their
   sub-millisecond precision; other dates (some, like java.sql.Date, refuse
   `toInstant`) convert through their epoch millisecond."
  ^Instant [t]
  (cond
    (instance? Instant t) t
    (instance? java.sql.Timestamp t) (.toInstant ^java.sql.Timestamp t)
    :else (Instant/ofEpochMilli (inst-ms t))))

(defn ^{:stratum 0} released-placement? [entry acting lease]
  (let [evidence (get-in entry [:entry/released-placements (:lease/generation lease)])]
    (and (= (:acting/tenant-id acting) (:lease/tenant-id lease))
         (= {:lease lease :principal (:acting/principal-id acting)} (select-keys evidence [:lease :principal])))))

(defn ^{:stratum 0} decision
  ([kind] {:decision/kind kind})
  ([kind reason] {:decision/kind kind :decision/reason reason}))

(defn ^{:stratum 0} lease-for
  [request uid generation]
  {:lease/tenant-id (:environment/tenant-id request)
   :lease/run-id (:environment/run-id request)
   :lease/task-id (:environment/task-id request)
   :lease/environment-uid uid
   :lease/generation generation})

(defn ^{:stratum 0} claim
  "Which controller is provisioning a reservation, and until when. Past
   `expires-at` another controller may reconcile the reservation."
  [controller-id expires-at]
  {:claim/controller-id controller-id :claim/expires-at expires-at})

(defn ^{:stratum 0} reconciled
  "The entry a reconcile leaves: `environment`, what the provider holds for
   the reservation's generation, adopted; or, when it holds none, the
   reservation released so the next acquire takes a fresh generation."
  ([entry environment] (reconciled entry environment false false))
  ([entry environment no-workload? expired?]
   (if environment
     (assoc entry :entry/state :state/provisioned :entry/environment environment :entry/claim nil)
     (let [id (get-in entry [:entry/request :environment/placement-id])]
       (cond-> (assoc entry :entry/state :state/released :entry/claim nil)
         (and no-workload? id) (assoc :entry/no-workload? true)
         (and no-workload? id expired?) (assoc-in [:entry/abandoned-placements id] (:entry/request-digest entry)))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} retain-workload-uid
  "A rival may have adopted our namespace while create was returning.
   Enrich only that lease, without overwriting evidence or moving its state."
  [entry environment]
  (let [current (:entry/environment entry)
        uid (:environment/workload-uid environment)
        bound (:environment/lease environment)]
    (if (and uid bound (= bound (current-lease entry))
             (= (:lease/generation bound) (:entry/generation entry))
             (= (:lease/environment-uid bound) (:environment/uid current) (:environment/uid environment))
             (= (:environment/namespace current) (:environment/namespace environment))
             (not= :state/released (:entry/state entry))
             (not (contains? current :environment/workload-uid)))
      (assoc-in entry [:entry/environment :environment/workload-uid] uid)
      entry)))

(def ^{:stratum 1} admitted-states
  "Ledger states in which each leased operation may run."
  {:environment/readiness #{:state/provisioned :state/cancelled}
   :environment/exec #{:state/provisioned}
   :environment/model-dispatch #{:state/provisioned}
   :environment/copy #{:state/provisioned}
   :environment/persist-artifacts #{:state/provisioned :state/cancelled}
   :environment/artifacts #{:state/provisioned :state/cancelled}
   :environment/judge #{:state/provisioned}
   :environment/cancel #{:state/provisioned :state/cancelled}
   :environment/enforce-revocation retained-cleanup-states
   :environment/release retained-cleanup-states})

(defn ^{:stratum 1} orphan?
  "True when `observed`, what the provider holds at `entry`'s namespace, is
   an environment no generation of the entry owns: one recorded under an
   older generation, or under the entry's own once it is released. A newer
   generation is a reservation made after `entry` was read, and an
   environment with no UID, or with no generation or one that is not a
   positive integer, was not made by this contract, whose generations start
   at 1."
  [entry observed]
  (let [uid (:observed/uid observed)
        seen (:observed/generation observed)
        generation (:entry/generation entry)
        released? (= :state/released (:entry/state entry))]
    (boolean (and uid (contract-generation? seen) (or (< seen generation) (and released? (= seen generation)))))))

(defn ^{:stratum 1} expired?
  "True once `now` has reached the request's expiry."
  [request now]
  (not (.isAfter (->instant (:environment/expires-at request)) (->instant now))))

(defn ^{:stratum 1} request-digest
  "The digest a reservation keeps of its request, so a replayed request is
   compared across restarts by content: its expiry is taken as an Instant,
   so a Date and an Instant for one moment digest alike, and the caller's
   printer settings do not change it."
  [request]
  (lease-digest/plain-content-hash (update request :environment/expires-at ->instant)))

(defn ^{:stratum 1} same-request?
  "True when `entry` holds `request`'s digest in either form a reservation
   was written in (`lease-digest/stored-content-hashes`): the flat form
   `request-digest` writes, or the namespace-map form main wrote between
   #2757 and the return to the flat form."
  [entry request]
  (contains? (lease-digest/stored-content-hashes (update request :environment/expires-at ->instant))
             (:entry/request-digest entry)))

(defn ^{:stratum 1} claim-expired?
  [entry now]
  (not (.isAfter (->instant (get-in entry [:entry/claim :claim/expires-at])) (->instant now))))

(defn ^{:stratum 1} namespace-name
  "The namespace for `request`'s key: the same key always names the same
   namespace, across generations and controller restarts."
  [request]
  (let [digest (lease-digest/plain-content-hash (mapv str (request-key request)))]
    (str namespace-prefix (subs digest 0 namespace-hash-chars))))

(defn ^{:stratum 1} misplaced?
  "True when a controller would not read `record`'s entry under its key:
   the entry's request, or its environment's lease, names another tenant,
   run or task."
  [{:ledger/keys [key entry]}]
  (let [current (current-lease entry)]
    (or (not= key (request-key (:entry/request entry)))
        (and (some? current) (not= key (lease-key current))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} claim-held?
  "True while `entry` is still the reservation at `generation` under
   `controller-id`'s unexpired claim; false once another controller may
   have reconciled it."
  [entry controller-id generation now]
  (and (= generation (:entry/generation entry))
       (= :state/provisioning (:entry/state entry))
       (= controller-id (get-in entry [:entry/claim :claim/controller-id]))
       (not (claim-expired? entry now))))

(defn ^{:stratum 2} reserve
  "The entry a `:new` decision writes: provisioning under `claim`, one
   generation past whatever the key held before, keeping the request, its
   digest, and the id of the grant that authorized it, which every later
   call on the environment is rechecked against. Artifact references the
   key accepted under earlier generations are kept, each under the
   principal that stored it."
  [entry request claim grant-id]
  (let [generation (inc (get entry :entry/generation 0))
        digest (request-digest request)
        artifacts (:entry/artifacts entry)
        previous (:entry/released-placements entry)
        no-workload (disj (cond-> (or (:entry/no-workload-placements entry) #{})
                            (and (:entry/no-workload? entry) (= :state/released (:entry/state entry)))
                            (conj (:entry/request-digest entry))) digest)
        cleanup (:entry/cleanup entry)
        old-lease (current-lease entry)
        released (cond-> (or previous {})
                   (and (= :state/released (:entry/state entry)) old-lease
                        (get-in entry [:entry/request :environment/placement-id])
                        (:cleanup/applied? cleanup) (:cleanup/verified? cleanup)
                        (= [(:lease/environment-uid old-lease) (:lease/generation old-lease)]
                           [(:cleanup/uid cleanup) (:cleanup/generation cleanup)]))
                   (assoc (:lease/generation old-lease)
                          {:lease old-lease :principal (get-in entry [:entry/request :environment/principal-id])
                           :request-digest (:entry/request-digest entry)}))]
    (cond-> {:entry/state :state/provisioning
             :entry/generation generation
             :entry/request request
             :entry/request-digest digest
             :entry/claim claim
             :entry/grant-id grant-id
             :entry/environment nil}
      (seq artifacts) (assoc :entry/artifacts artifacts)
      (seq released) (assoc :entry/released-placements released)
      (seq no-workload) (assoc :entry/no-workload-placements no-workload)
      (seq (:entry/abandoned-placements entry)) (assoc :entry/abandoned-placements (:entry/abandoned-placements entry)))))

(defn ^{:stratum 2} abandon-expired
  "Fence an expired placement with no possible workload under the key
   used for acquisition. Retain the evidence alongside other generations."
  [request now entry]
  (let [id (:environment/placement-id request)
        digest (request-digest request)
        old-id (get-in entry [:entry/request :environment/placement-id])
        released? (= :state/released (:entry/state entry))
        known-absent? (or (and released? (= digest (:entry/request-digest entry)) (:entry/no-workload? entry))
                          (contains? (:entry/no-workload-placements entry) digest))]
    (if (and id (expired? request now) (not (contains? (:entry/abandoned-placements entry) id))
             (or (nil? entry) known-absent?
                 (and released? (not= id old-id)
                      (not-any? #(= digest (:request-digest %)) (vals (:entry/released-placements entry))))))
      (-> (or entry {:entry/state :state/released :entry/generation 0
                     :entry/request request :entry/request-digest digest
                     :entry/environment nil :entry/claim nil :entry/no-workload? true})
          (assoc-in [:entry/abandoned-placements id] digest)
          (update :entry/no-workload-placements (fnil conj #{}) digest))
      entry)))

(defn ^{:stratum 2} acquire-decision
  "`:new` when the key has no live entry; `:duplicate` when the same request
   holds a provisioned environment; `:reconcile` when it holds a
   reservation or a pending cleanup whose claim expired at `now`, or a
   cleanup left uncertain; else `:refuse`. A release under a lease carries
   no claim: its lease holder retries it."
  [entry request now]
  (let [state (:entry/state entry)]
    (cond
      (contains? (:entry/abandoned-placements entry) (:environment/placement-id request))
      (decision :refuse :anomalies.agent-environment/environment-released)
      (or (nil? entry) (= :state/released state)) (decision :new)
      (not (same-request? entry request)) (decision :refuse :anomalies.agent-environment/conflicting-request)
      (= :state/provisioned state) (decision :duplicate)
      (and (#{:state/provisioning :state/releasing} state) (:entry/claim entry) (claim-expired? entry now)) (decision :reconcile)
      (= :state/cleanup-uncertain state) (decision :reconcile)
      :else (decision :refuse (state->refusal state)))))

(defn ^{:stratum 2} lease-refusal
  "Nil when `lease` is the entry's current lease, `operation` runs in the
   entry's state, and the environment has not expired at `now` (cleanup and
   audit calls run after expiry); otherwise the refusal reason."
  [entry operation lease now]
  (cond
    (or (nil? entry) (nil? lease))
    :anomalies.agent-environment/unknown-lease

    (not= lease (current-lease entry))
    :anomalies.agent-environment/stale-lease

    (not (contains? (admitted-states operation) (:entry/state entry)))
    (get state->refusal (:entry/state entry) :anomalies.agent-environment/operation-not-admitted)

    (and (expired? (:entry/request entry) now) (not (cleanup-operations operation)))
    :anomalies.agent-environment/environment-expired))
