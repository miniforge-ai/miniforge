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
(ns ai.miniforge.pipeline-runner.spawn
  "Dynamic spawns as result data: a completed stage's spawn fn decides its
   children, each a stage def whose id derives from the parent's id and the
   child's name, and the scheduler wires those children into the running
   DAG. A spawn fn that returns the same requests again gives the same
   child stage defs, ids included."
  (:require [ai.miniforge.dag-executor.interface :as dag]
            [ai.miniforge.pipeline-plan.interface :as plan]
            [ai.miniforge.pipeline-runner.messages :as msg]
            [ai.miniforge.pipeline-runner.record-identity :refer [record-ids]]
            [ai.miniforge.pipeline-runner.stage-result :refer [exception-context]]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} request-problem
  "The message key and params for the first thing wrong with `answer`, a
   spawn fn's return value, or nil. The answer is nil or a collection of
   requests other than a map; a string is not one. Each request names its
   child with a non-blank string under :spawn/name, and no two share a
   name: the name is the child's key. A request that is not a map has no
   name. The requests are plain data, as admission checks a plan, so a
   stage's result records its children as data: no request holds a
   function, such as a built quality rule."
  [answer]
  (let [collection? (or (nil? answer) (and (coll? answer) (not (map? answer))))
        requests    (when collection? (vec answer))
        named?      (fn [child-name] (and (string? child-name) (not (str/blank? child-name))))
        names       (map :spawn/name requests)
        duplicate   (some (fn [[child-name n]] (when (< 1 n) child-name)) (frequencies names))]
    (cond
      (not collection?)                  [:run/spawn-result-invalid {}]
      (not-every? named? names)          [:run/spawn-unnamed {}]
      duplicate                          [:run/spawn-duplicate {:child duplicate}]
      (not (plan/plain-value? requests)) [:run/spawn-not-plain-data {}])))

