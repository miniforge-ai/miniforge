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
(ns ai.miniforge.operator.application-test
  "Intervention application layer (Phase D D-3) tests, including the
   Phase D verification-bar sequence: injected request file → consumer
   → applier → control-state flip → observable
   proposed→approved→dispatched→applied→verified event trail, and the
   no-live-runner failure path.

   D-3b adds the two mechanisms that reach past control-state: the
   resume launcher behind `:retry` / `:retry-from-phase` and the policy
   evaluator behind `:re-evaluate`. Both are verified by readback —
   reconstructing the launched run from its own event history, and
   finding a PolicyEvaluation in the materialized entity table that was
   not there before the publish."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.event-stream.interface :as es]
   [ai.miniforge.operator.application :as application]
   [ai.miniforge.operator.application.core :as core]
   [ai.miniforge.operator.consumer :as consumer]
   [ai.miniforge.operator.intervention :as intervention]
   [ai.miniforge.reliability.interface :as reliability]
   [ai.miniforge.supervisory-state.interface :as supervisory]
   [ai.miniforge.workflow.interface.checkpoints :as checkpoints]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.nio.file Files]
   [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

;------------------------------------------------------------------------------ Helpers
(def ^{:stratum 0} ^:const golden-pause-target-id
  "The workflow target id stamped by the Rust golden-fixture generator."
  "00000000-0000-4000-8000-0000000000aa")

(defn- ^{:stratum 0} find-workspace-root
  []
  (loop [dir (io/file (System/getProperty "user.dir")) hops 0]
    (cond
      (.exists (io/file dir "workspace.edn")) dir
      (or (nil? (.getParentFile dir)) (>= hops 8))
      (throw (ex-info "workspace.edn not found" {}))
      :else (recur (.getParentFile dir) (inc hops)))))

(defn- ^{:stratum 0} temp-events-dir
  ^java.io.File []
  (.toFile (Files/createTempDirectory "operator-application-test"
                                      (make-array FileAttribute 0))))

(defn- ^{:stratum 0} memory-stream []
  (es/create-event-stream {:sinks []}))

(defn- ^{:stratum 0} approved
  "Build an :approved intervention of `type` against `target-id`."
  [type target-id]
  (:intervention
   (intervention/approve
    (intervention/create-intervention
     {:intervention/type type
      :intervention/target-id target-id
      :intervention/requested-by "test@example.invalid"
      :intervention/request-source :tui}))))

(defn- ^{:stratum 0} state-trail
  [stream]
  (->> (es/get-events stream)
       (filter #(= consumer/state-changed-event-type (:event/type %)))
       (mapv :intervention/state)))

(defn- ^{:stratum 0} events-of-type
  [stream event-type]
  (filterv #(= event-type (:event/type %)) (es/get-events stream)))

(defn- ^{:stratum 0} failure-code
  [interv]
  (get-in interv [:intervention/details :failure/code]))

(defn- ^{:stratum 0} with-runner
  "Register a control-state for a fresh workflow id, run `f`, always
   deregister. Returns [workflow-id control-state result]."
  [f]
  (let [wid (str (random-uuid))
        cs (es/create-control-state)]
    (application/register-runner! wid {:control-state cs})
    (try
      [wid cs (f wid cs)]
      (finally
        (application/deregister-runner! wid)))))

(defn- ^{:stratum 0} with-degradation-manager
  [manager f]
  (let [manager-state (var-get #'application/process-degradation-manager)
        original @manager-state]
    (reset! manager-state manager)
    (try
      (f)
      (finally
        (reset! manager-state original)))))

(defn- ^{:stratum 0} with-mechanism-handle
  "Bind one of the process-scoped mechanism handles for the duration of
   `f`, restoring whatever was there before."
  [handle-var handle f]
  (let [handle-state (var-get handle-var)
        original @handle-state]
    (reset! handle-state handle)
    (try
      (f)
      (finally
        (reset! handle-state original)))))

;; -- Staged workflow history -- what a resume reconstructs from ------------
(defn- ^{:stratum 0} workflow-event
  [workflow-id event-type attrs]
  (merge {:event/id (random-uuid)
          :event/type event-type
          :event/timestamp (java.util.Date.)
          :event/sequence-number 0
          :workflow/id workflow-id}
         attrs))

(defn- ^{:stratum 0} stage-workflow-history!
  "Write `events` into the live layout `read-workflow-events-by-id`
   probes, through the production transit encoder. Returns workflow-id."
  [events-dir workflow-id events]
  (let [dir (io/file events-dir "live" (str workflow-id))]
    (.mkdirs dir)
    (doseq [[i event] (map-indexed vector events)]
      (spit (io/file dir (format "20261219T000000%03dZ-event.json" i))
            (es/serialize-event event)
            :encoding "UTF-8"))
    workflow-id))

(defn- ^{:stratum 0} with-checkpoint
  "Run `f` with `workflow-id` checkpointed, holding `phase-results`. A
   rewind keeps only phases whose results a checkpoint holds: history
   rebuilt from events is telemetry, not the output a re-run builds on."
  [workflow-id phase-results f]
  (let [load-checkpoint-data checkpoints/load-checkpoint-data]
    (with-redefs [checkpoints/load-checkpoint-data
                  (fn [run-id & opts]
                    (if (= (str workflow-id) (str run-id))
                      {:machine-snapshot {:execution/id workflow-id}
                       :phase-results phase-results
                       :manifest {}}
                      (apply load-checkpoint-data run-id opts)))]
      (f))))

(defn- ^{:stratum 0} recording-launcher
  "A resume launcher that records the plan it was handed and reports
   `run-id` as the run it started."
  [captured run-id]
  {:launch! (fn [plan] (reset! captured plan) {:resume/run-id run-id})})

(defn- ^{:stratum 0} policy-evals
  "PolicyEvaluation entities materialized from `stream`'s events through
   the canonical supervisory accumulator."
  [stream]
  (vals (:policy-evals (supervisory/apply-events supervisory/empty-table
                                                 (es/get-events stream)))))

(deftest ^{:stratum 0} register-runner-rejects-invalid-control-state
  (testing "runner wiring fails early instead of becoming an application error"
    (doseq [handles [{} {:control-state :not-an-atom} :not-a-map]]
      (let [result (application/register-runner! (random-uuid) handles)]
        (is (anomaly/anomaly? result))
        (is (= :invalid-input (:anomaly/type result)))))))

(deftest ^{:stratum 0} resume-launcher-registration-rejects-unusable-handles
  (testing "wiring fails early instead of becoming an application error"
    ;; `:launch! :kw` / a map are `ifn?` but not `fn?` — the old check
    ;; let them register and fail later; they must be rejected here.
    (doseq [handles [{} {:launch! "not-a-fn"} :not-a-map
                     {:launch! :a-keyword} {:launch! {:not "a fn"}}]]
      (let [result (application/register-resume-launcher! handles)]
        (is (anomaly/anomaly? result))
        (is (= :invalid-input (:anomaly/type result)))))))

(def ^{:stratum 0} ^:const golden-pr-target-id
  "PR target the re-evaluation tests score."
  "golden/synthetic#1")

(defn- ^{:stratum 0} failing-evaluation []
  {:evaluation/passed? false
   :evaluation/packs-applied [:golden-pack]
   :evaluation/violations [{:rule-id :golden/rule-001
                            :severity :medium
                            :category :process
                            :message "Golden synthetic violation"}]})

(deftest ^{:stratum 0} policy-evaluator-registration-rejects-a-non-function
  ;; string, keyword, and map are all NOT `fn?` (keyword/map are `ifn?`,
  ;; which the old check wrongly accepted).
  (doseq [bad ["not-a-fn" :a-keyword {:not "a fn"}]]
    (let [result (application/register-policy-evaluator! bad)]
      (is (anomaly/anomaly? result)
          (str "bad evaluator " (pr-str bad)))
      (is (= :invalid-input (:anomaly/type result))))))

(deftest ^{:stratum 0} ownership-filter-does-not-hide-invalid-request-types
  (is (true? (application/live-intervention-target?
              {:intervention/type :not-in-the-bounded-vocabulary
               :intervention/target-type :workflow
               :intervention/target-id (random-uuid)}))
      "unknown types must reach lifecycle validation and emit an anomaly")
  (is (true? (application/live-intervention-target?
              {:intervention/type :force-safe-mode
               :intervention/target-type :workflow
               :intervention/target-id (random-uuid)}))
      "mismatched known targets must not be deferred as unowned"))

(deftest ^{:stratum 0} retry-verbs-are-owned-without-a-live-runner
  ;; The consumer wires this predicate as `:accept?`. A retry's canonical
  ;; target type is `:workflow`, but the run it restarts has no live
  ;; runner by definition — gating retries on one deferred them on every
  ;; pass forever, never reaching the launcher-missing failure. They must
  ;; be claimable regardless of runner registration.
  (doseq [verb [:retry :retry-from-phase]]
    (is (true? (application/live-intervention-target?
                {:intervention/type verb
                 :intervention/target-type :workflow
                 :intervention/target-id (random-uuid)}))
        (str verb " must be owned even with no live runner for its target"))))

(deftest ^{:stratum 0} cancel-sources-map-onto-n3
  (doseq [[source expected] {:cli :cli :tui :tui :native-app :tui :api :api
                             :dashboard :api :meta-agent :supervisor :unknown :api}]
    (is (= {:cancel/requested-by "op" :cancel/source expected}
           (core/intervention-cancellation {:intervention/requested-by "op"
                                            :intervention/request-source source
                                            :intervention/justification "why"}))
        (str source))))

(deftest ^{:stratum 0} a-control-action-cancel-reports-its-action
  (let [action-id (random-uuid)]
    (doseq [id [action-id (str action-id)]]
      (is (= {:cancel/requested-by "op" :cancel/source :control-action :action/id action-id}
             (core/intervention-cancellation {:intervention/requested-by "op"
                                              :intervention/request-source :dashboard
                                              :intervention/details {:action/id id}})))))
  (is (= "42" (:cancel/requested-by (core/intervention-cancellation
                                     {:intervention/requested-by 42
                                      :intervention/request-source :native-app})))
      "a requester read off the wire as a non-string still records a string"))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} stage-golden!
  [events-dir fixture-name]
  (let [target (io/file events-dir "operator" fixture-name)]
    (io/make-parents target)
    (spit target
          (slurp (io/file (find-workspace-root)
                          "contracts" "operator-events" "golden"
                          fixture-name)
                 :encoding "UTF-8")
          :encoding "UTF-8")))

(defn- ^{:stratum 1} with-resume-launcher
  [launcher f]
  (with-mechanism-handle #'application/process-resume-launcher launcher f))

(defn- ^{:stratum 1} with-policy-evaluator
  [evaluate f]
  (with-mechanism-handle #'application/process-policy-evaluator evaluate f))

(defn- ^{:stratum 1} stage-two-phase-run!
  "A run that completed `:explore` then `:plan` and stopped. Its phase
   history is exactly #{:explore :plan} — anything else a
   `retry-from-phase` names must be rejected."
  [events-dir workflow-id]
  (stage-workflow-history!
   events-dir workflow-id
   [(workflow-event workflow-id :workflow/started
                    {:workflow/spec {:workflow-type :canonical-sdlc
                                     :version "1.0.0"}})
    (workflow-event workflow-id :workflow/phase-completed
                    {:workflow/phase :explore :phase/outcome :success})
    (workflow-event workflow-id :workflow/phase-completed
                    {:workflow/phase :plan :phase/outcome :success})]))

;------------------------------------------------------------------------------ Control-state verbs verify by readback
(deftest ^{:stratum 1} resume-flips-paused-off
  (with-runner
    (fn [wid cs]
      (es/pause! cs)
      (let [stream (memory-stream)
            result (application/apply-intervention! stream (approved :resume wid))]
        (is (false? (es/paused? cs)))
        (is (= :verified (:intervention/state result)))))))

(deftest ^{:stratum 1} cancel-sets-stopped
  (with-runner
    (fn [wid cs]
      (let [stream (memory-stream)
            result (application/apply-intervention! stream (approved :cancel wid))]
        (is (true? (es/cancelled? cs)))
        (is (= {:cancel/requested-by "test@example.invalid" :cancel/source :tui}
               (es/cancellation cs))
            "the cancel records who asked and from where, for :workflow/cancelled")
        (is (= :verified (:intervention/state result)))))))

;------------------------------------------------------------------------------ No-effect and unwired verbs
(deftest ^{:stratum 1} acknowledge-verifies-without-a-runner
  (let [stream (memory-stream)
        result (application/apply-intervention!
                stream (approved :acknowledge (str (random-uuid))))]
    (is (= :verified (:intervention/state result)))
    (is (= [:dispatched :applied :verified] (state-trail stream)))))

(deftest ^{:stratum 1} verbs-without-a-mechanism-fail-not-implemented
  (testing "waive has no Waiver store to write to; request-replan is D-7"
    (doseq [[verb target-id] [[:waive (str (random-uuid))]
                              [:request-replan (str (random-uuid))]]]
      (let [stream (memory-stream)
            result (application/apply-intervention! stream
                                                    (approved verb target-id))]
        (is (= :failed (:intervention/state result))
            (str verb " must fail rather than park"))
        (is (= :not-implemented (failure-code result)))))))

(deftest ^{:stratum 1} safe-mode-without-manager-fails-typed
  (with-degradation-manager
    nil
    (fn []
      (let [stream (memory-stream)
            result (application/apply-intervention!
                    stream (approved :force-safe-mode "degradation"))]
        (is (= :failed (:intervention/state result)))
        (is (= :no-degradation-manager (failure-code result)))))))

(deftest ^{:stratum 1} safe-mode-verifies-manual-entry-and-exit-by-readback
  (let [stream (memory-stream)
        manager (reliability/create-degradation-manager stream)
        target-id "degradation"]
    (with-degradation-manager
      manager
      (fn []
        (let [entered (application/apply-intervention!
                       stream (approved :force-safe-mode target-id))
              safe-mode-events (events-of-type stream :safe-mode/entered)]
          (is (= :verified (:intervention/state entered)))
          (is (= :safe-mode (reliability/degradation-mode manager)))
          (is (= :manual (:safe-mode/trigger (first safe-mode-events))))
          (let [exited (application/apply-intervention!
                        stream (approved :exit-safe-mode target-id))]
            (is (= :verified (:intervention/state exited)))
            (is (= :nominal (reliability/degradation-mode manager)))
            (is (= {:verb :exit-safe-mode
                    :observed :nominal
                    :expected :nominal}
                   (:intervention/outcome exited)))))))))

;------------------------------------------------------------------------------ Registry
(deftest ^{:stratum 1} registry-round-trip
  (let [wid (str (random-uuid))
        stream (memory-stream)]
    (is (false? (application/live-runner? wid)))
    (application/register-runner! wid {:control-state (es/create-control-state)
                                       :event-stream stream})
    (is (true? (application/live-runner? wid)))
    (is (identical? stream
                    (application/live-intervention-stream
                     {:intervention/type :pause
                      :intervention/target-id wid})))
    (application/deregister-runner! wid)
    (application/deregister-runner! wid)
    (is (false? (application/live-runner? wid)))))

(defn- ^{:stratum 1} awaited-retry!
  "Apply a `:retry` of `workflow-id` (staged in `events-dir`) on its own
   stream through `launcher`; returns the stream."
  [events-dir workflow-id launcher]
  (let [stream (memory-stream)]
    (with-mechanism-handle #'application/process-resume-launcher
      (assoc launcher :events-dir events-dir)
      #(application/apply-intervention! stream (approved :retry (str workflow-id))))
    stream))

;------------------------------------------------------------------------------ Layer 2

;------------------------------------------------------------------------------ Phase D verification bar — request file → paused workflow
(deftest ^{:stratum 2} injected-request-file-pauses-the-registered-runner
  (let [events-dir (temp-events-dir)
        stream (memory-stream)
        cs (es/create-control-state)]
    (application/register-runner! golden-pause-target-id {:control-state cs})
    (try
      (stage-golden! events-dir "pause.transit.json")
      (is (= {:routed 1 :skipped 0 :anomalies 0}
             (consumer/consume-pass! {:events-dir events-dir
                                      :stream stream
                                      :apply! application/apply-intervention!})))
      (is (true? (es/paused? cs)) "the runner's control-state actually flipped")
      (is (= [:approved :dispatched :applied :verified] (state-trail stream))
          "the full lifecycle trail is observable on the stream")
      (finally
        (application/deregister-runner! golden-pause-target-id)))))

(deftest ^{:stratum 2} no-live-runner-fails-typed
  (let [events-dir (temp-events-dir)
        stream (memory-stream)]
    (stage-golden! events-dir "pause.transit.json")
    ;; Nothing registered for the fixture's target id.
    (consumer/consume-pass! {:events-dir events-dir
                             :stream stream
                             :apply! application/apply-intervention!})
    (is (= [:approved :dispatched :failed] (state-trail stream)))
    (let [failed (->> (es/get-events stream)
                      (filter #(= :failed (:intervention/state %)))
                      first)]
      (is (string? (:intervention/reason failed))
          "the schema-facing reason is localized text")
      (is (= :no-live-runner (failure-code failed))
          "the machine-readable failure code remains typed"))))

;------------------------------------------------------------------------------ Retry — resume machinery (D-3b)
(deftest ^{:stratum 2} retry-without-a-launcher-fails-typed
  (with-resume-launcher
    nil
    (fn []
      (let [stream (memory-stream)
            result (application/apply-intervention!
                    stream (approved :retry (str (random-uuid))))]
        (is (= :failed (:intervention/state result)))
        (is (= :no-resume-launcher (failure-code result)))))))

(deftest ^{:stratum 2} marked-manifest-prevents-event-only-retry
  (let [events-dir (temp-events-dir)
        workflow-id (random-uuid)
        captured (atom nil)]
    (stage-two-phase-run! events-dir workflow-id)
    (with-resume-launcher
      (assoc (recording-launcher captured (random-uuid)) :events-dir events-dir)
      (fn []
        (doseq [snapshot [nil (anomaly/anomaly :fault "Unreadable snapshot" {})]
                manifest [{:record/binding {}} (anomaly/anomaly :unsupported "Newer format" {})]
                verb [:retry :retry-from-phase]]
          (with-redefs [checkpoints/load-checkpoint-data (constantly snapshot)
                        checkpoints/read-checkpoint-manifest (constantly manifest)]
            (let [intervention (assoc (approved verb (str workflow-id)) :intervention/details {"phase" "plan"})
                  result (application/apply-intervention! (memory-stream) intervention)]
              (is (= :failed (:intervention/state result)))
              (is (= :attested-history (failure-code result)))
              (is (nil? @captured)))))))))

(deftest ^{:stratum 2} retry-must-check-the-recorded-root-and-original-snapshot
  (let [events-dir (temp-events-dir)
        workflow-id (random-uuid)
        captured (atom nil)
        root "/recorded/checkpoints"
        unknown (anomaly/anomaly :unavailable "Unknown root" {})
        newer (anomaly/anomaly :unsupported "Unsupported snapshot" {})]
    (stage-two-phase-run! events-dir workflow-id)
    (with-resume-launcher
      (assoc (recording-launcher captured (random-uuid)) :events-dir events-dir)
      (fn []
        (doseq [[location loaded manifest] [[root nil {:record/binding {}}] [root newer {}] [unknown nil nil]]]
          (with-redefs [checkpoints/run-checkpoint-root (constantly location)
                        checkpoints/load-checkpoint-data (fn [_ & [opts]] (when (= root (:checkpoint/root opts)) loaded))
                        checkpoints/read-checkpoint-manifest (fn [_ & [opts]]
                                                               (when (= root (:checkpoint/root opts)) manifest))]
            (let [result (application/apply-intervention! (memory-stream) (approved :retry (str workflow-id)))]
              (is (= :attested-history (failure-code result)))
              (is (nil? @captured)))))))))

(deftest ^{:stratum 2} retry-from-phase-rewinds-and-verifies-by-readback
  (let [events-dir (temp-events-dir)
        workflow-id (random-uuid)
        resumed-id (random-uuid)
        captured (atom nil)]
    (stage-two-phase-run! events-dir workflow-id)
    ;; The launcher's run is observable in the event history the resume
    ;; machinery itself reads — that is what `verified` asserts.
    (stage-two-phase-run! events-dir resumed-id)
    (with-checkpoint workflow-id {:explore {:status :success} :plan {:status :success}}
      #(with-resume-launcher
         (assoc (recording-launcher captured resumed-id) :events-dir events-dir)
         (fn []
           (let [stream (memory-stream)
                 interv (assoc (approved :retry-from-phase (str workflow-id))
                               :intervention/details {"phase" "plan"})
                 result (application/apply-intervention! stream interv)]
             (is (= :verified (:intervention/state result)))
             (is (= [:dispatched :applied :verified] (state-trail stream)))
             (is (= :plan (:resume/from-phase @captured))
                 "the wire's string-keyed `phase` detail resolves to a phase keyword")
             (is (= [:explore] (:resume/completed-phases @captured))
                 "rewinding to :plan re-runs :plan and everything after it")
             (is (nil? (:resume/machine-snapshot @captured))
                 "a rewind must not restore an FSM snapshot parked past the target")
             (is (= :canonical-sdlc (:resume/workflow-type @captured)))))))))

(deftest ^{:stratum 2} injected-safe-mode-file-uses-the-process-degradation-manager
  (let [events-dir (temp-events-dir)
        stream (memory-stream)
        manager (reliability/create-degradation-manager stream)]
    (with-degradation-manager
      manager
      (fn []
        (stage-golden! events-dir "force-safe-mode.transit.json")
        (is (= {:routed 1 :skipped 0 :anomalies 0}
               (consumer/consume-pass! {:events-dir events-dir
                                        :stream stream
                                        :apply! application/apply-intervention!})))
        (is (= :safe-mode (reliability/degradation-mode manager)))
        (is (= :manual
               (:safe-mode/trigger
                (first (events-of-type stream :safe-mode/entered)))))
        (is (= [:approved :dispatched :applied :verified]
               (state-trail stream)))))))

(deftest ^{:stratum 2} retry-keeps-the-fsm-snapshot-and-the-full-completed-set
  (let [events-dir (temp-events-dir)
        workflow-id (random-uuid)
        captured (atom nil)]
    (stage-two-phase-run! events-dir workflow-id)
    (with-resume-launcher
      (assoc (recording-launcher captured workflow-id) :events-dir events-dir)
      (fn []
        (let [stream (memory-stream)
              result (application/apply-intervention!
                      stream (approved :retry (str workflow-id)))]
          (is (= :verified (:intervention/state result)))
          (is (nil? (:resume/from-phase @captured)))
          (is (= [:explore :plan] (:resume/completed-phases @captured))))))))

(deftest ^{:stratum 2} retry-without-reconstructable-history-fails-typed
  (let [events-dir (temp-events-dir)]
    (with-resume-launcher
      {:launch! (fn [_plan] {:resume/run-id (random-uuid)})
       :events-dir events-dir}
      (fn []
        (let [stream (memory-stream)
              result (application/apply-intervention!
                      stream (approved :retry (str (random-uuid))))]
          (is (= :failed (:intervention/state result)))
          (is (= :no-resume-context (failure-code result))
              "a target with no events must not be guessed into a plan"))))))

(deftest ^{:stratum 2} retry-from-phase-without-a-phase-detail-fails-typed
  (let [events-dir (temp-events-dir)
        workflow-id (random-uuid)]
    (stage-two-phase-run! events-dir workflow-id)
    (with-resume-launcher
      {:launch! (fn [_plan] {:resume/run-id (random-uuid)})
       :events-dir events-dir}
      (fn []
        (let [stream (memory-stream)
              result (application/apply-intervention!
                      stream (approved :retry-from-phase (str workflow-id)))]
          (is (= :failed (:intervention/state result)))
          (is (= :missing-phase (failure-code result))))))))

(deftest ^{:stratum 2} retry-from-phase-rejects-a-phase-the-run-never-reached
  (let [events-dir (temp-events-dir)
        workflow-id (random-uuid)
        launched (atom false)]
    (stage-two-phase-run! events-dir workflow-id)
    (with-resume-launcher
      {:launch! (fn [_plan] (reset! launched true) {:resume/run-id (random-uuid)})
       :events-dir events-dir}
      (fn []
        (let [stream (memory-stream)
              interv (assoc (approved :retry-from-phase (str workflow-id))
                            :intervention/details {"phase" "implement"})
              result (application/apply-intervention! stream interv)]
          (is (= :failed (:intervention/state result)))
          (is (= :unknown-phase (failure-code result)))
          (is (false? @launched)
              "an unvalidated phase must never reach the launcher"))))))

(deftest ^{:stratum 2} retry-from-phase-refuses-a-rewind-without-checkpointed-results
  (let [events-dir (temp-events-dir)
        workflow-id (random-uuid)
        launched (atom false)]
    ;; History from events only: :explore's result is telemetry, not the
    ;; output a re-run of :plan would build on.
    (stage-two-phase-run! events-dir workflow-id)
    (with-resume-launcher
      {:launch! (fn [_plan] (reset! launched true) {:resume/run-id (random-uuid)})
       :events-dir events-dir}
      (fn []
        (let [stream (memory-stream)
              interv (assoc (approved :retry-from-phase (str workflow-id))
                            :intervention/details {"phase" "plan"})
              result (application/apply-intervention! stream interv)]
          (is (= :failed (:intervention/state result)))
          (is (= :phase-results-not-checkpointed (failure-code result)))
          (is (= [:explore] (get-in result [:intervention/details :resume/phases])))
          (is (re-find #"explore" (str (:intervention/reason result)))
              "the failed chip names the phases, not a log to go and read")
          (is (false? @launched) "refused before any mf resume is spawned"))))))

(deftest ^{:stratum 2} retry-launcher-reporting-no-run-fails-typed
  (let [events-dir (temp-events-dir)
        workflow-id (random-uuid)]
    (stage-two-phase-run! events-dir workflow-id)
    (with-resume-launcher
      {:launch! (fn [_plan] nil) :events-dir events-dir}
      (fn []
        (let [stream (memory-stream)
              result (application/apply-intervention!
                      stream (approved :retry (str workflow-id)))]
          (is (= :failed (:intervention/state result)))
          (is (= :resume-not-dispatched (failure-code result))))))))

(deftest ^{:stratum 2} retry-verification-is-a-readback-not-the-launchers-word
  (testing "a launcher reporting a run that never started fails the readback"
    (let [events-dir (temp-events-dir)
          workflow-id (random-uuid)]
      (stage-two-phase-run! events-dir workflow-id)
      (with-resume-launcher
        {:launch! (fn [_plan] {:resume/run-id (random-uuid)})
         :events-dir events-dir}
        (fn []
          (let [stream (memory-stream)
                result (application/apply-intervention!
                        stream (approved :retry (str workflow-id)))]
            (is (= :failed (:intervention/state result)))
            (is (= :resume-readback-mismatch (failure-code result)))
            (is (= [:dispatched :applied :failed] (state-trail stream))
                "the failure lands after :applied — the dispatch did happen")))))))

(deftest ^{:stratum 2} a-throwing-launcher-becomes-a-failed-intervention
  (testing "a mechanism that blows up must not abort the consumer's pass"
    (let [events-dir (temp-events-dir)
          workflow-id (random-uuid)]
      (stage-two-phase-run! events-dir workflow-id)
      (with-resume-launcher
        {:launch! (fn [_plan] (throw (ex-info "launcher exploded" {})))
         :events-dir events-dir}
        (fn []
          (let [stream (memory-stream)
                result (application/apply-intervention!
                        stream (approved :retry (str workflow-id)))]
            (is (= :failed (:intervention/state result)))
            (is (= :application-error (failure-code result)))))))))

(deftest ^{:stratum 2} injected-retry-from-phase-file-drives-the-resume-launcher
  (testing "the Rust-produced golden fixture reaches the resume mechanism"
    (let [events-dir (temp-events-dir)
          stream (memory-stream)
          resumed-id (random-uuid)
          captured (atom nil)]
      (stage-golden! events-dir "retry-from-phase.transit.json")
      (stage-workflow-history!
       events-dir golden-pause-target-id
       [(workflow-event (parse-uuid golden-pause-target-id) :workflow/started
                        {:workflow/spec {:workflow-type :canonical-sdlc}})
        (workflow-event (parse-uuid golden-pause-target-id) :workflow/phase-completed
                        {:workflow/phase :explore :phase/outcome :success})
        (workflow-event (parse-uuid golden-pause-target-id) :workflow/phase-completed
                        {:workflow/phase :implement :phase/outcome :failure})])
      (stage-two-phase-run! events-dir resumed-id)
      (with-checkpoint golden-pause-target-id {:explore {:status :success} :implement {:status :failure}}
        #(with-resume-launcher
           (assoc (recording-launcher captured resumed-id) :events-dir events-dir)
           (fn []
             (is (= {:routed 1 :skipped 0 :anomalies 0}
                    (consumer/consume-pass! {:events-dir events-dir
                                             :stream stream
                                             :apply! application/apply-intervention!})))
             (is (= :implement (:resume/from-phase @captured))
                 "the fixture's `phase` detail survives the wire round-trip")
             (is (= [:approved :dispatched :applied :verified]
                    (state-trail stream)))))))))

(deftest ^{:stratum 2} retry-passes-the-production-ownership-gate
  ;; Regression: the runner wires `:accept? live-intervention-target?`,
  ;; but every other consume-pass! test omits `:accept?` and so runs the
  ;; accept-everything default — the ownership gate the runner actually
  ;; uses was never exercised in the consume path. A retry's runner is
  ;; gone by definition, so the gate deferred it on every pass and it
  ;; never reached the launcher. Drive the real gate here.
  (testing "with the launcher registered the retry is claimed and verified"
    (let [events-dir (temp-events-dir)
          stream (memory-stream)
          resumed-id (random-uuid)
          captured (atom nil)]
      (stage-golden! events-dir "retry-from-phase.transit.json")
      (stage-workflow-history!
       events-dir golden-pause-target-id
       [(workflow-event (parse-uuid golden-pause-target-id) :workflow/started
                        {:workflow/spec {:workflow-type :canonical-sdlc}})
        (workflow-event (parse-uuid golden-pause-target-id) :workflow/phase-completed
                        {:workflow/phase :explore :phase/outcome :success})
        (workflow-event (parse-uuid golden-pause-target-id) :workflow/phase-completed
                        {:workflow/phase :implement :phase/outcome :failure})])
      (stage-two-phase-run! events-dir resumed-id)
      (with-checkpoint golden-pause-target-id {:explore {:status :success} :implement {:status :failure}}
        #(with-resume-launcher
           (assoc (recording-launcher captured resumed-id) :events-dir events-dir)
           (fn []
             (is (= {:routed 1 :skipped 0 :anomalies 0}
                    (consumer/consume-pass!
                     {:events-dir events-dir
                      :stream stream
                      :apply! application/apply-intervention!
                      :accept? application/live-intervention-target?}))
                 "the ownership gate must claim the retry, not defer it")
             (is (= [:approved :dispatched :applied :verified]
                    (state-trail stream))))))))
  (testing "with no launcher the retry is still claimed and fails typed, never parks"
    (let [events-dir (temp-events-dir)
          stream (memory-stream)]
      (stage-golden! events-dir "retry-from-phase.transit.json")
      (with-resume-launcher
        nil
        (fn []
          (is (= {:routed 1 :skipped 0 :anomalies 0}
                 (consumer/consume-pass!
                  {:events-dir events-dir
                   :stream stream
                   :apply! application/apply-intervention!
                   :accept? application/live-intervention-target?}))
              "a launcher-less retry is claimed and resolved, not parked forever")
          (is (= :no-resume-launcher
                 (get-in (last (filterv #(= consumer/state-changed-event-type
                                            (:event/type %))
                                        (es/get-events stream)))
                         [:intervention/details :failure/code]))
              "the claimed retry ends in a typed failure, a visible red chip")
          (is (= [:approved :dispatched :failed] (state-trail stream))))))))

(deftest ^{:stratum 2} re-evaluate-without-an-evaluator-fails-typed
  (with-policy-evaluator
    nil
    (fn []
      (let [stream (memory-stream)
            result (application/apply-intervention!
                    stream (approved :re-evaluate golden-pr-target-id))]
        (is (= :failed (:intervention/state result)))
        (is (= :no-policy-evaluator (failure-code result))
            "no verdict is invented when nothing can compute one")
        (is (empty? (events-of-type stream :gate/failed))
            "and nothing is published on the target's behalf")))))

(deftest ^{:stratum 2} re-evaluate-writes-a-new-policy-evaluation
  (let [captured (atom nil)]
    (with-policy-evaluator
      (fn [request] (reset! captured request) (failing-evaluation))
      (fn []
        (let [stream (memory-stream)
              result (application/apply-intervention!
                      stream (approved :re-evaluate golden-pr-target-id))
              evals (policy-evals stream)]
          (is (= :verified (:intervention/state result)))
          (is (= [:dispatched :applied :verified] (state-trail stream)))
          (is (= golden-pr-target-id (:policy/target-id @captured))
              "the evaluator is asked about the intervention's target")
          (is (= 1 (count evals)) "exactly one PolicyEvaluation materialized")
          (is (= (get-in result [:intervention/outcome :policy-eval/id])
                 (:policy-eval/id (first evals)))
              "the verified outcome names the record that was written")
          (is (= ["golden-pack"] (:policy-eval/packs-applied (first evals)))
              "keyword pack ids coerce to plain strings on the record"))))))

(deftest ^{:stratum 2} re-evaluate-coerces-mixed-pack-id-forms-to-strings
  (testing "packs arrive as string / keyword / namespaced-keyword / symbol"
    (with-policy-evaluator
      (fn [_request]
        {:evaluation/passed? true
         :evaluation/packs-applied ["core" :security :org/house 'legacy]
         :evaluation/violations []})
      (fn []
        (let [stream (memory-stream)
              _ (application/apply-intervention!
                 stream (approved :re-evaluate golden-pr-target-id))
              packs (:policy-eval/packs-applied (first (policy-evals stream)))]
          (is (= ["core" "security" "org/house" "legacy"] packs)
              "every form becomes its plain string, namespace preserved"))))))

(deftest ^{:stratum 2} re-evaluate-with-an-invalid-verdict-fails-and-publishes-nothing
  (testing "a nil / non-map / verdict-less evaluator result is not a verdict"
    (doseq [bad [nil
                 "not-a-map"
                 {}                                  ; missing :evaluation/passed?
                 {:evaluation/passed? "true"}        ; non-boolean verdict
                 {:evaluation/violations []}]]       ; violations but no verdict
      (with-policy-evaluator
        (fn [_request] bad)
        (fn []
          (let [stream (memory-stream)
                result (application/apply-intervention!
                        stream (approved :re-evaluate golden-pr-target-id))]
            (is (= :failed (:intervention/state result))
                (str "invalid evaluator result must fail the intervention: "
                     (pr-str bad)))
            (is (= :invalid-policy-evaluation (failure-code result)))
            (is (empty? (events-of-type stream :gate/failed))
                "no bogus :gate/failed record is minted")
            (is (empty? (policy-evals stream))
                "no PolicyEvaluation is materialized from a non-verdict")))))))

(deftest ^{:stratum 2} re-evaluation-adds-a-record-rather-than-mutating-one
  (testing "N5-delta-1 §12.2: completed evaluations are immutable"
    (with-policy-evaluator
      (fn [_request] (failing-evaluation))
      (fn []
        (let [stream (memory-stream)
              first-result (application/apply-intervention!
                            stream (approved :re-evaluate golden-pr-target-id))
              second-result (application/apply-intervention!
                             stream (approved :re-evaluate golden-pr-target-id))
              eval-ids (mapv :policy-eval/id (policy-evals stream))]
          (is (= :verified (:intervention/state first-result)))
          (is (= :verified (:intervention/state second-result)))
          (is (= 2 (count (set eval-ids)))
              "the second re-evaluation is a second record with a fresh id"))))))

(deftest ^{:stratum 2} a-throwing-evaluator-becomes-a-failed-intervention
  (with-policy-evaluator
    (fn [_request] (throw (ex-info "evaluator exploded" {})))
    (fn []
      (let [stream (memory-stream)
            result (application/apply-intervention!
                    stream (approved :re-evaluate golden-pr-target-id))]
        (is (= :failed (:intervention/state result)))
        (is (= :application-error (failure-code result)))
        (is (empty? (policy-evals stream))
            "a throwing evaluator writes no PolicyEvaluation")))))

;------------------------------------------------------------------------------ Retry verification off the consumer's pass
(deftest ^{:stratum 2} an-awaited-retry-is-verified-off-the-pass
  (let [events-dir (temp-events-dir)
        workflow-id (random-uuid)
        resumed-id (random-uuid)
        release (promise)]
    (stage-two-phase-run! events-dir workflow-id)
    (stage-two-phase-run! events-dir resumed-id)
    (with-resume-launcher
      {:launch! (fn [_plan] {:resume/run-id resumed-id})
       :await-start! (fn [launch] @release launch)
       :events-dir events-dir}
      (fn []
        (let [stream (memory-stream)
              result (application/apply-intervention! stream (approved :retry (str workflow-id)))]
          (is (= :dispatched (:intervention/state result)) "the pass is not held while the run starts")
          (deliver release :started)
          (application/stop-verifications!)
          (is (= [:dispatched :applied :verified] (state-trail stream))))))))

(deftest ^{:stratum 2} launcher-failures-carry-their-code-and-reason
  (let [events-dir (temp-events-dir)
        workflow-id (random-uuid)
        refusal (fn [code] (anomaly/anomaly :conflict "refused" {:failure/code code
                                                                 :failure/reason :exited
                                                                 :failure/log "/tmp/r.log"
                                                                 :resume/pid 42}))
        run! (fn [launcher]
               (with-resume-launcher
                 (assoc launcher :events-dir events-dir)
                 (fn []
                   (let [stream (memory-stream)]
                     (application/apply-intervention! stream (approved :retry (str workflow-id)))
                     (application/stop-verifications!)
                     (last (events-of-type stream consumer/state-changed-event-type))))))]
    (stage-two-phase-run! events-dir workflow-id)
    (testing "a refusal at launch names its code; one the lifecycle does not know is not trusted"
      (is (= :resume-in-flight (failure-code (run! {:launch! (fn [_] (refusal :resume-in-flight))}))))
      (is (= 42 (get-in (run! {:launch! (fn [_] (refusal :resume-in-flight))})
                        [:intervention/details :resume/pid])))
      (is (= :resume-not-dispatched (failure-code (run! {:launch! (fn [_] (refusal :made-up))}))))
      (let [superseded (run! {:launch! (fn [_] (anomaly/anomaly :conflict "refused"
                                                                {:failure/code :resume-superseded
                                                                 :resume/latest-attempt "attempt-2"}))})]
        (is (= :resume-superseded (failure-code superseded)))
        (is (re-find #"attempt-2" (:intervention/reason superseded)) "names the attempt to retry instead")))
    (testing "a run that never starts fails with the launcher's reason and log"
      (let [failed (run! {:launch! (fn [_] {:resume/run-id (random-uuid)})
                          :await-start! (fn [_] (refusal :resume-not-started))})]
        (is (= :resume-not-started (failure-code failed)))
        (is (= :exited (get-in failed [:intervention/details :failure/reason])))
        (is (re-find #"exited.*/tmp/r\.log" (:intervention/reason failed)))))))

(deftest ^{:stratum 2} a-verification-cut-short-by-a-stop-is-finished-after-a-restart
  (let [events-dir (temp-events-dir)
        workflow-id (random-uuid)
        resumed-id (random-uuid)
        waiting (promise)
        settled (atom [])
        launcher {:launch! (fn [_] {:resume/run-id resumed-id})
                  :await-start! (fn [launch]
                                  (deliver waiting true)
                                  (try (Thread/sleep 60000) launch
                                       (catch InterruptedException _ {:resume/pending? true})))
                  :settle! (fn [_launch final] (swap! settled conj (:intervention/state final)))
                  :events-dir events-dir}]
    (stage-two-phase-run! events-dir workflow-id)
    (stage-two-phase-run! events-dir resumed-id)
    (with-redefs [consumer/stop-drain-ms 50]
      (with-resume-launcher
        launcher
        (fn []
          (let [stream (memory-stream)
                dispatched (application/apply-intervention! stream (approved :retry (str workflow-id)))]
            @waiting
            (application/stop-verifications!)
            (testing "a stop records nothing: the retry stays dispatched and unsettled"
              (is (= [:dispatched] (state-trail stream)))
              (is (empty? @settled)))
            (testing "after a restart the recorded launch is verified and settled"
              (with-resume-launcher
                (assoc launcher :await-start! identity)
                (fn []
                  (application/verify-launched-resume! stream dispatched {:resume/run-id resumed-id})
                  (application/stop-verifications!)
                  (is (= [:dispatched :applied :verified] (state-trail stream)))
                  (is (= [:verified] @settled)))))))))))

(deftest ^{:stratum 2} an-evaluator-refusal-is-not-an-invalid-verdict
  (with-policy-evaluator
    (fn [_request] (anomaly/anomaly :not-found "no packs" {:failure/reason :no-policy-packs}))
    (fn []
      (let [stream (memory-stream)
            result (application/apply-intervention!
                    stream (approved :re-evaluate golden-pr-target-id))]
        (is (= :policy-evaluation-refused (failure-code result)))
        (is (= :no-policy-packs (get-in result [:intervention/details :failure/reason])))
        (is (re-find #"no-policy-packs" (:intervention/reason result)))
        (is (empty? (policy-evals stream)))))))

;; -- The verification pool ------------------------------------------------
(deftest ^{:stratum 2} the-launch-the-wait-returns-is-read-back-and-settled
  (let [events-dir (temp-events-dir)
        workflow-id (random-uuid)
        resumed-id (random-uuid)
        settled (promise)]
    (stage-two-phase-run! events-dir workflow-id)
    (stage-two-phase-run! events-dir resumed-id)
    (let [stream (awaited-retry! events-dir workflow-id
                                 {:launch! (fn [_] {:resume/run-id (random-uuid)})
                                  :await-start! #(assoc % :resume/run-id resumed-id :resume/observed? true)
                                  :settle! (fn [launch final] (deliver settled [launch (:intervention/state final)]))})]
      (application/stop-verifications!)
      (is (= [:dispatched :applied :verified] (state-trail stream))
          "read back under the run id the wait observed, not the one first reported")
      (is (= [{:resume/run-id resumed-id :resume/observed? true} :verified]
             (deref settled 1000 nil))))))

(deftest ^{:stratum 2} a-submission-racing-a-stop-never-fails-the-launched-retry
  (testing "a submitter holding the pool a stop shut down lands on a fresh one"
    (let [events-dir (temp-events-dir)
          workflow-id (random-uuid)
          resumed-id (random-uuid)]
      (stage-two-phase-run! events-dir workflow-id)
      (stage-two-phase-run! events-dir resumed-id)
      (application/stop-verifications!)
      (reset! (var-get #'core/verification-pool)
              (doto ^java.util.concurrent.ExecutorService (#'core/new-verification-pool) .shutdown))
      (let [stream (awaited-retry! events-dir workflow-id {:launch! (fn [_] {:resume/run-id resumed-id})
                                                           :await-start! identity})]
        (application/stop-verifications!)
        (is (= [:dispatched :applied :verified] (state-trail stream)))))))

(deftest ^{:stratum 2} the-verification-pool-is-bounded
  (with-redefs-fn {#'core/verification-threads 1
                   #'core/verification-queue-size 1
                   #'consumer/stop-drain-ms 50}
    (fn []
      (let [events-dir (temp-events-dir)
            workflow-id (random-uuid)
            resumed-id (random-uuid)
            release (promise)
            awaited (atom 0)
            settled (atom [])
            launcher {:launch! (fn [_] {:resume/run-id resumed-id})
                      :await-start! (fn [launch]
                                      (swap! awaited inc)
                                      (try (deref release) launch
                                           (catch InterruptedException _ {:resume/pending? true})))
                      :settle! (fn [_ final] (swap! settled conj (:intervention/state final)))}]
        (stage-two-phase-run! events-dir workflow-id)
        (stage-two-phase-run! events-dir resumed-id)
        (application/stop-verifications!)
        (let [[running queued overflow] (vec (repeatedly 3 #(awaited-retry! events-dir workflow-id launcher)))]
          (testing "past the pool and its queue, a retry is left dispatched and unsettled, never failed"
            (is (= [:dispatched] (state-trail overflow))))
          (testing "a stop runs no queued verification: it stays dispatched for the restart"
            (application/stop-verifications!)
            (is (= 1 @awaited))
            (is (= [[:dispatched] [:dispatched]] (map state-trail [running queued])))
            (is (empty? @settled))))))))
