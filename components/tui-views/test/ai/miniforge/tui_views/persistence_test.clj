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
(ns ai.miniforge.tui-views.persistence-test
  "Tests for workflow detail loading and EDN resilience.

   Reproduces the 'no data' bug where workflow detail views show empty
   when events contain non-standard EDN tags like #object[...]."
  (:require
   [clojure.java.io :as io]
   [clojure.string]
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.tui-views.persistence :as persistence]
   [ai.miniforge.tui-views.model :as model]
   [ai.miniforge.tui-views.update :as update]))

;------------------------------------------------------------------------------ Layer 0

;; -------------------------------------------------------------------------- Helpers
(defn ^{:stratum 0} temp-dir []
  (doto (io/file (System/getProperty "java.io.tmpdir")
                 (str "miniforge-persistence-test-" (System/nanoTime)))
    .mkdirs))

(defn ^{:stratum 0} cleanup! [dir]
  (doseq [f (when (.isDirectory dir) (.listFiles dir))]
    (.delete f))
  (.delete dir))

(defn ^{:stratum 0} write-event-lines!
  "Write raw EDN strings (one per line) into an event file."
  [dir workflow-id lines]
  (let [file (io/file dir (str workflow-id ".edn"))]
    (spit file (clojure.string/join "\n" lines))
    file))

(defn ^{:stratum 0} write-events!
  "Write event maps (via pr-str) into an event file."
  [dir workflow-id events]
  (let [file (io/file dir (str workflow-id ".edn"))]
    (with-open [w (io/writer file)]
      (doseq [event events]
        (.write w (pr-str event))
        (.write w "\n")))
    file))

;; -------------------------------------------------------------------------- Sample data
(def ^{:stratum 0} sample-wf-id (java.util.UUID/fromString "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"))

(def ^{:stratum 0} sample-spec {:name "Decompose Large Test Files" :version "2.0.0"})

;; Raw EDN line with #object tag — reproduces real miniforge event-stream output
(def ^{:stratum 0} failed-event-with-object-tags
  (str "{:event/type :workflow/failed, "
       ":workflow/id #uuid \"aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee\", "
       ":workflow/failure-reason \"NullPointerException in verify phase\", "
       ":workflow/error-details {:message \"NPE\", "
       ":anomaly {:anomaly/timestamp #object[java.time.Instant 0x25d0a742 \"2026-03-08T18:14:28.466693Z\"]}}}"))

