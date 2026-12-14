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
(ns ai.miniforge.job-service.fixtures
  "The world the job service tests run in: caller-identity's conformance
   scenario behind its reference adapter, two published workflows, a fixed
   clock, counted run ids, and job stores and Authorizers that stop
   answering."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.caller-identity.interface :as caller-identity]
   [ai.miniforge.caller-identity.interface.protocol :as identity]
   [ai.miniforge.job-contract.interface :as contract]
   [ai.miniforge.job-runner.interface.protocol :as runner]
   [ai.miniforge.job-service.interface :as job-service]
   [ai.miniforge.job-store.interface :as job-store]
   [ai.miniforge.job-store.interface.protocol :as store]
   [clojure.string :as str])
  (:import
   [java.time Instant]
   [java.util UUID]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} t0
  "The time the tests' clock always answers, so admitted runs compare equal."
  (Instant/parse "2026-12-11T09:00:00Z"))

(def ^{:stratum 0} adapter (caller-identity/reference-adapter caller-identity/conformance-scenario))

(def ^{:stratum 0} catalog
  "implement, which every principal's grants in the scenario cover, and
   deploy, which only alice's cover. deploy is at 2.0.0, so a test sees
   the version reach the Authorizer."
  [{:id "implement" :version "1.0.0" :input-schema {}} {:id "deploy" :version "2.0.0" :input-schema {}}])

(def ^{:stratum 0} ceilings
  "Ceilings below the shipped ones, so a test asks for each limit at and
   just above its ceiling without depending on the shipped values."
  {:cpu-millicores 1000 :memory-mib 512})

(def ^{:stratum 0} down (anomaly/sub-anomaly :unavailable :anomalies.job-store/store-unavailable "down" {}))

