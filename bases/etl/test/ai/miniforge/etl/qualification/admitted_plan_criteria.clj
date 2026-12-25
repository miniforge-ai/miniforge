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
(ns ai.miniforge.etl.qualification.admitted-plan-criteria
  "Judges what the admitted-plan gate observed, one result per criterion.
   A run or probe that is missing fails its criterion."
  (:require
   [ai.miniforge.etl.qualification.admitted-plan-faults :as faults]
   [ai.miniforge.etl.qualification.admitted-plan-fixtures :as fx]
   [ai.miniforge.etl.qualification.admitted-plan-workspace :as workspace]
   [ai.miniforge.etl.qualification.messages :as msg]
   [ai.miniforge.pipeline-plan.interface :as plan]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} result [id pass? reason-key faults evidence]
  (let [status (if pass? :status/pass :status/fail)
        row    {:criterion/id       id
                :criterion/status   status
                :criterion/faults   (vec faults)
                :criterion/observed evidence}]
    (if pass? row (assoc row :criterion/reason (msg/t reason-key)))))

(defn- ^{:stratum 0} stage-named [run stage-name]
  (some #(when (= stage-name (:name %)) %) (vals (:stages run))))

(def ^{:stratum 0} ^:private expected-records
  "Every record with a :title is published; the others are rejected."
  (let [{kept true dropped false} (group-by #(contains? % :title) (mapcat val fx/records))]
    {:published (set (map :key kept))
     :rejected  (count dropped)}))

(defn- ^{:stratum 0} same-run?
  "The two runs recorded the same, apart from how each process saw the
   credential."
  [a b]
  (and (some? (:run-id a))
       (= (dissoc a :credentials) (dissoc b :credentials))))

(defn- ^{:stratum 0} ended-partial?
  "Every stage completed and the run ended :partial, for the record the
   quality rule rejects. Two runs can agree on anything else."
  [{:keys [status stages]}]
  (and (= :partial status)
       (every? #(= [:completed :succeeded] ((juxt :status :outcome) %)) (vals stages))))

(defn- ^{:stratum 0} planned
  "The stages a run of plan `admitted` must have, {:names {id name} :graph
   {id ids-it-waits-for}}: the plan's ids, the fixture's names and
   dependencies, and a child of Issues for each issue, which Check waits
   for as well."
  [admitted]
  (let [ids      (into {} (map (juxt :stage/name :stage/id)) (:plan/stages admitted))
        issues   (get ids "Issues")
        children (into {}
                       (map (fn [{:keys [key]}]
                              (let [child-name (str "Notes " key)]
                                [(plan/child-stage-id issues child-name) child-name])))
                       (get fx/records "issues"))
        waits    (into {}
                       (map (fn [{:stage/keys [name dependencies]}]
                              [(get ids name) (into #{} (map ids) dependencies)]))
                       (:pipeline/stages fx/pipeline))]
    {:names (into children (map (fn [{:stage/keys [name]}] [(get ids name) name])) (:pipeline/stages fx/pipeline))
     :graph (-> (into waits (map (fn [id] [id #{issues}])) (keys children))
                (update (get ids "Check") into (keys children)))}))

(defn- ^{:stratum 0} refused-first?
  "Admitted, then refused by the worker with no connector call, no stage
   run and nothing published."
  [{:keys [admitted? success? error scheduled? calls published?]}]
  (and (true? admitted?)
       (false? success?)
       (string? error)
       (false? scheduled?)
       (= [] calls)
       (false? published?)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} stable-admission
  "The plan is valid and versioned, the same request gives the same plan,
   other inputs under its key are a conflict, and altered JSON does not
   decode, nor does code in it run."
  [{:keys [admission]}]
  (let [{:keys [admitted valid? again conflict altered evaluated?]} admission
        refused? (= (zipmap (keys faults/altered-json) (repeat :invalid-input)) altered)
        pass?    (and (true? valid?)
                      (pos-int? (:plan/version admitted))
                      (= admitted again)
                      (= :conflict conflict)
                      refused?
                      (false? evaluated?))]
    (result :admitted-plan/stable-admission pass? :reason/stable-admission
            [faults/conflicting-request faults/altered-json] {:admission admission})))

(defn ^{:stratum 1} fresh-jvm
  "A process that got only the JSON decoded the same plan, admitted the
   request to the same identity, and ran it to the same end. The JSON holds
   no credential; this process leaves the placeholder unresolved and the
   fresh one, which has the variable, resolves it when it connects."
  [{:keys [admission local backend fresh pid]}]
  (let [admitted  (:admitted admission)
        fresh-run (get-in fresh [:backend :run])
        json      (:json backend)
        process?  (and (int? pid) (int? (:pid fresh)) (not= pid (:pid fresh)))
        identity? (and (some? admitted)
                       (= admitted (:decoded fresh) (:readmitted fresh)))
        secret?   (or (nil? json) (str/includes? json fx/credential-value))
        bound?    (and (= :unresolved (get-in local [:credentials "issues"]))
                       (= :resolved (get-in fresh-run [:credentials "issues"])))
        pass?     (and process? identity? (not secret?) bound? (same-run? local fresh-run))]
    (result :admitted-plan/fresh-jvm pass? :reason/fresh-jvm []
            {:pid pid :fresh fresh :json json})))

(defn ^{:stratum 1} stage-outcomes
  "Each single-stage case ended as the fixture says: its outcome, rejected
   records, artifact references and connector calls."
  [{:keys [stages]}]
  (let [expected (into {} (map (juxt :case/id :case/expect)) faults/stage-cases)]
    (result :admitted-plan/stage-outcomes (= expected stages) :reason/stage-outcomes
            faults/stage-cases {:stages stages})))

(defn ^{:stratum 1} stable-children
  "Two attempts at the spawning stage and every full run name the same
   children, with the ids derived from the parent's and their names."
  [{:keys [spawned local backend fresh]}]
  (let [{:keys [attempts derived]} spawned
        full-runs [local (:run backend) (get-in fresh [:backend :run])]
        children  (mapv #(:children (stage-named % "Issues")) full-runs)
        in-graph? (every? #(every? (set (keys (:graph %))) derived) full-runs)
        pass?     (and (seq derived)
                       (= 2 (count attempts))
                       (apply = derived (concat attempts children))
                       in-graph?)]
    (result :admitted-plan/stable-children (boolean pass?) :reason/stable-children []
            (assoc spawned :runs children))))

(defn ^{:stratum 1} parity
  "The recording backend gave the local API's result: records, quality,
   delivery, graph and file. Submitted twice, the plan ran once. The run
   had the plan's stages and the children they name, each after the stages
   it depends on. Every stage completed, and the run ended :partial after
   it published exactly the records that pass the quality rule."
  [{:keys [admission local backend]}]
  (let [{:keys [published artifact]} local
        run-id     (:run-id local)
        planned?   (= (planned (:admitted admission))
                      {:names (update-vals (:stages local) :name) :graph (:graph local)})
        quality    (:quality (stage-named local "Check"))
        delivered? (and (= (:published expected-records) (set published))
                        (apply distinct? published)
                        (= (:rejected expected-records) (:rejected quality))
                        (some? (:sha256 artifact)))
        once?      (and (= [{:execution/id run-id}] (distinct (:submitted backend)))
                        (= 1 (:live-runs backend))
                        (= run-id (:execution-id backend))
                        (= [:submit :submit :await-result] (:operations backend)))
        pass?      (and (same-run? local (:run backend)) planned? (ended-partial? local) delivered? once?)]
    (result :admitted-plan/parity (boolean pass?) :reason/parity []
            {:local local :backend (dissoc backend :json)})))

(defn ^{:stratum 1} refused-before-effect
  "A worker that lacks a named spawn fn or quality rule refuses the plan
   before any connector call, and the ETL entry point refuses a backend it
   does not have, while the same pack runs on the local one."
  [{:keys [refusals packs]}]
  (let [{:keys [local remote]} packs
        all?      (= (set (keys faults/refused-requests)) (set (keys refusals)))
        refused?  (every? refused-first? (vals refusals))
        selected? (and (= {:success? true :anomaly nil :scheduled? true :published? true} local)
                       (= {:success? false :anomaly :unsupported :scheduled? false :published? false} remote))]
    (result :admitted-plan/refused-before-effect (and all? refused? selected?) :reason/refused-before-effect
            [faults/refused-requests {:execution/backend :remote}]
            {:refusals refusals :packs packs})))

(defn ^{:stratum 1} temporal-free
  "Every generic path was read, and none names the Temporal SDK."
  [{:keys [temporal]}]
  (let [read?  (= (set workspace/generic-paths) (set (keys temporal)))
        clean? (every? #(and (pos-int? (:files %)) (= [] (:naming-temporal %))) (vals temporal))]
    (result :admitted-plan/temporal-free (and read? clean?) :reason/temporal-free []
            {:paths temporal})))

(comment
  expected-records)