;; -------------------------------------------------------------------------- Tests
(deftest ^{:stratum 0} safe-read-edn-handles-standard-tags
  (testing "parses #uuid and #inst correctly"
    (let [result (persistence/safe-read-edn
                  (pr-str {:event/type :workflow/started
                           :workflow/id #uuid "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
                           :event/timestamp #inst "2026-03-08T18:15:46.570-00:00"}))]
      (is (= :workflow/started (:event/type result)))
      (is (uuid? (:workflow/id result))))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} sample-started-event
  {:event/type :workflow/started
   :event/id (random-uuid)
   :event/timestamp #inst "2026-03-08T18:15:46.570-00:00"
   :workflow/id sample-wf-id
   :workflow/spec sample-spec})

(def ^{:stratum 1} sample-phase-started-event
  {:event/type :workflow/phase-started
   :event/id (random-uuid)
   :event/timestamp #inst "2026-03-08T18:16:00.000-00:00"
   :workflow/id sample-wf-id
   :workflow/phase :analyze})

(def ^{:stratum 1} sample-agent-status-event
  {:event/type :agent/status
   :event/id (random-uuid)
   :workflow/id sample-wf-id
   :agent/id :codebase-analyzer
   :status/type :running
   :message "Analyzing test file structure"})

(def ^{:stratum 1} sample-phase-completed-event
  {:event/type :workflow/phase-completed
   :event/id (random-uuid)
   :event/timestamp #inst "2026-03-08T18:20:00.000-00:00"
   :workflow/id sample-wf-id
   :workflow/phase :analyze
   :phase/outcome :success
   :phase/duration-ms 240000
   :phase/artifacts [{:type :plan :plan/name "decomposition-plan"}]
   :phase/tokens 5000
   :phase/cost-usd 0.05})

(def ^{:stratum 1} sample-completed-event
  {:event/type :workflow/completed
   :event/id (random-uuid)
   :event/timestamp #inst "2026-03-08T18:30:00.000-00:00"
   :workflow/id sample-wf-id
   :workflow/status :success
   :workflow/duration-ms 900000})

;; A failed event using java.util.Date (the fix) — serializes cleanly as #inst
(def ^{:stratum 1} clean-failed-event
  {:event/type :workflow/failed
   :workflow/id sample-wf-id
   :workflow/failure-reason "NullPointerException in verify phase"
   :workflow/error-details {:message "NPE"
                            :anomaly {:anomaly/timestamp (java.util.Date.)}}})

(deftest ^{:stratum 1} safe-read-edn-handles-object-tags
  (testing "#object tags are parsed via tolerant reader instead of failing"
    (let [result (persistence/safe-read-edn failed-event-with-object-tags)]
      (is (some? result) "#object should parse now")
      (is (= :workflow/failed (:event/type result)))
      (is (= sample-wf-id (:workflow/id result)))
      (is (= "NullPointerException in verify phase"
             (:workflow/failure-reason result))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} read-events-parses-object-tags
  (testing "both standard and #object-containing lines are parsed"
    (let [dir (temp-dir)]
      (try
        (write-event-lines! dir sample-wf-id
                            [(pr-str sample-started-event)
                             failed-event-with-object-tags])
        (let [events (persistence/read-events
                      (io/file dir (str sample-wf-id ".edn")))]
          (is (= 2 (count events)) "both events should parse now")
          (is (= :workflow/started (:event/type (first events))))
          (is (= :workflow/failed (:event/type (second events)))))
        (finally (cleanup! dir))))))

(deftest ^{:stratum 2} detail-from-full-lifecycle
  (testing "detail-from-events builds phases, agents, artifacts from events"
    (let [events [sample-started-event
                  sample-phase-started-event
                  sample-agent-status-event
                  sample-phase-completed-event
                  sample-completed-event]
          detail (persistence/detail-from-events sample-wf-id events)]
      (is (= sample-wf-id (:workflow-id detail)))
      (is (= 1 (count (:phases detail))) "should have 1 phase")
      (is (= :analyze (:phase (first (:phases detail)))))
      (is (= :success (:status (first (:phases detail)))))
      (is (= 240000 (:duration-ms (first (:phases detail)))))
      (is (= 1 (count (:artifacts detail))) "should have 1 artifact")
      (is (= :plan (:type (first (:artifacts detail)))))
      (is (pos? (:tokens detail)))
      (is (some? (get-in detail [:evidence :intent :description]))))))

(deftest ^{:stratum 2} detail-from-started-only
  (testing "started-only workflow has intent but empty phases"
    (let [detail (persistence/detail-from-events sample-wf-id [sample-started-event])]
      (is (= sample-wf-id (:workflow-id detail)))
      (is (empty? (:phases detail)))
      (is (= "Decompose Large Test Files"
             (get-in detail [:evidence :intent :description]))))))

(deftest ^{:stratum 2} detail-from-failed-with-object-tags
  (testing "#object tags in failed event are now parsed — error is preserved"
    (let [dir (temp-dir)]
      (try
        (write-event-lines! dir sample-wf-id
                            [(pr-str sample-started-event)
                             failed-event-with-object-tags])
        (let [detail (persistence/load-workflow-detail sample-wf-id {:dir dir})]
          (is (some? detail) "should return non-nil detail")
          (is (some? (:error detail)) "error should be present now")
          (is (empty? (:phases detail)) "still no phase data"))
        (finally (cleanup! dir))))))

(deftest ^{:stratum 2} load-workflow-detail-full-lifecycle
  (testing "load-workflow-detail from disk returns populated detail"
    (let [dir (temp-dir)]
      (try
        (write-events! dir sample-wf-id
                       [sample-started-event
                        sample-phase-started-event
                        sample-agent-status-event
                        sample-phase-completed-event
                        sample-completed-event])
        (let [detail (persistence/load-workflow-detail sample-wf-id {:dir dir})]
          (is (some? detail))
          (is (= 1 (count (:phases detail))))
          (is (= :analyze (:phase (first (:phases detail)))))
          (is (= :success (:status (first (:phases detail)))))
          (is (= 900000 (:duration-ms detail))))
        (finally (cleanup! dir))))))

(deftest ^{:stratum 2} load-workflows-populates-detail-snapshot
  (testing "load-workflows includes :detail-snapshot on each workflow"
    (let [dir (temp-dir)]
      (try
        (write-events! dir sample-wf-id
                       [sample-started-event
                        sample-phase-started-event
                        sample-phase-completed-event
                        sample-completed-event])
        (let [workflows (persistence/load-workflows {:dir dir :limit 10})
              wf (first workflows)]
          (is (= 1 (count workflows)))
          (is (some? (:detail-snapshot wf)) ":detail-snapshot must be present")
          (is (= 1 (count (get-in wf [:detail-snapshot :phases])))
              "snapshot should have phases"))
        (finally (cleanup! dir))))))

(deftest ^{:stratum 2} indexed-loader-preserves-enough-for-detail
  (testing "load-workflows-indexed retains data for detail navigation"
    (let [dir (temp-dir)]
      (try
        (write-events! dir sample-wf-id
                       [sample-started-event
                        sample-phase-started-event
                        sample-phase-completed-event
                        sample-completed-event])
        ;; First load: builds index
        (let [wfs1 (persistence/load-workflows {:dir dir :limit 10})]
          (persistence/update-index! wfs1 {:dir dir}))
        ;; Second load: from index — snapshot is NOT in index
        (let [wfs2 (persistence/load-workflows-indexed {:dir dir :limit 10})
              wf (first wfs2)]
          (is (= 1 (count wfs2)))
          ;; Index entry won't have detail-snapshot — that's expected
          ;; But reload-workflow-detail should compensate
          (let [detail (persistence/load-workflow-detail (:id wf) {:dir dir})]
            (is (some? detail) "reload from disk should work")
            (is (= 1 (count (:phases detail))))))
        (finally (cleanup! dir))))))

(deftest ^{:stratum 2} workflow-detail-loaded-merges-into-model
  (testing ":msg/workflow-detail-loaded updates active detail in model"
    (let [;; Build a model with a workflow, then simulate being in detail view
          base-model (-> (model/init-model)
                         (update/update-model
                          [:msg/workflow-added {:workflow-id sample-wf-id
                                                :name "Test Workflow"
                                                :spec sample-spec}]))
          ;; Manually set up the detail view state (bypassing keybinding dispatch)
          model (-> base-model
                    (assoc :view :workflow-detail)
                    (assoc :detail {:workflow-id sample-wf-id
                                    :phases []
                                    :current-phase nil
                                    :agent-output ""
                                    :evidence nil
                                    :artifacts []
                                    :expanded-nodes #{}
                                    :focused-pane 0}))
          ;; Simulate the reload-workflow-detail effect completing
          detail (persistence/detail-from-events sample-wf-id
                                                 [sample-started-event
                                                  sample-phase-started-event
                                                  sample-agent-status-event
                                                  sample-phase-completed-event])
          updated (update/update-model model
                                       [:msg/workflow-detail-loaded
                                        {:workflow-id sample-wf-id :detail detail}])]
      (is (= 1 (count (get-in updated [:detail :phases])))
          "detail should have merged phases from loaded data")
      (is (= :analyze (:phase (first (get-in updated [:detail :phases]))))))))

(deftest ^{:stratum 2} derive-status-with-unparseable-terminal
  (testing "workflow with only started event derives :running status"
    (let [events [sample-started-event]]
      (is (= :running (persistence/derive-status events)))))

  (testing "workflow with completed event derives :success"
    (let [events [sample-started-event sample-completed-event]]
      (is (= :success (persistence/derive-status events))))))

(deftest ^{:stratum 2} event-file-to-workflow-roundtrip
  (testing "event-file->workflow builds a complete workflow summary"
    (let [dir (temp-dir)]
      (try
        (write-events! dir sample-wf-id
                       [sample-started-event
                        sample-phase-started-event
                        sample-phase-completed-event
                        sample-completed-event])
        (let [wf (persistence/event-file->workflow
                  (io/file dir (str sample-wf-id ".edn")))]
          (is (some? wf))
          (is (= sample-wf-id (:id wf)))
          (is (= "Decompose Large Test Files" (:name wf)))
          (is (= :success (:status wf)))
          (is (= 100 (:progress wf)))
          (is (some? (:detail-snapshot wf))))
        (finally (cleanup! dir))))))

(deftest ^{:stratum 2} clean-failed-event-roundtrips-through-edn
  (testing "failed events with java.util.Date timestamps serialize as clean EDN"
    (let [serialized (pr-str clean-failed-event)
          parsed (persistence/safe-read-edn serialized)]
      (is (some? parsed) "clean event should parse")
      (is (= :workflow/failed (:event/type parsed)))
      (is (= "NullPointerException in verify phase"
             (:workflow/failure-reason parsed)))
      (is (not (re-find #"#object" serialized))
          "serialized EDN must not contain #object tags")))

  (testing "full lifecycle with clean failed event preserves error in detail"
    (let [dir (temp-dir)]
      (try
        (write-events! dir sample-wf-id
                       [sample-started-event clean-failed-event])
        (let [detail (persistence/load-workflow-detail sample-wf-id {:dir dir})]
          (is (some? detail))
          (is (some? (:error detail)) "error should be preserved"))
        (finally (cleanup! dir))))))

;------------------------------------------------------------------------------ Archive

(deftest ^{:stratum 2} archive-workflows-moves-file-and-counts-test
  (let [dir (temp-dir)
        wf-id "wf-archive-ok"]
    (try
      (spit (io/file dir (str wf-id ".edn")) "{}")
      (let [result (persistence/archive-workflows! [wf-id] {:dir (str dir)})]
        (is (= 1 (:archived result)))
        (is (empty? (:errors result)))
        (is (not (.exists (io/file dir (str wf-id ".edn")))))
        (is (.exists (io/file dir "archive" (str wf-id ".edn")))))
      (finally
        (cleanup! (io/file dir "archive"))
        (cleanup! dir)))))

(deftest ^{:stratum 2} archive-workflows-reports-failed-move-test
  (testing "a move that fails is an error, not a silent success"
    (let [dir (temp-dir)
          wf-id "wf-archive-fail"
          arch (io/file dir "archive")]
      (try
        ;; A non-empty directory at the destination makes the move fail.
        (.mkdirs (io/file arch (str wf-id ".edn") "child"))
        (spit (io/file dir (str wf-id ".edn")) "{}")
        (persistence/write-index! {wf-id {:id wf-id}} {:dir (str dir)})
        (let [result (persistence/archive-workflows! [wf-id] {:dir (str dir)})]
          (is (= 0 (:archived result)))
          (is (= 1 (count (:errors result))))
          (is (.exists (io/file dir (str wf-id ".edn"))))
          (is (= {wf-id {:id wf-id}} (persistence/read-index {:dir (str dir)}))
              "the index entry is kept when the move fails"))
        (finally
          (.delete (io/file dir "index.edn"))
          (.delete (io/file arch (str wf-id ".edn") "child"))
          (.delete (io/file arch (str wf-id ".edn")))
          (.delete arch)
          (.delete (io/file dir (str wf-id ".edn")))
          (.delete dir))))))
