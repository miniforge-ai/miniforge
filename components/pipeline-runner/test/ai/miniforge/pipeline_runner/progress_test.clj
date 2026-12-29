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
(ns ai.miniforge.pipeline-runner.progress-test
  "A run's progress as a value: what a stage's result adds to it, and what a
   run that cannot go on leaves."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pipeline-runner.progress :as progress]
   [ai.miniforge.pipeline-runner.record-fixtures :as fx]
   [ai.miniforge.pipeline-runner.run :as run]
   [ai.miniforge.pipeline-runner.stage-result :refer [stage-result]]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private ingest
  "An ingest stage that waits for no other."
  (fx/stage "Ingest" :ingest {} []))

(def ^{:stratum 0} ^:private idle
  "A stage that produced nothing."
  (fx/stage "Idle" :ingest {} []))

(def ^{:stratum 0} ^:private reader
  "A publish stage that lists the ingest stage twice, and then the idle one."
  (fx/stage "Reader" :publish {} ["Ingest" "Ingest" "Idle"]))

(def ^{:stratum 0} ^:private publish
  "A publish stage that waits for a stage its run does not have."
  (fx/stage "Publish" :publish {} ["Missing"]))

(def ^{:stratum 0} ^:private records
  "What the ingest stage read."
  [{:id 1} {:id 2}])

(def ^{:stratum 0} ^:private cursor
  "Where the ingest stage stopped reading."
  {:cursor/type :offset :cursor/value 2})

(def ^{:stratum 0} ^:private schema-name
  "The schema the ingest stage read."
  "notes")

(def ^{:stratum 0} ^:private lost
  "What a journal gives when another process took its run."
  (anomaly/anomaly :conflict "another process owns the run" {}))

(defn- ^{:stratum 0} task-of
  "The task of `stage`, as `run/stage->task-def` declares it."
  [{:stage/keys [id dependencies]}]
  {:task/id id :task/deps (set dependencies)})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} ended-ingest
  "The result of the ingest stage, completed, with `extras`."
  [extras]
  (stage-result (:stage/id ingest) (:stage/name ingest) :completed (assoc extras :schema-name schema-name)))

(defn- ^{:stratum 1} run-of
  "A run atom with a pending task for each of `stages`."
  [stages]
  (dag/create-run-atom (dag/create-dag-from-tasks (random-uuid) (map task-of stages))))

(deftest ^{:stratum 1} test-a-stage-reads-each-dependency-s-records-once
  (testing "given a dependency listed twice and one that produced nothing → the stage reads the first's records once"
    (let [began    (progress/begin [ingest idle reader])
          produced (assoc-in began [:stage-outputs (:stage/id ingest)] records)
          read     (progress/inputs produced {} reader)]
      (is (= records (:records read)))
      (is (= {(:stage/name ingest) records} (:datasets read))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-stage-s-result-joins-the-progress
  (testing "given a stage that ends with records and a cursor → its run keeps neither, and both are kept by its id"
    (let [id       (:stage/id ingest)
          run-atom (run-of [ingest])
          _        (progress/start-task! run-atom id)
          result   (ended-ingest {:records records :cursor cursor})
          after    (progress/advance! run-atom (progress/begin [ingest]) id result)]
      (is (= [(ended-ingest {:stage/dependencies []})] (:stage-runs after)))
      (is (= {id records} (:stage-outputs after)))
      (is (= cursor (get-in after [:cursors id :cursor])))
      (is (dag/all-terminal? @run-atom)))))

(deftest ^{:stratum 2} test-a-run-with-no-task-ready-ends-failed
  (testing "given a run whose only stage waits for one it lacks → it ends failed, that stage skipped and none run"
    (let [run-atom (run-of [publish])
          began    (progress/begin [publish])
          left     (#'run/run-pipeline-dag run-atom began {} {})]
      (is (= (assoc began :stages [publish] :failed? true) left))
      (is (= :skipped (get-in @run-atom [:run/tasks (:stage/id publish) :task/status]))))))

(deftest ^{:stratum 2} test-a-halted-run-ends-failed
  (testing "given a run whose journal could not be written → it ends failed, and no stage starts"
    (let [run-atom (run-of [ingest])
          halted   (assoc (progress/begin [ingest]) :halted lost)
          left     (#'run/run-pipeline-dag run-atom halted {} {})]
      (is (= (assoc halted :stages [ingest] :failed? true) left))
      (is (= :pending (get-in @run-atom [:run/tasks (:stage/id ingest) :task/status]))))))