(defn ^{:stratum 0} recording-runner
  ([queued!] (recording-runner queued! false))
  ([queued! limited?]
   (reify runner/JobRunner
     (start! [_ launch] (queued! launch))
     (shutdown! [_] {:job-runner/dropped #{} :job-runner/unfinished #{}})
     runner/ResourceLimits
     (resource-limits? [_] limited?))))

(def ^{:stratum 0} broken
  "An Authenticator whose identity provider fails."
  (reify identity/Authenticator
    (authenticate [_ _] (throw (ex-info "identity provider down" {})))))

(def ^{:stratum 0} allowing
  "An Authorizer that allows every action, on another tenant's run too."
  (reify identity/Authorizer
    (authorize [_ _ _ _] {:decision/allowed? true :decision/reason :granted/any :decision/policy-revision "r1"})))

(defn ^{:stratum 0} throwing
  "A clock, run id source, store call or Authorizer call that fails."
  []
  (throw (ex-info "port down" {})))

(defn ^{:stratum 0} display-name
  [entry]
  (or (:tenant/display-name entry) (get-in entry [:member/principal :principal/display-name])))

(defn ^{:stratum 0} caller-for
  "The caller that acts for principal `label`: app-b for erin, app-a for everyone else."
  [label]
  (if (= "erin" label) "app-b" "app-a"))

(defn ^{:stratum 0} counter
  "A run id source giving ids 1, 2, ... in turn."
  []
  (let [n (atom 0)]
    (fn [] (UUID. 0 (swap! n inc)))))

(defn ^{:stratum 0} body
  "SubmitRequest JSON for the published workflow with input `task`, and any
   `extra` fields."
  ([task] (body task ""))
  ([task extra]
   (str "{\"api_version\":\"1.0\",\"workflow\":{\"id\":\"implement\",\"version\":\"1.0.0\"},"
        "\"inputs\":{\"task\":\"" task "\"}" extra "}")))

(defn ^{:stratum 0} asking
  "The `resources` field of a SubmitRequest asking for `limits`, a map like
   `ceilings`, to pass to `body` as an extra field."
  [{:keys [cpu-millicores memory-mib]}]
  (str ",\"resources\":{\"cpu_millicores\":" cpu-millicores ",\"memory_mib\":" memory-mib "}"))

(defn ^{:stratum 0} provider-proof [{:control/keys [run-id attempt intent intent-hash]}]
  {:proof/run-id run-id :proof/control-id (get-in intent [:intent/request :control-id])
   :proof/attempt attempt :proof/intent-hash intent-hash
   :proof/receipt-id (random-uuid) :proof/sha256 (apply str (repeat 64 "a"))})

(defn ^{:stratum 0} error-code [answer]
  (get-in answer [:anomaly/data :job-service/error]))

(defn ^{:stratum 0} provider-control-request [kind control-id & [revision]]
  (let [expected {:job-revision (or revision 1)}
        [payload expected] (case kind
                             :input [{:value {"text" "fixture"}} expected]
                             :approval-decision [{:decision :approve}
                                                 (assoc expected :approval-id (random-uuid) :policy-revision "r1")]
                             [{} expected])]
    (contract/write-value contract/ControlRequest
                          {:api-version "1.0" :control-id control-id :kind kind
                           :payload payload :expected expected})))

(defn ^{:stratum 0} append-adapter
  "Delegate to `inner`, replacing only how appends are performed."
  [inner append!]
  (reify store/JobStore
    (create-run! [_ submission] (store/create-run! inner submission))
    (read-run [_ run-id] (store/read-run inner run-id))
    (list-runs [_ scope] (store/list-runs inner scope))
    (append-event! [_ run-id revision event] (append! inner run-id revision event))
    (run-history [_ run-id] (store/run-history inner run-id))
    (uncommitted-events [_ run-id] (store/uncommitted-events inner run-id))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} error-body
  [refusal]
  {:error (error-code refusal) :message (:anomaly/message refusal)})

(def ^{:stratum 1} faulty
  "An Authorizer whose policy engine fails."
  (reify identity/Authorizer
    (authorize [_ _ _ _] (throwing))))

(defn ^{:stratum 1} deploy
  "SubmitRequest JSON for the deploy workflow with input `task`."
  [task]
  (str/replace (body task) "\"id\":\"implement\",\"version\":\"1.0.0\"" "\"id\":\"deploy\",\"version\":\"2.0.0\""))

(defn ^{:stratum 1} recording
  "The reference Authorizer, which also adds each action it is asked
   about, with the resource's workflow, to the atom `asked`."
  [asked]
  (reify identity/Authorizer
    (authorize [_ acting action resource]
      (swap! asked conj [action (:resource/workflow resource)])
      (identity/authorize adapter acting action resource))))

(def ^{:stratum 1} walk
  "Events from admission to a validated candidate, as `job-run` takes them."
  [{:event/dimension :execution :event/to :running :event/at t0}
   {:event/dimension :domain :event/to :candidate :event/at t0 :event/candidate-hash (apply str (repeat 64 "a"))}
   {:event/dimension :execution :event/to :completed :event/at t0}
   {:event/dimension :domain :event/to :validated :event/at t0}])

(defn ^{:stratum 1} denying
  "The reference Authorizer, except that it denies every `action`."
  [action]
  (reify identity/Authorizer
    (authorize [_ acting asked resource]
      (cond-> (identity/authorize adapter acting asked resource)
        (= action asked) (assoc :decision/allowed? false :decision/reason :denied/not-granted)))))

(defn ^{:stratum 1} above
  "`ceilings` with `limit` one past its ceiling."
  [limit]
  (update ceilings limit inc))

(defn ^{:stratum 1} failing
  "A job store over `inner` whose creates, and its reads too when
   `reads-fail?`, answer as a ledger that does not answer."
  [inner reads-fail?]
  (reify store/JobStore
    (create-run! [_ _] down)
    (read-run [_ run-id] (if reads-fail? down (store/read-run inner run-id)))
    (list-runs [_ scope] (store/list-runs inner scope))
    (append-event! [_ _ _ _] down)
    (run-history [_ run-id] (store/run-history inner run-id))
    (uncommitted-events [_ run-id] (store/uncommitted-events inner run-id))))

(defn ^{:stratum 1} raising
  "A job store over `inner` whose `op`, `:create-run!`, `:read-run` or
   `:run-history`, throws."
  [inner op]
  (reify store/JobStore
    (create-run! [_ submission] (if (= :create-run! op) (throwing) (store/create-run! inner submission)))
    (read-run [_ run-id] (if (= :read-run op) (throwing) (store/read-run inner run-id)))
    (list-runs [_ scope] (store/list-runs inner scope))
    (append-event! [_ run-id revision event] (store/append-event! inner run-id revision event))
    (run-history [_ run-id] (if (= :run-history op) (throwing) (store/run-history inner run-id)))
    (uncommitted-events [_ run-id] (store/uncommitted-events inner run-id))))

(defn ^{:stratum 1} id
  "The id of the scenario's tenant or principal named `label`."
  [label]
  (let [{:directory/keys [tenants members]} caller-identity/conformance-scenario]
    (some (fn [[k v]] (when (= label (display-name v)) k)) (concat tenants members))))

(defn ^{:stratum 1} ports
  "Ports for `job-service/service`: the reference adapter as both identity
   ports, a memory store, the catalog and the test ceilings, with
   `overrides` merged in."
  [overrides]
  (merge {:authenticator adapter :authorizer adapter :store (job-store/memory-store) :workflows catalog
          :ceilings ceilings
          :store-write-ready? (constantly true) :ownership-ready? (constantly true)
          :runner (recording-runner #(hash-map :job-runner/run-id (:launch/run-id %)))}
         overrides))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} walked
  "Appends events `from` up to `to` of `walk` to run `run-id` in `store`,
   which holds the ones before `from`."
  [store run-id from to]
  (doseq [revision (range from to)]
    (job-store/append-event! store run-id revision (nth walk revision))))

(defn ^{:stratum 2} as
  "The material principal `label` authenticates with, through the caller
   that acts for it."
  [label]
  {:material/caller-id (caller-for label) :material/principal-id (id label)})

(defn ^{:stratum 2} service-on
  "A job service over `store`, with the fixed clock and counted run ids."
  [store]
  (job-service/service (ports {:store store :now (constantly t0) :run-id (counter)})))
