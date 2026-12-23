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
(ns ai.miniforge.pipeline-runner.publication-test
  "Whether a run may publish while it leaves records out, and how it ends
   when it does."
  (:require
   [ai.miniforge.pipeline-runner.record-fixtures :refer [allow-partial checked-stages run sink stage]]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private records
  "Two good records and one that the quality check rejects."
  [{:id "a"} {:id "b" :ok? false} {:id "c"}])

(defn- ^{:stratum 0} published-by
  "Run `stages` with the fields of `declared`, on `input` and a sink that
   answers with `statuses`. Returns [run ids-published]."
  [declared stages input statuses]
  (let [published (atom [])
        finished  (run declared stages input (sink published statuses))]
    [finished @published]))

(defn- ^{:stratum 0} publish-run
  "The stage run of the publish stage."
  [finished]
  (last (:pipeline-run/stage-runs finished)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-rejected-record-stops-publication-by-default
  (doseq [[description declared] [["no policy" {:pipeline/record-id :id}]
                                  [":require-complete" {:pipeline/record-id    :id
                                                        :pipeline/publication :require-complete}]
                                  ["a nil policy" {:pipeline/record-id :id :pipeline/publication nil}]
                                  ["no policy and no record id" {}]]]
    (testing (str description " and one record rejected → the run fails and the sink is never called")
      (let [[finished published] (published-by declared checked-stages records {})]
        (is (= :failed (:pipeline-run/status finished)))
        (is (= :publication (:error-kind (publish-run finished))))
        (is (str/includes? (:error-message (publish-run finished)) "1 record(s)"))
        (is (= [] published))))))

(deftest ^{:stratum 1} test-only-rejections-before-the-publish-stage-count
  (testing "the rejecting check is on another branch → the publish stage, which never waited for it, publishes everything"
    (let [stages [(first checked-stages)
                  (second checked-stages)
                  (stage "Publish" :publish {} ["Ingest"])]
          [finished published] (published-by {:pipeline/record-id :id} stages records {})]
      (is (= :completed (:pipeline-run/status finished)))
      (is (= [["a" "b" "c"]] published))))
  (testing "a pass-through stage stands between the check and the publish → the rejection still counts"
    (let [stages [(first checked-stages)
                  (second checked-stages)
                  (stage "Merge" :normalize {:stage/pass-through? true} ["Check"])
                  (stage "Publish" :publish {} ["Merge"])]
          [finished published] (published-by {:pipeline/record-id :id} stages records {})]
      (is (= :failed (:pipeline-run/status finished)))
      (is (= [] published)))))

(deftest ^{:stratum 1} test-allow-partial-publishes-the-accepted-records
  (testing "one record rejected → the others are published and the run ends :partial"
    (let [[finished published] (published-by allow-partial checked-stages records {})]
      (is (= :partial (:pipeline-run/status finished)))
      (is (= [["a" "c"]] published))))
  (testing "none rejected but one not delivered → :partial, whether it failed or is unknown"
    (doseq [status [:failed :unknown]]
      (let [[finished _] (published-by allow-partial checked-stages [{:id "a"} {:id "c"}] {"c" status})]
        (is (= :partial (:pipeline-run/status finished)))
        (is (= :completed (:status (publish-run finished)))))))
  (testing "nothing left out → the run completes"
    (let [[finished _] (published-by allow-partial checked-stages [{:id "a"} {:id "c"}] {})]
      (is (= :completed (:pipeline-run/status finished)))))
  (testing "no record delivered → the run fails, since nothing was published"
    (let [[finished _] (published-by allow-partial checked-stages [{:id "a"} {:id "c"}] {"a" :failed "c" :unknown})]
      (is (= :failed (:pipeline-run/status finished)))
      (is (= :delivery (:error-kind (publish-run finished)))))))

(deftest ^{:stratum 1} test-a-run-that-publishes-nothing-is-not-partial
  (testing "every record rejected → the run fails, the sink is never called, and the outcomes say why"
    (let [[finished published] (published-by allow-partial checked-stages [{:id "b" :ok? false}] {})]
      (is (= :failed (:pipeline-run/status finished)))
      (is (= :publication (:error-kind (publish-run finished))))
      (is (= [] published))
      (is (= [["b" :rejected]]
             (map (juxt :record/id :record/verdict) (:pipeline-run/record-outcomes finished))))))
  (testing "the source had no record → the sink is called, and the run completes"
    (let [[finished published] (published-by allow-partial checked-stages [] {})]
      (is (= :completed (:pipeline-run/status finished)))
      (is (= [[]] published)))))
