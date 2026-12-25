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
(ns ai.miniforge.web-dashboard.state.workflows-test
  (:require
   [clojure.java.io :as io]
   [clojure.test :refer [deftest testing is]]
   [ai.miniforge.event-stream.interface :as es]
   [ai.miniforge.web-dashboard.state.core :as core]
   [ai.miniforge.web-dashboard.state.workflows :as sut]
   [ai.miniforge.web-dashboard.state.workflows.sources :as sources]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} temp-events-dir
  []
  (doto (io/file (System/getProperty "java.io.tmpdir")
                 (str "miniforge-workflow-events-" (random-uuid)))
    .mkdirs))

(defn- ^{:stratum 0} parse-ts
  "Parse an ISO-8601 instant string into a java.util.Date."
  [s]
  (java.util.Date/from (java.time.Instant/parse s)))

(defn- ^{:stratum 0} iso-plus-seconds
  "ISO-8601 instant string `seconds` after the instant string `base`."
  [base seconds]
  (str (.plusSeconds (java.time.Instant/parse base) seconds)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} wf-event
  "Build a minimal workflow event map.
   Extra key/value pairs are merged in via the rest argument."
  [event-type wf-id timestamp & {:as extra}]
  (merge {:event/type      event-type
          :event/id        (random-uuid)
          :event/timestamp (parse-ts timestamp)
          :workflow/id     wf-id}
         extra))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} get-events-merges-live-and-historical-test
  (testing "queries include archived event-file history and dedupe live duplicates"
    (let [events-dir    (temp-events-dir)
          wf-id         (random-uuid)
          stream        (es/create-event-stream {:sinks []})
          state         (core/create-state {:event-stream stream})
          started       (wf-event :workflow/started     wf-id "2026-03-28T10:00:00Z"
                                  :workflow/spec {:name "Historical"})
          phase-started (wf-event :workflow/phase-started wf-id "2026-03-28T10:01:00Z"
                                  :workflow/phase :verify)
          chunk         (wf-event :agent/chunk           wf-id "2026-03-28T10:02:00Z"
                                  :agent/id :verify :chunk/delta "streaming")
          event-file    (io/file events-dir (str wf-id ".edn"))]
      (io/make-parents event-file)
      (spit event-file (str (pr-str started) "\n" (pr-str phase-started) "\n"))
      (es/publish! stream chunk)
      (with-redefs [sources/events-dir-path (.getPath events-dir)]
        (let [events (sut/get-events state {:workflow-id wf-id :limit 10})
              phase-events (sut/get-events state {:workflow-id wf-id
                                                  :event-type :workflow/phase-started
                                                  :limit 10})
              since-events (sut/get-events state {:workflow-id wf-id
                                                  :since "2026-03-28T10:01:30Z"
                                                  :limit 10})]
          (is (= 3 (count events)))
          (is (= chunk (first events))
              "Newest live event should sort ahead of archived history")
          (is (= 1 (count phase-events)))
          (is (= [chunk] since-events)))))))

(deftest ^{:stratum 2} get-events-rejects-path-traversal-workflow-id-test
  (testing "a workflow-id with .. segments never reads a file outside the events dir"
    (let [root       (temp-events-dir)
          events-dir (doto (io/file root "events") .mkdirs)
          outside    (io/file root "secret.edn")
          stream     (es/create-event-stream {:sinks []})
          state      (core/create-state {:event-stream stream})]
      (spit outside (str (pr-str (wf-event :workflow/started "../secret"
                                           "2026-03-28T10:00:00Z")) "\n"))
      (with-redefs [sources/events-dir-path (.getPath events-dir)]
        (is (= [] (vec (sut/get-events state {:workflow-id "../secret" :limit 10}))))
        (is (not= (.getCanonicalPath outside)
                  (.getCanonicalPath (sources/workflow-event-file "../secret"))))))))

