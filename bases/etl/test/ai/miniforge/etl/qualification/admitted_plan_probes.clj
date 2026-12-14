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
(ns ai.miniforge.etl.qualification.admitted-plan-probes
  "What the admitted-plan gate observes apart from the full runs: admission
   and decoding, one stage at a time, spawned ids when a stage runs again,
   and refusals before any effect. Each probe returns plain data."
  (:require
   [ai.miniforge.connector.interface :as conn]
   [ai.miniforge.etl.qualification.admitted-plan-faults :as faults]
   [ai.miniforge.etl.qualification.admitted-plan-fixtures :as fx]
   [ai.miniforge.etl.qualification.admitted-plan-registry :as registry]
   [ai.miniforge.etl.qualification.admitted-plan-runs :as runs]
   [ai.miniforge.pipeline-plan.interface :as plan]
   [ai.miniforge.pipeline-runner.interface :as pr-run]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defrecord ^{:stratum 0} FailingSource [calls category]
  conn/Connector
  (connect [_ _config _auth]
    (swap! calls conj {:call :connect})
    {:connection/handle "failing" :connector/status :connected})
  (close [_ _handle]
    {:connector/status :closed})

  conn/SourceConnector
  (discover [_ _handle _opts] {:schemas [] :discover/total-count 0})
  (extract [_ _handle _resource _opts]
    (swap! calls conj {:call :extract})
    (throw (ex-info "fixture source failed"
                    (if (= :uncategorized category) {} {:anomaly/category category}))))
  (checkpoint [_ _handle _connector-id _cursor-state]
    {:checkpoint/status :committed}))

(defn- ^{:stratum 0} bound-stages
  "The gate's plan bound again, as a restarted worker would bind it: its
   stages by name."
  []
  (let [bound (registry/bind (plan/admit fx/request nil))]
    (into {} (map (juxt :stage/name identity)) (get-in bound [:pipeline :pipeline/stages]))))

(defn- ^{:stratum 0} artifact-of
  "An artifact reference with the name of the stage that owns it, among
   `stages`, for that stage's id."
  [stages {:artifact/keys [stage-id] :as reference}]
  (let [owner (some #(when (= stage-id (:stage/id %)) (:stage/name %)) (vals stages))]
    (-> reference
        (dissoc :artifact/stage-id)
        (assoc :artifact/stage owner))))

(defn- ^{:stratum 0} decode-altered
  "How decoding answers the plan's JSON with one edit: an anomaly type, or
   nil when it decoded."
  [json [text replacement]]
  (:anomaly/type (plan/decode (str/replace json text replacement))))

(defn- ^{:stratum 0} refused-run
  "Submit the plan for `request` to a local backend and await it. What the
   worker did: its problems, the connector calls, and whether a file was
   published in `dir`."
  [dir request]
  (let [calls    (atom [])
        backend  (pr-run/local-backend (registry/worker calls dir))
        admitted (plan/admit request nil)
        _        (pr-run/submit backend admitted)
        result   (runs/await-run backend (:plan/run-id admitted))]
    {:admitted?  (m/validate plan/AdmittedPlan admitted)
     :success?   (:success? result)
     :error      (:error result)
     :problems   (mapv :preflight/problem (:preflight/problems result))
     :scheduled? (some? (:pipeline-run result))
     :calls      (mapv :call @calls)
     :published? (.exists (io/file dir registry/artifact-name))}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} admission
  "Admit the request, admit it again and with other inputs given the first
   plan, and decode each altered JSON, watching whether any code in it ran."
  []
  (System/clearProperty faults/evaluated-property)
  (let [admitted   (plan/admit fx/request nil)
        json       (plan/encode admitted)
        altered    (update-vals faults/altered-json (partial decode-altered json))
        evaluated? (some? (System/clearProperty faults/evaluated-property))]
    {:admitted   admitted
     :valid?     (m/validate plan/AdmittedPlan admitted)
     :again      (plan/admit fx/request admitted)
     :conflict   (:anomaly/type (plan/admit faults/conflicting-request admitted))
     :altered    altered
     :evaluated? evaluated?}))

(defn- ^{:stratum 1} run-case
  "Run one stage case on its own and keep how it ended and what it called."
  [{:case/keys [stage source cancelled?]}]
  (let [calls      (atom [])
        stages     (bound-stages)
        stage-def  (get stages stage)
        worker     (registry/worker calls nil)
        connectors (if (= :records source)
                     (:connectors worker)
                     {(:stage/connector-ref stage-def) (->FailingSource calls source)})
        context    (assoc (:context worker) :cancelled? (constantly (true? cancelled?)))
        result     (pr-run/execute-stage stage-def connectors context
                                         {:datasets {} :records (get fx/records "users")})
        outcome    (:stage/outcome result)]
    {:outcome   (:stage.outcome/kind outcome)
     :rejected  (:stage.outcome/rejected outcome)
     :artifacts (mapv (partial artifact-of stages) (:stage.outcome/artifacts outcome))
     :calls     (mapv :call @calls)}))

(defn- ^{:stratum 1} spawned-ids
  "Bind the plan and run the spawning stage on its own: its children's ids."
  []
  (let [{:keys [connectors context]} (registry/worker (atom []) nil)
        result (pr-run/execute-stage (get (bound-stages) "Issues") connectors context
                                     {:datasets {} :records []})]
    (mapv :stage/id (:stage/spawns result))))

(defn ^{:stratum 1} refusals
  "{request-id what-the-worker-did} for every request it must refuse."
  [dir]
  (update-vals faults/refused-requests (partial refused-run dir)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} stage-outcomes
  "{case-id how-it-ended} for every stage case."
  []
  (into {} (map (juxt :case/id run-case)) faults/stage-cases))

(defn ^{:stratum 2} spawned-again
  "The children's ids from two separate attempts at the spawning stage, and
   the ids derived from its own id and the children's names."
  []
  (let [parent-id (:stage/id (get (bound-stages) "Issues"))
        names     (map #(str "Notes " (:key %)) (get fx/records "issues"))]
    {:attempts [(spawned-ids) (spawned-ids)]
     :derived  (mapv (partial plan/child-stage-id parent-id) names)}))

(comment
  (stage-outcomes))
