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
(ns ai.miniforge.etl.qualification.admitted-plan-runs-test
  "The admitted-plan gate's runs, in this process: the local API, the
   recording backend and the worker's report give the same summary, and a
   second submission runs nothing. The fresh JVM has its own test in
   projects/data-foundry."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.etl.qualification.admitted-plan-fixtures :as fx]
   [ai.miniforge.etl.qualification.admitted-plan-runs :as runs]
   [ai.miniforge.etl.qualification.admitted-plan-worker :as worker]
   [ai.miniforge.etl.qualification.files :as files]
   [ai.miniforge.pipeline-plan.interface :as plan]
   [ai.miniforge.pipeline-runner.interface.backend :as backend]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private admitted (plan/admit fx/request nil))

(defn- ^{:stratum 0} id-named [run stage-name]
  (some (fn [[id stage]] (when (= stage-name (:name stage)) id)) (:stages run)))

(defn- ^{:stratum 0} in-temp-dir [run-fn & args]
  (files/with-temp-dir #(apply run-fn (conj (vec args) %))))

(defn- ^{:stratum 0} unfinished-backend
  "A backend whose run never ends. It logs each call to `calls`, with
   whether the calling thread was interrupted then."
  [calls unfinished]
  (let [log! #(swap! calls conj [% (.isInterrupted (Thread/currentThread))])]
    (reify backend/ExecutionBackend
      (submit [_ plan]
        {:execution/id (:plan/run-id plan)})
      (status [_ id]
        {:execution/id id :execution/status :executing})
      (await-result [_ _id _timeout-ms]
        (log! :await-result)
        unfinished)
      (cancel [_ id]
        (log! :cancel)
        {:execution/id id :execution/status :executing}))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-an-unfinished-run-is-cancelled-and-drained
  (testing "given a wait that timed out → the run is cancelled and waited for again, and the caller gets the anomaly"
    (let [calls   (atom [])
          timeout (anomaly/anomaly :timeout "still going" {})]
      (is (= timeout (runs/await-run (unfinished-backend calls timeout) (:plan/run-id admitted))))
      (is (= [[:await-result false] [:cancel false] [:await-result false]] @calls))))
  (testing "given an interrupted wait → the second wait starts without the flag, which is set again for the caller"
    (let [calls       (atom [])
          interrupted (anomaly/anomaly :unavailable "interrupted" {})
          _           (.interrupt (Thread/currentThread))
          result      (runs/await-run (unfinished-backend calls interrupted) (:plan/run-id admitted))
          flag        (Thread/interrupted)]
      (is (= interrupted result))
      (is (true? flag))
      (is (= [[:await-result true] [:cancel false] [:await-result false]] @calls)))))

(defn- ^{:stratum 1} stage-named [run stage-name]
  (get-in run [:stages (id-named run stage-name)]))

(deftest ^{:stratum 1} test-worker-report
  (testing "the worker given only the plan's JSON → the same plan, the same identity on admission, and the same run"
    (let [local  (in-temp-dir runs/run-through-local-api admitted)
          report (in-temp-dir worker/report (plan/encode admitted))]
      (is (= admitted (:decoded report)))
      (is (= admitted (:readmitted report)))
      (is (= local (get-in report [:backend :run]))))))

(deftest ^{:stratum 1} test-recording-backend-matches-the-local-api
  (let [local    (in-temp-dir runs/run-through-local-api admitted)
        recorded (in-temp-dir runs/run-through-backend admitted)]
    (testing "the same plan through the backend → the same summary"
      (is (= local (:run recorded))))
    (testing "submitted twice → one execution, one live run, and each resource extracted once"
      (is (= [{:execution/id (:plan/run-id admitted)}] (distinct (:submitted recorded))))
      (is (= 1 (:live-runs recorded)))
      (is (= ["issues" "notes/issue-1" "notes/issue-2" "users"] (get-in recorded [:run :extracted]))))
    (testing "the log → every call, and a plan that decodes to the one submitted"
      (is (= [:submit :submit :await-result] (:operations recorded)))
      (is (= admitted (plan/decode (:json recorded)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-local-run-is-recorded
  (let [run       (in-temp-dir runs/run-through-local-api admitted)
        issues-id (id-named run "Issues")
        notes-ids (map #(id-named run (str "Notes " %)) ["issue-1" "issue-2"])]
    (testing "the run → its id is the plan's, all six stages completed, and it ends partial for the rejected record"
      (is (= (:plan/run-id admitted) (:run-id run)))
      (is (= :partial (:status run)))
      (is (= {:succeeded 6} (frequencies (map :outcome (vals (:stages run)))))))
    (testing "the children → named in the parent's result; in the graph, they wait for it and Check waits for them"
      (is (= notes-ids (:children (stage-named run "Issues"))))
      (is (= [#{issues-id} #{issues-id}] (map (:graph run) notes-ids)))
      (is (= (into #{issues-id (id-named run "Users")} notes-ids)
             (get (:graph run) (id-named run "Check")))))
    (testing "the record without a title → rejected by the quality rule, and everything else published"
      (is (= {:total 6 :rejected 1 :violations [{:record-index 3 :rule-id :required-title}]}
             (:quality (stage-named run "Check"))))
      (is (= #{"issue-1" "issue-2" "user-1" "note-1" "note-2"} (set (:published run)))))
    (testing "the file and the credential → hashed, and recorded as unresolved, not by value"
      (is (re-matches #"[0-9a-f]{64}" (get-in run [:artifact :sha256])))
      (is (= :unresolved (get-in run [:credentials "issues"]))))))