(deftest ^{:stratum 2} get-workflows-exposes-stream-preview-and-metrics-test
  (testing "live workflow summaries include recent streaming output and aggregated metrics"
    (let [stream     (es/create-event-stream {:sinks []})
          state      (core/create-state {:event-stream stream})
          events-dir (temp-events-dir)
          wf-id      (random-uuid)]
      (es/publish! stream (wf-event :workflow/started    wf-id "2026-03-28T11:00:00Z"
                                    :workflow/spec {:name "Telemetry"}))
      (es/publish! stream (wf-event :workflow/phase-started wf-id "2026-03-28T11:00:01Z"
                                    :workflow/phase :review))
      (es/publish! stream (wf-event :agent/chunk           wf-id "2026-03-28T11:00:02Z"
                                    :agent/id :review :chunk/delta "Checking issues..."))
      (es/publish! stream (wf-event :workflow/phase-completed wf-id "2026-03-28T11:00:03Z"
                                    :workflow/phase :review
                                    :phase/tokens 42
                                    :phase/duration-ms 3000
                                    :phase/outcome :success))
      (with-redefs [sources/events-dir-path (.getPath events-dir)]
        (let [workflow (->> (sut/get-workflows state) (filter #(= wf-id (:id %))) first)]
          (is (= wf-id (:id workflow)))
          (is (= :review (:phase workflow)))
          (is (= "Checking issues..." (:latest-output workflow)))
          (is (= 42 (get-in workflow [:metrics :tokens])))
          (is (= 3000 (get-in workflow [:metrics :duration-ms]))))))))

(deftest ^{:stratum 2} get-workflows-shows-a-cancelled-run-as-cancelled-test
  (testing "a run ended by :workflow/cancelled is cancelled and finished, not running or failed"
    (let [stream     (es/create-event-stream {:sinks []})
          state      (core/create-state {:event-stream stream})
          events-dir (temp-events-dir)
          wf-id      (random-uuid)]
      ;; Recent, so an unrecognised end would read as running (progress 50), not stale.
      (es/publish! stream (wf-event :workflow/started wf-id (str (java.time.Instant/now))
                                    :workflow/spec {:name "Cancelled"}))
      (es/publish! stream (wf-event :workflow/cancelled wf-id (str (java.time.Instant/now))
                                    :cancel/requested-by "op" :cancel/source :cli
                                    :workflow/duration-ms 4200))
      (with-redefs [sources/events-dir-path (.getPath events-dir)]
        (let [workflow (->> (sut/get-workflows state) (filter #(= wf-id (:id %))) first)]
          (is (= :cancelled (:status workflow)))
          (is (= 100 (:progress workflow)))
          (is (some? (:completed-at workflow)) "the cancel is when it finished")
          (is (= 4200 (get-in workflow [:metrics :duration-ms]))
              "the duration the cancel recorded, not the finished phases' sum"))))))

(deftest ^{:stratum 2} get-workflows-keeps-publish-order-among-tied-timestamps-test
  (testing "more events than an array map holds, all in one millisecond"
    (let [stream (es/create-event-stream {:sinks []})
          state  (core/create-state {:event-stream stream})
          wf-id  (random-uuid)
          at     "2026-03-28T12:00:00Z"
          deltas (map str "abcdefghijkl")]
      (es/publish! stream (wf-event :workflow/started wf-id at :workflow/spec {:name "Tied"}))
      (es/publish! stream (wf-event :workflow/phase-started wf-id at :workflow/phase :plan))
      (doseq [d deltas]
        (es/publish! stream (wf-event :agent/chunk wf-id at :agent/id :plan :chunk/delta d)))
      (es/publish! stream (wf-event :workflow/phase-started wf-id at :workflow/phase :implement))
      (with-redefs [sources/events-dir-path (.getPath (temp-events-dir))]
        (let [workflow (->> (sut/get-workflows state) (filter #(= wf-id (:id %))) first)]
          (is (= (apply str deltas) (:latest-output workflow)) "chunks in publish order")
          (is (= :implement (:phase workflow)) "the phase started last"))))))

(deftest ^{:stratum 2} get-workflows-projects-dependency-health-test
  (testing "workflow summaries expose active dependency issues with attribution"
    (let [stream     (es/create-event-stream {:sinks []})
          state      (core/create-state {:event-stream stream})
          events-dir (temp-events-dir)
          wf-id      (random-uuid)
          dependency {:dependency/id :anthropic
                      :dependency/vendor :anthropic
                      :dependency/source :external-provider
                      :dependency/kind :provider
                      :dependency/status :unavailable
                      :dependency/class :outage
                      :dependency/retryability :retryable}
          ;; The text event-stream's constructor gives the event, under its key.
          message    (:message (es/dependency-health-updated stream dependency))]
      (es/publish! stream (wf-event :workflow/started wf-id "2026-03-28T12:00:00Z"
                                    :workflow/spec {:name "Dependency Signals"}))
      (es/publish! stream (merge (wf-event :dependency/health-updated wf-id "2026-03-28T12:00:01Z")
                                 dependency
                                 {:message message}))
      (with-redefs [sources/events-dir-path (.getPath events-dir)]
        (let [workflow (->> (sut/get-workflows state) (filter #(= wf-id (:id %))) first)
              issue (first (:dependency-issues workflow))]
          (is (= :error (:dependency-severity workflow)))
          (is (= :anthropic (:dependency/id issue)))
          (is (= :unavailable (:dependency/status issue)))
          (is (some? message))
          (is (= message (:dependency/message issue)) "the issue carries the event's text")
          (is (= :anthropic (:dependency/vendor (:failure-attribution workflow)))))))))

(deftest ^{:stratum 2} get-workflows-summarizes-a-flooded-workflow-on-a-bounded-stream-test
  (testing "a bounded stream drops old chunks but keeps every event the summary reads"
    (let [stream     (es/create-event-stream {:sinks []
                                              :retention {:max-workflows 3
                                                          :max-events-per-workflow 20}})
          state      (core/create-state {:event-stream stream})
          events-dir (temp-events-dir)
          wf-id      (random-uuid)
          chunk-at   (partial iso-plus-seconds "2026-03-28T13:01:00Z")]
      (es/publish! stream (wf-event :workflow/started wf-id "2026-03-28T13:00:00Z"
                                    :workflow/spec {:name "Flooded"}))
      (es/publish! stream (wf-event :workflow/phase-started wf-id "2026-03-28T13:00:01Z"
                                    :workflow/phase :implement))
      (doseq [i (range 300)]
        (es/publish! stream (wf-event :agent/chunk wf-id (chunk-at i)
                                      :agent/id :implementer :chunk/delta (str "d" i))))
      (es/publish! stream (wf-event :workflow/phase-completed wf-id "2026-03-28T13:10:00Z"
                                    :workflow/phase :implement :phase/tokens 42))
      (es/publish! stream (wf-event :workflow/completed wf-id "2026-03-28T13:10:01Z"
                                    :workflow/status :success))
      (with-redefs [sources/events-dir-path (.getPath events-dir)]
        (let [workflow (->> (sut/get-workflows state) (filter #(= wf-id (:id %))) first)]
          (is (< (count (es/get-events stream)) 50) "304 events published, history bounded")
          (is (= "Flooded" (:name workflow)))
          (is (= :completed (:status workflow)))
          (is (= :implement (:phase workflow)))
          (is (= (parse-ts "2026-03-28T13:00:00Z") (:started-at workflow)))
          (is (= (parse-ts "2026-03-28T13:10:01Z") (:completed-at workflow)))
          (is (= 42 (get-in workflow [:metrics :tokens])))
          (is (= (apply str (map #(str "d" %) (range 288 300)))
                 (:latest-output workflow))))))))
