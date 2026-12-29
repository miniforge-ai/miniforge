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
(ns ai.miniforge.etl.report-test
  (:require
   [ai.miniforge.etl.messages :as msg]
   [ai.miniforge.etl.report :as report]
   [ai.miniforge.schema.interface :as schema]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private record-outcomes
  "One record rejected, and three given to the sink, which answered each
   another way."
  [{:record/id "a" :record/processing :processed :record/verdict :rejected :rule/ids [:r] :record/deliveries {}}
   {:record/id "b" :record/processing :processed :record/verdict :accepted :record/deliveries {"Publish" :delivered}}
   {:record/id "c" :record/processing :processed :record/verdict :accepted :record/deliveries {"Publish" :failed}}
   {:record/id "d" :record/processing :processed :record/verdict :accepted :record/deliveries {"Publish" :unknown}}])

(def ^{:stratum 0} ^:private run-id
  "The id of the run whose summary is read."
  #uuid "00000000-0000-4000-8000-000000000001")

(def ^{:stratum 0} ^:private outcomes-path
  "Where the run's outcomes file is said to be."
  "/pack/.outcomes/run.edn")

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} with-outcomes
  "`result` whose run left `outcomes`, kept in a file."
  [result outcomes]
  (-> result
      (assoc-in [:pipeline-run :pipeline-run/record-outcomes] outcomes)
      (assoc :outcomes/path outcomes-path)))

(defn- ^{:stratum 1} finished
  "The result of a run that ended as `status`."
  [status]
  (let [run {:pipeline-run/id         run-id
             :pipeline-run/status     status
             :pipeline-run/stage-runs [{:stage/name "Publish"}]}]
    (if (contains? #{:completed :partial} status)
      (schema/success :pipeline-run run)
      (schema/failure :pipeline-run "stage failed" {:pipeline-run run}))))

(def ^{:stratum 1} ^:private outcome-lines
  "The last lines of the summary of a run that left `record-outcomes`."
  [(msg/t :run/records {:total (count record-outcomes) :rejected 1})
   (msg/t :run/deliveries {:stage "Publish" :delivered 1 :failed 1 :unknown 1 :not-attempted 0})
   (msg/t :run/outcomes {:path outcomes-path})
   (msg/t :run/recover-hint {:run run-id})])

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-each-ending-has-its-own-exit-code
  (testing "a run that completed, one that left records out, one that failed and one that never started → 0, 3, 1 and 1"
    (is (= [0 3 1 1]
           (map report/exit-code [(finished :completed) (finished :partial) (finished :failed)
                                  (schema/failure :pipeline-run "no such file")])))))

(deftest ^{:stratum 2} test-the-summary-tells-a-partial-run-from-a-complete-one
  (testing "the same run, complete and partial → another first line and another status"
    (let [[complete partial] (map report/run-lines [(finished :completed) (finished :partial)])]
      (is (not= (first complete) (first partial)))
      (is (str/includes? (first partial) "partial"))
      (is (some #(str/includes? % ":partial") partial)))))

(deftest ^{:stratum 2} test-the-summary-counts-records-and-names-the-file
  (doseq [status [:partial :failed]]
    (testing (str "a " (name status) " run with outcomes → every way its records ended, and where the file is")
      (let [lines (report/run-lines (with-outcomes (finished status) record-outcomes))]
        (is (= outcome-lines (take-last (count outcome-lines) lines))))))
  (testing "nothing left that may be sent again, as one delivery is unknown → no word about recovering the run"
    (let [[rejected delivered _failed unknown] record-outcomes
          result (with-outcomes (finished :partial) [rejected delivered unknown])]
      (is (not-any? #{(msg/t :run/recover-hint {:run run-id})} (report/run-lines result)))))
  (testing "a record may be sent again, but its outcomes are in no file → no word either: nothing to go on from"
    (let [result (dissoc (with-outcomes (finished :failed) record-outcomes) :outcomes/path)]
      (is (not-any? #{(msg/t :run/recover-hint {:run run-id})} (report/run-lines result)))))
  (testing "a run without outcomes → no line about records"
    (is (not-any? #(str/includes? % "records:") (report/run-lines (finished :completed))))))

(comment
  (report/run-lines (finished :partial)))