(defn- ^{:stratum 0} name-problem
  "The message key and params for the first publish or validate stage in
   `requests` whose name another stage of its family has, or nil. `taken`
   are those names, {family #{name}}. A record's deliveries are listed by
   the publish stage's name and its rejection by the validate stage's, so a
   name stands for one stage."
  [taken requests]
  (let [messages {:publish  :run/spawn-publish-name-taken
                  :validate :run/spawn-validate-name-taken}]
    (some (fn [{:spawn/keys [name family]}]
            (when (contains? (get taken family) name)
              [(get messages family) {:child name}]))
          requests)))

(defn- ^{:stratum 0} child-stage-def
  "The stage def for one spawn request: its id derived from the parent's id
   and the child's name, depending on the parent only. Inherits
   :stage/connector-ref from the parent when the request omits it."
  [parent-stage-def spawn]
  (let [parent-id (:stage/id parent-stage-def)]
    {:stage/id            (plan/child-stage-id parent-id (:spawn/name spawn))
     :stage/name          (:spawn/name spawn)
     :stage/family        (or (:spawn/family spawn) :ingest)
     :stage/connector-ref (or (:spawn/connector-ref spawn)
                               (:stage/connector-ref parent-stage-def))
     :stage/config        (:spawn/config spawn)
     :stage/dependencies  [parent-id]
     :stage/input-datasets  []
     :stage/output-datasets (or (:spawn/output-datasets spawn) [])}))

(defn- ^{:stratum 0} spawn-failure
  "`result`, of a stage whose spawning went wrong, as a failure. What the
   stage did still holds, so a publish stage keeps its deliveries. Its
   records and cursor go: the children were never wired in, so a rerun must
   read the stage's input again. The ids of those records stay, under
   :stage/read-ids, when the pipeline declares a `record-id`."
  [record-id result extras]
  (cond-> (-> (dissoc result :records :cursor)
              (assoc :status :failed)
              (merge extras))
    record-id (assoc :stage/read-ids (record-ids record-id (:records result)))))

(defn- ^{:stratum 0} depends-on?
  "True when a stage-def's dependencies include the given parent-id."
  [parent-id [_sid sd]]
  (when (some #{parent-id} (:stage/dependencies sd)) _sid))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} decide-children
  "The spawn fn's decision for `records`: {:children [stage-def ...]} in the
   order it returned the requests, or {:failure <failed-result extras>}. The
   requests are realized inside the catch, so a lazy seq that throws fails
   the stage, and so does an AssertionError (a failed `assert` in the spawn
   fn); other JVM errors stay fatal. `taken` are the names no publish or
   validate stage among them may have, by family. Plain try: pipeline-runner
   has no slingshot dependency (rule 211)."
  [spawn-fn stage-def taken records]
  (try
    (let [answer (spawn-fn records (:stage/config stage-def))]
      (if-let [[problem-key params] (or (request-problem answer) (name-problem taken answer))]
        {:failure {:error-message (msg/t problem-key (assoc params :name (:stage/name stage-def)))
                   :error-kind    :execution}}
        {:children (mapv (partial child-stage-def stage-def) answer)}))
    (catch Exception e
      {:failure (exception-context e)})
    (catch AssertionError e
      {:failure (exception-context e)})))

(defn- ^{:stratum 1} downstream-stage-ids
  "Return the set of stage-map keys whose :stage/dependencies include parent-id."
  [stage-map parent-id]
  (into #{} (keep #(depends-on? parent-id %)) stage-map))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} with-spawns
  "`result` with the children a completed stage spawns under :stage/spawns,
   as stage defs. A stage that did not complete, or whose config names no
   :stage/spawn-fn, is returned as it is. The stage fails instead when its
   spawn fn is not in the context's :spawn-fns, throws, or returns
   something other than a collection of requests, a request without a name
   or with another request's name, or a request that is not plain data. It
   also fails when a publish or validate request has a name that the
   context's :pipeline/stage-names list for its family: those of the run's
   publish stages and of its validate stages."
  [stage-def context result]
  (let [spawn-key  (get-in stage-def [:stage/config :stage/spawn-fn])
        spawn-fn   (get-in context [:spawn-fns spawn-key])
        failed     (partial spawn-failure (:pipeline/record-id context) result)
        completed? (= :completed (:status result))]
    (cond
      (not (and spawn-key completed?))
      result

      (nil? spawn-fn)
      (failed {:error-message (msg/t :run/spawn-fn-unresolved {:name (:stage/name stage-def) :ref spawn-key})
               :error-kind    :configuration})

      :else
      (let [{:keys [children failure]} (decide-children spawn-fn stage-def (:pipeline/stage-names context)
                                                        (:records result))]
        (if failure
          (failed failure)
          (assoc result :stage/spawns children))))))

(defn ^{:stratum 2} inject-spawned-stages!
  "Add the child stage defs a parent decided on to run-atom and return the
   updated stage-map. Each child depends on the parent, so it becomes ready
   once the parent completes.

   Also adds each child as a dependency of any stages that already depend
   on the parent, so those downstream stages wait for and collect records
   from all children."
  [run-atom stage-map children parent-id]
  (let [ds-ids (downstream-stage-ids stage-map parent-id)]
    (letfn [(add-spawned-dep [sm' ds-id stage-id]
              (update-in sm' [ds-id :stage/dependencies] conj stage-id))
            (register-child [sm stage-def]
              (let [stage-id (:stage/id stage-def)]
                ;; Register the child task — depends on parent only.
                (swap! run-atom update :run/tasks assoc stage-id
                       (dag/create-task-state stage-id #{parent-id}))
                ;; Wire the child into each downstream stage's dep-set so
                ;; those stages wait for (and collect records from) all children.
                (doseq [ds-id ds-ids]
                  (swap! run-atom update-in [:run/tasks ds-id :task/deps] conj stage-id))
                ;; Mirror the dep-set update in the stage-map so collect-inputs
                ;; can look up the child's records via its id.
                (reduce #(add-spawned-dep %1 %2 stage-id)
                        (assoc sm stage-id stage-def)
                        ds-ids)))]
      (reduce register-child stage-map children))))

(comment
  (with-spawns {:stage/id     (random-uuid)
                :stage/name   "Issues"
                :stage/config {:stage/spawn-fn :notes}}
               {:spawn-fns {:notes (fn [records _] (map #(hash-map :spawn/name (str "Notes #" (:iid %))) records))}}
               {:status  :completed
                :records [{:iid 1}]}))
