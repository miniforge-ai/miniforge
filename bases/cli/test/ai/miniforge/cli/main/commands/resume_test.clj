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
(ns ai.miniforge.cli.main.commands.resume-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.automation-edge-correlator.interface :as correlator]
   [clojure.test :refer [deftest is testing]]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [cheshire.core :as json]
   [ai.miniforge.cli.main.display :as main-display]
   [ai.miniforge.cli.workflow-runner.context :as context]
   [ai.miniforge.cli.workflow-runner.control :as control]
   [ai.miniforge.cli.main.commands.resume :as sut]
   [ai.miniforge.cli.main.commands.resume-anomaly :as resume-anomaly]
   [ai.miniforge.cli.workflow-selection-config :as selection-config]
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.event-stream.interface :as es]
   [ai.miniforge.supervisory-state.interface :as supervisory]
   [ai.miniforge.workflow.interface :as workflow]
   [ai.miniforge.workflow.interface.checkpoints :as checkpoints]
   [ai.miniforge.workflow-resume.interface :as wr]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} resolve-resume-workflow-test
  (testing "recorded workflow spec wins over configured fallback"
    (with-redefs [selection-config/resolve-selection-profile
                  (fn [_profile]
                    (throw (ex-info "should not be called" {})))]
      (is (= {:workflow-type :financial-etl
              :workflow-version "1.2.3"}
             (sut/resolve-resume-workflow
              {:workflow-spec {:name "financial-etl"
                               :version "1.2.3"}})))))

  (testing "missing workflow spec falls back to app-configured default profile"
    (with-redefs [selection-config/resolve-selection-profile
                  (fn [profile]
                    (is (= :default profile))
                    :lean-sdlc-v1)]
      (is (= {:workflow-type :lean-sdlc-v1
              :workflow-version "latest"}
             (sut/resolve-resume-workflow {})))))

  (testing "missing configured fallback raises a clear error"
    (with-redefs [selection-config/resolve-selection-profile
                  (fn [_profile] nil)]
      (is (thrown-with-msg?
           clojure.lang.ExceptionInfo
           #"Could not resolve a workflow type for resume"
           (sut/resolve-resume-workflow {}))))))

(deftest ^{:stratum 0} throw-resume-anomaly-preserves-canonical-metadata-test
  (testing "CLI escalation keeps the original return-value anomaly fields"
    (let [source (anomaly/anomaly :invalid-input
                                  "Invalid resume request"
                                  {:workflow-id "bad"})
          thrown (try+
                   (resume-anomaly/throw-resume-anomaly! source)
                   (catch [:anomaly/category :anomalies/incorrect] m m))]
      (is (= :anomalies/incorrect (:anomaly/category thrown)))
      (is (= :invalid-input (:anomaly/type thrown)))
      (is (= (:anomaly/at source) (:anomaly/at thrown)))
      (is (= "bad" (:workflow-id thrown))))))

;; read-event-file — bug fix coverage
(defn- ^{:stratum 0} with-temp-events-dir [body-fn]
  (let [base (doto (io/file (System/getProperty "java.io.tmpdir")
                            (str "mf-resume-test-" (random-uuid)))
               .mkdirs)]
    (try
      (body-fn base)
      (finally
        (doseq [^java.io.File f (reverse (file-seq base))]
          (.delete f))))))

(defn- ^{:stratum 0} write-event! [^java.io.File dir filename event-map]
  (spit (io/file dir filename) (json/generate-string event-map)))

(defn- ^{:stratum 0} with-running-run
  "Call `body-fn` with `sut/events-dir` at a temp events dir in which run
   `id` is live and still running (its newest lifecycle event a start):
   the only kind of run resumed under its own id."
  [id body-fn]
  (let [base (doto (io/file (System/getProperty "java.io.tmpdir") (str "mf-resume-test-" (random-uuid)))
               .mkdirs)]
    (spit (io/file (doto (io/file base "live" (str id)) .mkdirs) "20260420T000001Z-a.json")
          (json/generate-string {"~:event/type" "~:workflow/started" "~:workflow/id" (str "~u" id)}))
    (try
      (with-redefs [sut/events-dir (.getPath base)] (body-fn))
      (finally (doseq [^java.io.File f (reverse (file-seq base))] (.delete f))))))

(deftest ^{:stratum 0} resume-workflow-passes-dag-recovery-data-test
  (let [workflow-id (random-uuid)
        run-pipeline-opts (atom nil)
        run-pipeline-workflow (atom nil)
        reconstructed {:completed-phases [:plan]
                       :event-count 0
                       :completed-dag-tasks #{:task-a}
                       :completed-dag-artifacts [{:artifact/id "art-1"}]
                       :completed-dag-branches {:task-a {:branch "task-a" :pr-branch nil :commit-sha "c0ffee"}}
                       :workspace-checkpoint {:branch "task-a"
                                              :bundle-path "/tmp/task-a.bundle"}
                       :phase-results {:plan {:status :completed}}
                       :machine-snapshot {:execution/mode :local :execution/id workflow-id}
                       :workflow-spec {:name "canonical-sdlc"
                                       :version "1.0.0"}}]
    (with-redefs [wr/reconstruct-context (fn [_events-dir _workflow-id] reconstructed)
                  sut/resolve-resume-workflow (fn [_] {:workflow-type :canonical-sdlc
                                                       :workflow-version "1.0.0"})
                  context/create-llm-client (constantly :llm-client)
                  es/create-event-stream (constantly (es/create-event-stream {:sinks []}))
                  supervisory/attach! (fn [_event-stream] nil)
                  correlator/attach! (fn [_event-stream] nil)
                  control/register-workflow-control! (fn [_workflow-id
                                                          _control-state
                                                          _event-stream]
                                                       nil)
                  control/release-workflow-control! (fn [_workflow-id] nil)
                  main-display/print-info (fn [& _] nil)
                  main-display/print-error (fn [& _] nil)
                  sut/load-workflow (fn [_workflow-type _workflow-version _opts]
                                      {:workflow {:workflow/id :canonical-sdlc
                                                  :workflow/version "1.0.0"
                                                  :workflow/pipeline [{:phase :verify}]}})
                  sut/run-pipeline (fn [workflow _input opts]
                                     (reset! run-pipeline-workflow workflow)
                                     (reset! run-pipeline-opts opts)
                                     {:execution/status :completed})]
      (let [result (sut/resume-workflow workflow-id {:quiet true})]
        (is (= :completed (:execution/status result)))
        (is (= [{:phase :verify}]
               (:workflow/pipeline @run-pipeline-workflow)))
        (is (nil? (:resume-reset-terminal? @run-pipeline-opts)))
        (is (= #{:task-a}
               (:pre-completed-dag-tasks @run-pipeline-opts)))
        (is (= [{:artifact/id "art-1"}]
               (:pre-completed-artifacts @run-pipeline-opts)))
        (is (= {:task-a {:branch "task-a" :pr-branch nil :commit-sha "c0ffee"}}
               (:pre-completed-dag-branches @run-pipeline-opts)))
        (is (= {:branch "task-a"
                :bundle-path "/tmp/task-a.bundle"}
               (:resume-workspace @run-pipeline-opts)))))))

(deftest ^{:stratum 0} required-operator-refuses-an-unowned-resume-before-writing-test
  (let [pipeline-ran? (atom false)
        pinned? (atom false)]
    (with-redefs [wr/reconstruct-context
                  (fn [_ _] {:machine-snapshot {:execution/mode :local :execution/id (random-uuid)}
                             :phase-results {}})
                  context/require-operator? (constantly true)
                  workflow/pin-checkpoint! (fn [& _] (reset! pinned? true))
                  main-display/print-info (fn [& _] nil)
                  sut/run-pipeline (fn [& _] (reset! pipeline-ran? true))]
      (is (thrown-with-msg? Exception #"Refusing to resume"
                            (sut/resume-workflow (random-uuid) {:quiet true :pin true})))
      (is (false? @pipeline-ran?) "the runner never sees the refused resume")
      (is (false? @pinned?) "nothing is written for a refused resume"))))

(deftest ^{:stratum 0} terminal-status-predicate-test
  (testing "explicit terminal statuses are accepted"
    (doseq [s [:completed :completed-with-warnings :failed :aborted :cancelled]]
      (is (sut/terminal-status? s) (str s " must be terminal"))))
  (testing "non-terminal statuses are rejected"
    (doseq [s [:running :pending :paused nil :unknown :draining]]
      (is (not (sut/terminal-status? s)) (str s " must NOT be terminal")))))

(deftest ^{:stratum 0} resume-workflow-non-terminal-status-throws-test
  ;; Regression for the silent fast-fail blocker from the 2026-05-16
  ;; event-log-tool-visibility dogfood. Resume used to print
  ;; "Resumed workflow completed with status: :running" and exit 0,
  ;; losing the prior session's plan/explore/verify token spend.
  (let [workflow-id (random-uuid)
        reconstructed {:completed-phases [:plan]
                       :event-count 0
                       :machine-snapshot {:execution/mode :local :execution/id workflow-id
                                          :execution/current-phase :verify}
                       :workflow-spec {:name "canonical-sdlc" :version "1.0.0"}}]
    (with-redefs [wr/reconstruct-context (fn [_ _] reconstructed)
                  sut/resolve-resume-workflow (fn [_] {:workflow-type :canonical-sdlc
                                                       :workflow-version "1.0.0"})
                  context/create-llm-client (constantly :llm-client)
                  es/create-event-stream (constantly (es/create-event-stream {:sinks []}))
                  supervisory/attach! (fn [_] nil)
                  correlator/attach! (fn [_] nil)
                  control/register-workflow-control! (fn [_ _ _] nil)
                  control/release-workflow-control! (fn [_] nil)
                  main-display/print-info (fn [& _] nil)
                  main-display/print-error (fn [& _] nil)
                  sut/load-workflow (fn [& _]
                                      {:workflow {:workflow/id :canonical-sdlc
                                                  :workflow/version "1.0.0"
                                                  :workflow/pipeline [{:phase :verify}]}})
                  sut/run-pipeline (fn [& _] {:execution/status :running})]
      (is (thrown-with-msg?
           clojure.lang.ExceptionInfo
           #"non-terminal status :running"
           (sut/resume-workflow workflow-id {:quiet true}))
          "Resume must throw, not silently return, when run-pipeline returns :running"))))

(deftest ^{:stratum 0} resume-phase-prefers-fsm-snapshot-test
  (testing "machine snapshot's :execution/current-phase wins over pipeline head"
    (is (= :verify
           (#'sut/resume-phase
            {:execution/current-phase :verify}
            [{:phase :review} {:phase :release}]))))
  (testing "a namespaced phase keeps its namespace"
    (is (= :opsv/verify (#'sut/resume-phase {:execution/current-phase :opsv/verify} []))))
  (testing "no snapshot → falls back to first remaining pipeline entry"
    (is (= :review
           (#'sut/resume-phase nil [{:phase :review} {:phase :release}]))))
  (testing "snapshot present but :execution/current-phase missing → pipeline head"
    (is (= :review
           (#'sut/resume-phase {} [{:phase :review}]))))
  (testing "both empty → nil"
    (is (nil? (#'sut/resume-phase nil [])))))

(deftest ^{:stratum 0} resume-workflow-trims-failed-checkpoint-before-running-test
  (let [workflow-id (random-uuid)
        run-pipeline-opts (atom nil)
        run-pipeline-workflow (atom nil)
        reconstructed {:completed-phases [:plan]
                       :event-count 0
                       :failed? true
                       :completed-dag-tasks #{}
                       :completed-dag-artifacts []
                       :phase-results {:plan {:status :completed}}
                       :machine-snapshot {:execution/mode :local :execution/id workflow-id
                                          :execution/status :failed
                                          :execution/fsm-state {:_state :failed}}
                       :workflow-spec {:name "canonical-sdlc"
                                       :version "1.0.0"}}]
    (with-redefs [wr/reconstruct-context (fn [_events-dir _workflow-id] reconstructed)
                  sut/resolve-resume-workflow (fn [_] {:workflow-type :canonical-sdlc
                                                       :workflow-version "1.0.0"})
                  context/create-llm-client (constantly :llm-client)
                  es/create-event-stream (constantly (es/create-event-stream {:sinks []}))
                  supervisory/attach! (fn [_event-stream] nil)
                  correlator/attach! (fn [_event-stream] nil)
                  control/register-workflow-control! (fn [_workflow-id
                                                          _control-state
                                                          _event-stream]
                                                       nil)
                  control/release-workflow-control! (fn [_workflow-id] nil)
                  main-display/print-info (fn [& _] nil)
                  main-display/print-error (fn [& _] nil)
                  sut/load-workflow (fn [_workflow-type _workflow-version _opts]
                                      {:workflow {:workflow/id :canonical-sdlc
                                                  :workflow/version "1.0.0"
                                                  :workflow/pipeline [{:phase :plan}
                                                                      {:phase :implement}
                                                                      {:phase :verify}]}})
                  sut/run-pipeline (fn [workflow _input opts]
                                     (reset! run-pipeline-workflow workflow)
                                     (reset! run-pipeline-opts opts)
                                     {:execution/status :completed})]
      (let [result (sut/resume-workflow workflow-id {:quiet true})]
        (is (= :completed (:execution/status result)))
        (is (= [{:phase :implement} {:phase :verify}]
               (:workflow/pipeline @run-pipeline-workflow)))
        (is (true? (:resume-reset-terminal? @run-pipeline-opts)))
        (is (not= workflow-id
                  (get-in @run-pipeline-opts [:resume-machine-snapshot :execution/id]))
            "a run with no live, unfinished run directory resumes as a new attempt")))))

(defn- ^{:stratum 0} resume-with
  "Run `resume-workflow` over `reconstructed` with every runtime seam
   stubbed; returns what reached `run-pipeline`, the event stream, the
   control registration, the printed info lines and the backend override
   the LLM client was created with (`:backend`). Like the runner, the stub calls `:on-run-owned` with the
   run id; with `::owner-busy` it refuses the run first, as the owner lock
   does for a live run, and the result has `:refused? true`. The workflow
   id is `::workflow-id` in `opts`, else fresh; the workflow's pipeline is
   `::pipeline`, else plan, implement, verify. The run ends with `::status`,
   else :completed; when `::status` makes the resume throw, the result has the
   exception as `:thrown`. Quiet unless `opts` has `:quiet false`."
  [reconstructed opts]
  (let [captured (atom {})
        create-stream es/create-event-stream]
    (with-redefs [wr/reconstruct-context (fn [_ _] reconstructed)
                  selection-config/resolve-selection-profile (fn [_] :configured-default)
                  context/create-llm-client (fn [_workflow _spec _quiet backend]
                                              (swap! captured assoc :backend backend)
                                              :llm-client)
                  es/create-event-stream (fn [] (:stream (swap! captured assoc :stream (create-stream {:sinks []}))))
                  supervisory/attach! (fn [_] nil)
                  correlator/attach! (fn [_] nil)
                  control/register-workflow-control! (fn [id _ _] (swap! captured assoc :registered id))
                  control/release-workflow-control! (fn [_] nil)
                  main-display/print-info (fn [line] (swap! captured update :printed (fnil conj []) line))
                  main-display/print-error (fn [& _] nil)
                  sut/load-workflow (fn [workflow-type workflow-version _]
                                      (swap! captured assoc :loaded [workflow-type workflow-version])
                                      {:workflow {:workflow/id :canonical-sdlc
                                                  :workflow/version "1.0.0"
                                                  :workflow/pipeline (get opts ::pipeline
                                                                          [{:phase :plan}
                                                                           {:phase :implement}
                                                                           {:phase :verify}])}})
                  sut/run-pipeline (fn [workflow input run-opts]
                                     (when (::owner-busy opts)
                                       (throw (ex-info "run is live" {::refused true})))
                                     ((:on-run-owned run-opts) (:workflow-id run-opts))
                                     (swap! captured assoc :workflow workflow :input input :opts run-opts)
                                     {:execution/status (get opts ::status :completed)})]
      (try (sut/resume-workflow (get opts ::workflow-id (random-uuid)) (merge {:quiet true} opts))
           (catch clojure.lang.ExceptionInfo e
             (cond (::refused (ex-data e)) (swap! captured assoc :refused? true)
                   (contains? opts ::status) (swap! captured assoc :thrown e)
                   :else (throw e))))
      @captured)))

(defn- ^{:stratum 0} resumed-events
  "The :workflow/resumed events among `events`."
  [events]
  (filterv #(= :workflow/resumed (:event/type %)) events))

(defn- ^{:stratum 0} resume-facts
  "The `:resume-from` facts a resume handed `run-pipeline`."
  [captured]
  (get-in captured [:opts :resume-from]))

(defn- ^{:stratum 0} resumed-event
  "The :workflow/resumed event the runner publishes from `facts`."
  [stream run-id {:keys [from-state from-phase skipping]}]
  (es/workflow-resumed stream run-id from-state from-phase skipping))

(defn- ^{:stratum 0} valid-resume-facts?
  "True when `facts` make a :workflow/resumed event that meets its contract,
   checked as the current-write draft it would be: workflow scope, no
   sequence number."
  [{:keys [from-state from-phase skipping]}]
  (let [stream (es/create-event-stream {:sinks []})]
    (not (anomaly/any-anomaly?
          (es/prepare-current-publication
           (-> (es/workflow-resumed stream (random-uuid) from-state from-phase skipping)
               (dissoc :event/sequence-number)
               (assoc :scope/type :workflow)))))))

(def ^{:stratum 0} ^:private five-phase-pipeline
  "The spec's example pipeline: explore, plan, implement, verify, release."
  (mapv #(hash-map :phase %) [:explore :plan :implement :verify :release]))

(defn- ^{:stratum 0} marked-history [id field]
  (let [local {:machine-snapshot {:execution/id id :execution/mode :local}}
        started {:event/type :workflow/started :workflow/id id}]
    [[(assoc local :manifest {field nil}) [started]]
     [(assoc-in local [:machine-snapshot field] nil) [started]]
     [local [(assoc started field nil)]]
     [local [started {field nil}]]]))

(defn- ^{:stratum 0} attempt-host-resume [id opts]
  (try+ (sut/resume-workflow id opts)
        (catch map? a (:anomaly/category a))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} local-mode-cannot-downgrade-attested-history
  (let [effects (atom [])
        id (random-uuid)
        opts {:quiet true :pin true :force true :execution-mode "local"}]
    (with-redefs [config/user-config-requires-governed? (constantly false)
                  workflow/pin-checkpoint! (fn [& _] (swap! effects conj :pin))
                  context/create-llm-client (fn [& _] (swap! effects conj :client))
                  sut/run-pipeline (fn [& _] (swap! effects conj :pipeline))]
      (doseq [field [:record/binding :workflow/identity-digest :workflow/attempt-id :authority/fence-generation]
              [checkpoint events] (marked-history id field)]
        (with-redefs [checkpoints/load-checkpoint-data (constantly checkpoint)
                      es/read-workflow-events-by-id (constantly events)]
          (is (true? (:resume/requires-controller? (wr/reconstruct-context "events" (str id)))))
          (is (= :anomalies/forbidden (attempt-host-resume id opts)))
          (is (= :anomalies/forbidden (attempt-host-resume id (assoc opts :from-phase :plan)))))))
    (is (empty? @effects))))

(deftest ^{:stratum 1} resume-checks-spec-drift-under-the-reconstructed-root
  (let [id (random-uuid)
        expected {:checkpoint/root "/recorded"}
        manifest {:workflow/spec-path "edited" :workflow/spec-hash "old"}
        reads (atom [])
        pins (atom [])]
    (with-redefs [config/user-config-requires-governed? (constantly false)
                  checkpoints/run-checkpoint-root (constantly "/recorded")
                  checkpoints/load-checkpoint-data
                  (fn [_ opts]
                    (is (= expected opts))
                    {:machine-snapshot {:execution/id id :execution/mode :local} :manifest manifest})
                  es/read-workflow-events-by-id (constantly [])
                  workflow/read-checkpoint-manifest
                  (fn [_ opts] (swap! reads conj opts) manifest)
                  workflow/spec-drift (fn [value] (assoc value :spec/expected-hash "old" :spec/actual-hash "new"))
                  workflow/pin-checkpoint! (fn [_ opts] (swap! pins conj opts))]
      (is (= :anomalies/conflict (attempt-host-resume id {:quiet true :pin true})))
      (is (= [expected] @pins @reads)))))

(deftest ^{:stratum 1} partial-event-history-blocks-a-local-default-checkpoint
  (let [effects (atom [])
        id (random-uuid)
        local {:machine-snapshot {:execution/id id :execution/mode :local} :manifest {}}
        events (with-meta [{:event/type :workflow/started :workflow/id id}]
                 {:event-stream/unreadable-files ["truncated.json"]})]
    (with-redefs [config/user-config-requires-governed? (constantly false)
                  checkpoints/run-checkpoint-root (constantly "/default")
                  checkpoints/load-checkpoint-data (constantly local)
                  es/read-workflow-events-by-id (constantly events)
                  workflow/pin-checkpoint! (fn [& _] (swap! effects conj :pin))
                  context/create-llm-client (fn [& _] (swap! effects conj :client))
                  sut/run-pipeline (fn [& _] (swap! effects conj :pipeline))]
      (let [recorded (wr/reconstruct-context "events" (str id))]
        (is (= 1 (:event-count recorded)))
        (is (true? (:resume/requires-controller? recorded))))
      (is (= :anomalies/forbidden (attempt-host-resume id {:quiet true :pin true :force true})))
      (is (empty? @effects)))))

(deftest ^{:stratum 1} resume-requires-a-recorded-local-mode
  (with-redefs [config/user-config-requires-governed? (constantly false)]
    (let [local {:completed-phases [:plan] :phase-results {:plan {}}
                 :machine-snapshot {:execution/id (random-uuid) :execution/mode :local}}]
      (doseq [opts [{} {:execution-mode "local"} {:from-phase :plan}]]
        (is (= :local (get-in (resume-with local opts) [:opts :execution-mode])))))
    (let [effects (atom [])]
      (doseq [[snapshot opts category]
              [[{:execution/mode :governed} {} :anomalies/unsupported]
               [{:execution/mode :governed} {:run-id (str (random-uuid))
                                             :correlation-id (str (random-uuid))} :anomalies/unsupported]
               [{:execution/mode :governed} {:execution-mode "local"} :anomalies/conflict]
               [{:execution/mode :governed} {:from-phase :plan :force true} :anomalies/unsupported]
               [{} {:execution-mode :local :force true} :anomalies/forbidden]
               [{:execution/mode "local"} {} :anomalies/forbidden]
               [{:execution/mode :unknown} {} :anomalies/forbidden]
               [nil {} :anomalies/forbidden]]]
        (with-redefs [checkpoints/load-checkpoint-data
                      (fn [id] (when snapshot {:machine-snapshot (assoc snapshot :execution/id (parse-uuid id))}))
                      es/read-workflow-events-by-id (constantly [{:event/type :workflow/started}])
                      workflow/pin-checkpoint! (fn [& _] (swap! effects conj :pin))
                      context/create-llm-client (fn [& _] (swap! effects conj :client))
                      sut/run-pipeline (fn [& _] (swap! effects conj :pipeline))]
          (is (= category
                 (try+ (sut/resume-workflow (random-uuid) (assoc opts :quiet true :pin true))
                       (catch map? a (:anomaly/category a))))
              (str [snapshot opts]))))
      (is (empty? @effects)))))

(deftest ^{:stratum 1} from-phase-rewinds-and-drops-the-snapshot-test
  (let [snapshot-id (random-uuid)
        reconstructed {:completed-phases [:plan :implement]
                       :phase-results {:plan {} :implement {}}
                       :machine-snapshot {:execution/mode :local :execution/id snapshot-id
                                          :execution/current-phase :verify}}
        run-id (random-uuid)
        {:keys [workflow opts registered]}
        (resume-with reconstructed {:from-phase :implement :run-id (str run-id)})]
    (testing "the requested phase and everything after it run again"
      (is (= [{:phase :implement} {:phase :verify}] (:workflow/pipeline workflow))))
    (testing "the snapshot is dropped, so the run adopts the caller's run id"
      (is (nil? (:resume-machine-snapshot opts)))
      (is (= run-id (:workflow-id opts) registered))))
  (testing "the re-run starts from the earlier phases' results and the run's input"
    (let [acting {:acting/principal "operator"}
          {:keys [input opts]}
          (resume-with {:completed-phases [:plan :implement :verify]
                        :phase-results {:plan {:summary "plan"} :implement {:summary "old"}
                                        :verify {:summary "old"}}
                        :machine-snapshot {:execution/mode :local :execution/id (random-uuid)
                                           :execution/input {:task "original"}
                                           :execution/acting acting
                                           :execution/current-phase :verify}}
                       {:from-phase :implement})]
      (is (= {:plan {:summary "plan"}} (:resume-phase-results opts))
          "implement sees the plan; implement and verify start clean")
      (is (= {:task "original"} input))
      (is (= acting (:acting opts)))))
  (testing "a rewind does not carry the old run's DAG work into the re-run"
    (let [{:keys [opts]} (resume-with {:completed-phases [:plan :implement]
                                       :phase-results {:plan {} :implement {}}
                                       :machine-snapshot {:execution/mode :local}
                                       :completed-dag-tasks #{:task-a}
                                       :completed-dag-artifacts [{:artifact/id "a"}]
                                       :completed-dag-branches {:task-a {:branch "task/a"}}}
                                      {:from-phase :plan})]
      (is (= #{} (:pre-completed-dag-tasks opts))
          "no task stays completed, so the DAG uses none of the records it is passed")
      (is (= [] (:pre-completed-artifacts opts)))))
  (testing "a rewind restores only a workspace checkpoint from a phase before it"
    (let [plan-checkpoint {:branch "after-plan" :commit-sha "p" :phase :plan}
          implement-checkpoint {:branch "after-implement" :commit-sha "i" :phase :implement}
          persisted (fn [{:keys [branch commit-sha phase]}]
                      {:event/type :workspace/persisted :workspace/branch branch
                       :workspace/commit-sha commit-sha :workflow/phase phase})
          history {:completed-phases [:plan :implement]
                   :phase-results {:plan {} :implement {}}
                   :machine-snapshot {:execution/mode :local :execution/id (random-uuid)}
                   :workspace-checkpoint implement-checkpoint}
          workspace-after (fn [from-phase]
                            (with-redefs [sut/read-event-file
                                          (constantly (mapv persisted [plan-checkpoint implement-checkpoint]))]
                              (get-in (resume-with history {:from-phase from-phase})
                                      [:opts :resume-workspace])))]
      (is (= "after-plan" (:branch (workspace-after :implement)))
          "not the checkpoint the re-run phase itself produced")
      (is (nil? (workspace-after :plan))
          "no checkpoint before the rewind point: a fresh workspace")))
  (testing "a phase the run never recorded is refused"
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"never recorded"
                          (resume-with {:completed-phases [:plan] :machine-snapshot {:execution/mode :local}}
                                       {:from-phase :release})))))

(deftest ^{:stratum 1} rewind-uses-only-checkpointed-state-test
  (let [checkpointed {:completed-phases [:plan :implement]
                      :phase-results {:plan {:status :completed} :implement {:status :completed}}
                      :machine-snapshot {:execution/mode :local :execution/id (random-uuid)
                                         :execution/workflow-id :snapshot-workflow
                                         :execution/workflow-version "2.0.0"}}
        events-only {:completed-phases [:plan :implement]
                     :phase-results {:plan {:outcome :success} :implement {:outcome :success}}}
        refusal (fn [reconstructed from-phase]
                  (try+ (resume-with reconstructed {:from-phase from-phase})
                        :ran
                        (catch [:anomaly/category :anomalies/unsupported] refused
                          (select-keys refused [:resume/reason :resume/phases]))))]
    (testing "a rewound checkpoint-only run keeps its workflow identity"
      (is (= [:snapshot-workflow "2.0.0"] (:loaded (resume-with checkpointed {:from-phase :implement})))))
    (testing "a rewind keeping a phase with no checkpointed result is refused"
      (is (= {:resume/reason :phase-results-not-checkpointed :resume/phases [:plan]}
             (refusal (update checkpointed :phase-results dissoc :plan) :implement))))
    (testing "events alone cannot establish local mode, even on a full rewind"
      (doseq [opts [{} {:from-phase :plan} {:from-phase :implement}]]
        (is (thrown-with-msg? clojure.lang.ExceptionInfo #"execution mode"
                              (resume-with events-only opts)))))))

(deftest ^{:stratum 1} a-running-run-is-not-resumed-test
  (testing "the run's owner lock is held: the resume is refused before anything runs"
    (let [ran (atom false)]
      (with-redefs [workflow/run-owner (constantly {:owner/pid 4242
                                                    :owner/started-at "2026-10-29T00:00:00Z"})
                    sut/run-pipeline (fn [& _] (reset! ran true) {:execution/status :completed})]
        (is (thrown-with-msg? clojure.lang.ExceptionInfo #"still running \(process 4242"
                              (resume-with {:completed-phases [:plan]
                                            :machine-snapshot {:execution/mode :local :execution/id (random-uuid)}}
                                           {}))))
      (is (false? @ran))))
  (testing "an unknown root refuses resume even with --force"
    (let [roots (atom [])
          unknown (anomaly/anomaly :unavailable "events unreadable" {})
          recorded {:completed-phases [:plan] :machine-snapshot {:execution/mode :local :execution/id (random-uuid)}}]
      (with-redefs [workflow/run-checkpoint-root (constantly unknown)
                    workflow/run-owner (fn [_ root] (swap! roots conj root) nil)]
        (is (thrown? clojure.lang.ExceptionInfo (resume-with recorded {})))
        (is (= [] @roots) "no lock is looked up under an unknown root")
        (is (thrown? clojure.lang.ExceptionInfo (resume-with recorded {:force true})))
        (is (empty? @roots) "force cannot substitute the default root")))))

(deftest ^{:stratum 1} new-attempt-keeps-the-run-lineage-test
  (let [snapshot-id (random-uuid)
        snapshotted {:completed-phases [:plan]
                     :phase-results {:plan {}}
                     :machine-snapshot {:execution/mode :local :execution/id snapshot-id}}]
    (testing "a new attempt continues the run it resumes"
      (let [{:keys [opts]} (resume-with snapshotted {:run-id (str (random-uuid))})]
        (is (= snapshot-id (:origin-id opts)))
        (is (= snapshot-id (get-in opts [:resume-machine-snapshot :execution/origin-id])))))
    (testing "an attempt of an attempt keeps the first run's lineage"
      (let [origin (random-uuid)
            {:keys [opts]} (resume-with (assoc-in snapshotted [:machine-snapshot :execution/origin-id] origin)
                                        {:run-id (str (random-uuid))})]
        (is (= origin (:origin-id opts)))))
    (testing "a rewind, which drops the snapshot, keeps the lineage too"
      (is (= snapshot-id (:origin-id (:opts (resume-with snapshotted {:from-phase :plan}))))))))

(deftest ^{:stratum 1} run-id-option-test
  (let [snapshot-id (random-uuid)
        snapshotted {:completed-phases [:plan]
                     :phase-results {:plan {}}
                     :machine-snapshot {:execution/mode :local :execution/id snapshot-id}}]
    (testing "a snapshot of a live, unfinished run resumes under its own id, which --run-id may repeat"
      (with-running-run snapshot-id
        #(do (is (= snapshot-id (:workflow-id (:opts (resume-with snapshotted {})))))
             (is (= snapshot-id (:registered (resume-with snapshotted {:run-id (str snapshot-id)})))))))
    (testing "another --run-id starts a new attempt: the snapshot's state under that id"
      (let [run-id (random-uuid)
            {:keys [opts registered]} (resume-with snapshotted {:run-id (str run-id)})]
        (is (= run-id registered (:workflow-id opts)))
        (is (= run-id (get-in opts [:resume-machine-snapshot :execution/id])))))
    (testing "a run whose snapshot carries the run's own id takes a new --run-id too"
      (let [run-id (random-uuid)]
        (is (= run-id (:registered (resume-with snapshotted {::workflow-id snapshot-id :run-id (str run-id)}))))
        (with-running-run snapshot-id
          #(is (= snapshot-id (:registered (resume-with snapshotted {::workflow-id snapshot-id
                                                                     :run-id (str snapshot-id)})))))))
    (testing "a --run-id naming a run with anything checkpointed is refused"
      (let [taken (random-uuid)]
        (with-redefs [workflow/checkpoint-present? #(= (str taken) (str %))]
          (is (thrown-with-msg? clojure.lang.ExceptionInfo #"already exists"
                                (resume-with snapshotted {:run-id (str taken)}))))))
    (testing "an id with nothing checkpointed is free"
      (let [run-id (random-uuid)]
        (is (false? (workflow/checkpoint-present? (str run-id))))
        (is (= run-id (:registered (resume-with snapshotted {:run-id (str run-id)}))))))
    (testing "a check that throws refuses the resume naming its error, not as a taken id"
      (let [failure (java.io.IOException. "Permission denied")
            refused (with-redefs [workflow/checkpoint-present? (fn [_] (throw failure))]
                      (try+ (resume-with snapshotted {:run-id (str (random-uuid))})
                            (catch [:anomaly/category :anomalies/fault] anomaly anomaly)))]
        (is (= (ex-message failure) (:error refused)))
        (is (str/includes? (str (:anomaly/message refused)) (ex-message failure)))
        (is (not (str/includes? (str (:anomaly/message refused)) "already exists")))))
    (testing "a --run-id that is not a UUID is refused"
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"--run-id must be a UUID"
                            (resume-with snapshotted {:run-id "not-a-uuid"}))))
    (testing "--correlation-id reaches the run; without it none is imposed"
      (let [correlation-id (random-uuid)]
        (is (= correlation-id
               (get-in (resume-with snapshotted {:correlation-id (str correlation-id)})
                       [:opts :workflow-run/correlation-id])))
        (is (nil? (get-in (resume-with (assoc-in snapshotted [:machine-snapshot :workflow-run/correlation-id]
                                                 (random-uuid))
                                       {})
                          [:opts :workflow-run/correlation-id]))
            "the runner's default applies: the run's own id")))
    (testing "the options are checked before a completed run is reported done"
      (let [completed (assoc snapshotted :completed? true)]
        (is (thrown-with-msg? clojure.lang.ExceptionInfo #"--run-id must be a UUID"
                              (resume-with completed {:run-id "not-a-uuid"})))
        (is (thrown-with-msg? clojure.lang.ExceptionInfo #"--correlation-id must be a UUID"
                              (resume-with completed {:correlation-id "nope"})))))))

(deftest ^{:stratum 1} a-run-id-with-a-run-directory-is-taken-test
  (let [snapshotted {:completed-phases [:plan]
                     :phase-results {:plan {}}
                     :machine-snapshot {:execution/mode :local :execution/id (random-uuid)}}]
    (with-temp-events-dir
      (fn [base-dir]
        (with-redefs [sut/events-dir (.getPath ^java.io.File base-dir)]
          (doseq [[layout dir-of] [["live" #(io/file base-dir "live" %)]
                                   ["archived" #(io/file base-dir "archived" %)]
                                   ["legacy" #(io/file base-dir %)]]]
            (testing (str "a " layout " run directory, even when no event file in it parses")
              (let [taken (str (random-uuid))
                    dir (doto ^java.io.File (dir-of taken) .mkdirs)]
                (spit (io/file dir "20260420T000001Z-a.json") "{not transit")
                (is (empty? (es/read-workflow-events-by-id base-dir taken)) "the reader drops it")
                (is (thrown-with-msg? clojure.lang.ExceptionInfo #"already exists"
                                      (resume-with snapshotted {:run-id taken})))))))))))

(deftest ^{:stratum 1} an-archived-run-resumes-as-a-new-attempt-test
  (with-temp-events-dir
    (fn [base-dir]
      (with-redefs [sut/events-dir (.getPath ^java.io.File base-dir)]
        (let [snapshot-id (random-uuid)
              snapshotted {:completed-phases [:plan]
                           :phase-results {:plan {}}
                           :machine-snapshot {:execution/mode :local :execution/id snapshot-id
                                              :execution/metrics {:tokens 9 :cost-usd 1.5}}}
              recorded! (fn [^java.io.File dir]
                          (doseq [^java.io.File f (reverse (file-seq base-dir))
                                  :when (not= f base-dir)]
                            (.delete f))
                          (.mkdirs dir)
                          (spit (io/file dir "20260420T000001Z-a.json") "{}"))]
          (doseq [[layout dir] [["archived" (io/file base-dir "archived" (str snapshot-id))]
                                ["legacy" (io/file base-dir (str snapshot-id))]]]
            (recorded! dir)
            (testing (str "with no --run-id, a " layout " run resumes under a fresh id, where its readers will look")
              (let [{:keys [opts registered]} (resume-with snapshotted {})]
                (is (uuid? registered))
                (is (not= snapshot-id registered))
                (is (= registered (:workflow-id opts) (get-in opts [:resume-machine-snapshot :execution/id])))
                (is (= 0 (get-in opts [:resume-machine-snapshot :execution/metrics :tokens]))
                    "a new attempt: its cost is its own")))
            (testing (str "a --run-id naming the " layout " run itself is refused")
              (is (thrown-with-msg? clojure.lang.ExceptionInfo #"archived"
                                    (resume-with snapshotted {:run-id (str snapshot-id)})))))
          (testing "a live run still resumes under its own id"
            (recorded! (io/file base-dir "live" (str snapshot-id)))
            (is (= snapshot-id (:registered (resume-with snapshotted {}))))
            (is (= snapshot-id (:registered (resume-with snapshotted {:run-id (str snapshot-id)}))))))))))

(deftest ^{:stratum 1} a-terminal-snapshot-is-never-resumed-under-its-own-id-test
  (with-temp-events-dir
    (fn [base-dir]
      (with-redefs [sut/events-dir (.getPath ^java.io.File base-dir)]
        (let [snapshot-id (random-uuid)
              sink {:config {:observability {:event-sinks [{:type :file :base-dir (str base-dir)
                                                            :ttl-ms Long/MAX_VALUE}]}}}
              original (es/create-event-stream sink)]
          ;; The run checkpointed :cancelled, then stopped before its terminal event.
          (es/publish! original (es/create-envelope original :workflow/started snapshot-id "started"))
          (let [cancelled {:completed-phases [:plan] :phase-results {:plan {}}
                           :machine-snapshot {:execution/mode :local :execution/id snapshot-id
                                              :execution/status :cancelled}}
                {:keys [registered opts]} (resume-with cancelled {})]
            (is (not= snapshot-id registered) "a new attempt, under a fresh id (N2 2.2)")
            (is (true? (:resume-reset-terminal? opts)))
            (is (thrown? clojure.lang.ExceptionInfo
                         (resume-with cancelled {::workflow-id snapshot-id :from-phase :plan
                                                 :run-id (str snapshot-id)}))
                "a rewind drops the snapshot, but the run as recorded ended: its id is refused")))))))

(deftest ^{:stratum 1} an-ended-live-run-resumes-as-a-new-attempt-test
  (with-temp-events-dir
    (fn [base-dir]
      (with-redefs [sut/events-dir (.getPath ^java.io.File base-dir)]
        (let [snapshot-id (random-uuid)
              sink        {:config {:observability {:event-sinks [{:type :file :base-dir (str base-dir)
                                                                   :ttl-ms Long/MAX_VALUE}]}}}
              original    (es/create-event-stream sink)
              month-ago   (- (System/currentTimeMillis) (* 30 24 60 60 1000))
              snapshotted {:completed-phases [:plan]
                           :phase-results {:plan {}}
                           :machine-snapshot {:execution/mode :local :execution/id snapshot-id}}]
          ;; A run that failed a month ago, still in live/.
          (doseq [t [:workflow/started :workflow/failed]]
            (es/publish! original (es/create-envelope original t snapshot-id (name t))))
          (doseq [^java.io.File f (reverse (file-seq (io/file base-dir "live" (str snapshot-id))))]
            (.setLastModified f month-ago))
          (let [{:keys [registered]} (resume-with snapshotted {})
                attempt (es/create-event-stream sink)]
            (is (not= snapshot-id registered) "a new attempt, under a fresh id")
            ;; The cleanup archives the original between the id choice and
            ;; the attempt's first event.
            (es/cleanup-stale-events! {:events-dir base-dir})
            (is (.isDirectory (io/file base-dir "archived" (str snapshot-id))))
            (es/publish! attempt (es/create-envelope attempt :workflow/started registered "resumed"))
            (is (= [:workflow/started] (mapv :event/type (es/read-workflow-events-by-id base-dir registered)))
                "readers of the attempt's id see its events")
            (is (thrown-with-msg? clojure.lang.ExceptionInfo #"has ended or is archived"
                                  (resume-with snapshotted {:run-id (str snapshot-id)}))
                "a --run-id naming the ended run itself is refused")))))))

(deftest ^{:stratum 1} the-newest-lifecycle-event-goes-by-time-not-file-name-test
  (with-temp-events-dir
    (fn [base-dir]
      (with-redefs [sut/events-dir (.getPath ^java.io.File base-dir)]
        (let [snapshot-id (random-uuid)
              dir         (doto (io/file base-dir "live" (str snapshot-id)) .mkdirs)
              event       (fn [type seq-num] {"~:event/type" type "~:workflow/id" (str "~u" snapshot-id)
                                              "~:event/timestamp" "~t2026-04-20T00:00:01.000Z"
                                              "~:event/sequence-number" seq-num})]
          ;; One legacy second: the names put the start last, its sequence number first.
          (write-event! dir "20260420T000001Z-a.json" (event "~:workflow/failed" 2))
          (write-event! dir "20260420T000001Z-b.json" (event "~:workflow/started" 1))
          (is (not= snapshot-id
                    (:registered (resume-with {:completed-phases [:plan] :phase-results {:plan {}}
                                               :machine-snapshot {:execution/mode :local :execution/id snapshot-id}}
                                              {})))
              "the failure is the newest event, so the run resumes as a new attempt"))))))

(deftest ^{:stratum 1} a-run-archived-while-its-events-are-read-resumes-as-a-new-attempt-test
  (let [snapshot-id (random-uuid)
        snapshotted {:completed-phases [:plan] :phase-results {:plan {}}
                     :machine-snapshot {:execution/mode :local :execution/id snapshot-id}}]
    (doseq [[label partial-read] [["the scan comes back empty" (constantly nil)]
                                  ["the scan misses the moved files"
                                   (fn [_ _] (with-meta [{:event/type :workflow/started}]
                                               {:event-stream/unreadable-files ["gone.json"]}))]]]
      (with-running-run snapshot-id
        (fn []
          (with-redefs [es/read-workflow-events-by-id
                        (fn [base id]
                          ;; The cleanup archives the run during the read.
                          (.mkdirs (io/file base "archived"))
                          (.renameTo (io/file base "live" (str id)) (io/file base "archived" (str id)))
                          (partial-read base id))]
            (testing label
              (is (not= snapshot-id (:registered (resume-with snapshotted {})))))))))))

(deftest ^{:stratum 1} read-event-file-reads-per-event-json-from-workflow-dir-test
  ;; Regression guard for the iter-20 resume bug. Before this fix,
  ;; read-event-file looked for a single {workflow-id}.edn file that
  ;; was never written (the sink writes one .json per event to a dir),
  ;; so `mf run --resume <id>` always threw :anomalies/not-found.
  (with-temp-events-dir
    (fn [base-dir]
      (let [wf-id (str (random-uuid))
            wf-dir (doto (io/file base-dir wf-id) .mkdirs)]
        (write-event! wf-dir "20260420T000001Z-a.json"
                      {"~:event/type" "~:workflow/started"
                       "~:workflow/id" (str "~u" wf-id)})
        (write-event! wf-dir "20260420T000002Z-b.json"
                      {"~:event/type" "~:workflow/phase-completed"
                       "~:workflow/phase" "~:plan"
                       "~:phase/outcome" "~:success"})
        (testing "reads events in timestamp order with transit prefixes stripped"
          (with-redefs [sut/events-dir (.getPath base-dir)]
            (let [events (sut/read-event-file wf-id)]
              (is (= 2 (count events)))
              (is (= :workflow/started (:event/type (first events))))
              (is (= :workflow/phase-completed (:event/type (second events))))
              (is (= :plan (:workflow/phase (second events))))
              (is (= :success (:phase/outcome (second events)))))))))))

(deftest ^{:stratum 1} read-event-file-missing-workflow-returns-nil-test
  ;; The CLI wrapper now returns nil for missing workflows; the
  ;; user-facing :anomalies/not-found comes from the workflow-resume
  ;; component's `reconstruct-context` when callers use that path.
  (with-temp-events-dir
    (fn [base-dir]
      (with-redefs [sut/events-dir (.getPath base-dir)]
        (is (nil? (sut/read-event-file (str (random-uuid)))))))))

(deftest ^{:stratum 1} a-new-attempt-carries-the-runs-workspaces-test
  (let [persisted (fn [[branch phase]] {:event/type :workspace/persisted :workspace/branch branch
                                        :workspace/commit-sha "c" :workspace/phase phase})
        history {:completed-phases [:plan :implement :verify]
                 :phase-results {:plan {} :implement {} :verify {}}
                 :machine-snapshot {:execution/mode :local :execution/id (random-uuid)
                                    :execution/metrics {:tokens 9 :cost-usd 1.5}}}
        resume (fn [events opts] (with-redefs [sut/read-event-file (constantly events)] (resume-with history opts)))
        attempt-id (random-uuid)
        {:keys [opts stream]} (resume (mapv persisted [["after-plan" :plan] ["after-implement" :implement]
                                                       ["in-release" :release]])
                                      {:run-id (str attempt-id)})
        attempt-events (es/get-events stream)]
    (testing "a retry under a new id records the run's workspace checkpoints under that id, with
              their phases: all of them, one from a phase that never completed included"
      (is (= [["after-plan" :plan] ["after-implement" :implement] ["in-release" :release]]
             (map (juxt :branch :phase) (wr/extract-workspace-checkpoints attempt-events))))
      (is (every? #(= attempt-id (:workflow/id %)) attempt-events)))
    (testing "its cost counts only its own work"
      (is (= 0 (get-in opts [:resume-machine-snapshot :execution/metrics :tokens]))))
    (testing "a rewind of that attempt restores a workspace from a phase it keeps"
      (is (= "after-implement" (:branch (:resume-workspace (:opts (resume attempt-events {:from-phase :verify})))))))
    (testing "a resume under the run's own id publishes nothing itself and keeps its metrics"
      (with-running-run (get-in history [:machine-snapshot :execution/id])
        #(let [{:keys [opts stream]} (resume (mapv persisted [["after-plan" :plan]]) {})]
           (is (empty? (es/get-events stream)))
           (is (some? (:resume-from opts)))
           (is (= 9 (get-in opts [:resume-machine-snapshot :execution/metrics :tokens]))))))))

(deftest ^{:stratum 1} an-accepted-resume-hands-the-runner-its-resume-facts-test
  (testing "given a failed local run with explore, plan and verify completed → the runner resumes at
            implement, skipping explore and plan; the CLI publishes no :workflow/resumed itself"
    (let [{:keys [stream] :as captured}
          (resume-with {:completed-phases [:explore :plan :verify]
                        :failed? true
                        :machine-snapshot {:execution/mode :local :execution/id (random-uuid)}
                        :phase-results {:explore {} :plan {} :verify {}}}
                       {::pipeline five-phase-pipeline})
          facts (resume-facts captured)]
      (is (= {:from-state :checkpointed :from-phase :implement :skipping [:explore :plan]} facts))
      (is (valid-resume-facts? facts))
      (is (empty? (resumed-events (es/get-events stream))))))
  (testing "given a failed implement result → implement is the resume phase, not a skipped one"
    (is (= {:from-state :checkpointed :from-phase :implement :skipping [:explore :plan]}
           (resume-facts (resume-with {:completed-phases [:explore :plan]
                                       :failed? true
                                       :machine-snapshot {:execution/mode :local :execution/id (random-uuid)}
                                       :phase-results {:explore {} :plan {}
                                                       :implement {:status :failed}}}
                                      {::pipeline five-phase-pipeline})))))
  (testing "given --from-phase plan → plan is the resume phase and explore the one skipped"
    (is (= {:from-state :checkpointed :from-phase :plan :skipping [:explore]}
           (resume-facts (resume-with {:completed-phases [:explore :plan :implement]
                                       :phase-results {:explore {} :plan {} :implement {}}
                                       :machine-snapshot {:execution/mode :local :execution/id (random-uuid)
                                                          :execution/current-phase :verify
                                                          :execution/fsm-state {:_state :running}}}
                                      {::pipeline five-phase-pipeline :from-phase :plan}))))))

(deftest ^{:stratum 1} a-resume-runs-on-the-backend-flag-test
  (let [failed-run {:completed-phases [:plan]
                    :failed? true
                    :machine-snapshot {:execution/mode :local :execution/id (random-uuid)}
                    :phase-results {:plan {}}}
        client-backend (fn [opts] (get (resume-with failed-run opts) :backend ::no-client))]
    (testing "given --backend → the resumed run's client is made for that backend"
      (let [flag-backend :claude]
        (is (= flag-backend (client-backend {:backend flag-backend})))))
    (testing "without it → no override, so the workflow's or config.edn's backend is used"
      (is (nil? (client-backend {}))))))

(deftest ^{:stratum 1} a-run-with-no-phase-left-is-refused-test
  (let [every-phase {:completed-phases [:plan :implement :verify]
                     :phase-results {:plan {} :implement {} :verify {}}}
        with-status (fn [status]
                      (assoc every-phase :failed? (= :failed status)
                             :machine-snapshot {:execution/id (random-uuid) :execution/mode :local
                                                :execution/status status}))
        attempt     (fn [history opts]
                      (let [{:keys [opts thrown printed]} (resume-with history (merge {::status :completed} opts))
                            data (ex-data thrown)]
                        {:started? (some? opts) :resumes-from (get-in opts [:resume-from :from-phase])
                         :refusal (select-keys data [:anomaly/category :phases])
                         :message (:anomaly/message data) :printed printed}))]
    (testing "given every phase completed in a run not recorded as completed → no attempt starts, and
              the refusal says what to pass to run a phase again"
      (doseq [history [(with-status :cancelled) (with-status :failed)]]
        (let [{:keys [started? refusal message]} (attempt history {})]
          (is (false? started?))
          (is (= {:anomaly/category :anomalies/conflict :phases [:plan :implement :verify]} refusal))
          (is (str/includes? message "--from-phase")))))
    (testing "given that run and --from-phase → an attempt from that phase"
      (is (= [true :verify]
             ((juxt :started? :resumes-from) (attempt (with-status :failed) {:from-phase :verify})))))
    (testing "given a running snapshot of a workflow that defines no pipeline → it resumes, and no
              count of its phases is printed"
      (let [{:keys [started? printed]} (attempt (with-status :running) {::pipeline nil :quiet false})]
        (is (true? started?))
        (is (not-any? #(re-find #"phases remaining|every phase" %) printed))))))

(deftest ^{:stratum 1} a-resume-continues-the-runs-sequence-test
  (let [run-id (random-uuid)
        events-already-saved 7
        history {:completed-phases [:plan] :phase-results {:plan {}}
                 :machine-snapshot {:execution/mode :local :execution/id run-id}}
        resumed-number (fn [opts]
                         ;; The run's numbered events, saved as the stream writes them.
                         (doseq [n (range events-already-saved)]
                           (write-event! (io/file sut/events-dir "live" (str run-id))
                                         (format "20260420T000002Z-%02d.json" n)
                                         {"~:event/type" "~:workflow/phase-completed"
                                          "~:workflow/id" (str "~u" run-id)
                                          "~:event/timestamp" "~t2026-04-20T00:00:02.000Z"
                                          "~:event/sequence-number" n}))
                         ;; Then publish what the runner's admission publishes.
                         (let [{:keys [stream] :as captured} (resume-with history opts)
                               attempt (get-in captured [:opts :workflow-id])]
                           (es/publish! stream (resumed-event stream attempt (resume-facts captured)))
                           (->> (es/get-events stream) resumed-events first :event/sequence-number)))]
    (testing "given a resume under the run's own id → numbered after its saved events, not from 0"
      (with-running-run run-id #(is (= events-already-saved (resumed-number {})))))
    (testing "given a new attempt → numbered from 0 under its own id, not after the run's events"
      (with-running-run run-id #(is (zero? (resumed-number {:run-id (str (random-uuid))})))))))

(deftest ^{:stratum 1} a-resume-the-runner-refuses-publishes-nothing-test
  (testing "given a run that is live by the time run-pipeline claims it → no event published"
    (let [{:keys [stream refused?]}
          (resume-with {:completed-phases [:explore :plan :verify]
                        :failed? true
                        :machine-snapshot {:execution/mode :local :execution/id (random-uuid)}
                        :phase-results {:explore {} :plan {} :verify {}}}
                       {::pipeline five-phase-pipeline ::owner-busy true})]
      (is (true? refused?))
      (is (empty? (es/get-events stream))))))

(deftest ^{:stratum 1} a-snapshot-resume-names-its-fsm-state-and-full-phase-test
  (testing "given a snapshot parked in a namespaced phase → the snapshot's state keyword and
            the phase with its namespace, so the phases before it are the ones skipped"
    (let [facts (resume-facts
                 (resume-with {:completed-phases [:plan]
                               :phase-results {:plan {}}
                               :machine-snapshot {:execution/mode :local :execution/id (random-uuid)
                                                  :execution/current-phase :opsv/verify
                                                  :execution/fsm-state {:_state :running :redirect-count 1}}}
                              {::pipeline [{:phase :plan} {:phase :opsv/verify} {:phase :release}]}))]
      (is (= {:from-state :running :from-phase :opsv/verify :skipping [:plan]} facts))
      (is (valid-resume-facts? facts)))))

(deftest ^{:stratum 1} a-resume-reports-the-phase-it-starts-at-test
  (let [pipeline (fn [& phases] (mapv #(hash-map :phase %) phases))
        report (fn [reconstructed pipeline]
                 (let [captured (resume-with (merge {:completed-phases [:plan] :phase-results {:plan {}}} reconstructed)
                                             {::pipeline pipeline :quiet false})]
                   [(first (filter #(str/starts-with? % "Resuming from phase") (:printed captured)))
                    (resume-facts captured)]))
        snapshot (fn [phase index]
                   {:execution/id (random-uuid) :execution/mode :local
                    :execution/current-phase phase
                    :execution/phase-index index
                    :execution/fsm-state {:_state :running}})]
    (testing "given a snapshot past the pipeline's first phase → its phase, and only the phases from there on remain"
      (is (= ["Resuming from phase: verify (2 phases remaining)"
              {:from-state :running :from-phase :verify :skipping [:plan :implement]}]
             (report {:machine-snapshot (snapshot :verify 2)} (pipeline :plan :implement :verify :release)))))
    (testing "given a namespaced phase → its namespace is printed, as the resume event names it"
      (is (= ["Resuming from phase: opsv/verify (2 phases remaining)"
              {:from-state :running :from-phase :opsv/verify :skipping [:plan]}]
             (report {:machine-snapshot (snapshot :opsv/verify 1)} (pipeline :plan :opsv/verify :release)))))
    (testing "given a failed run whose snapshot recorded a later phase → the first phase that runs
              again, from its checkpoints: a terminal run is not made active again"
      (is (= ["Resuming from phase: implement (3 phases remaining)"
              {:from-state :checkpointed :from-phase :implement :skipping [:plan]}]
             (report {:failed? true :machine-snapshot (snapshot :verify 2)}
                     (pipeline :plan :implement :verify :release)))))
    (testing "given a pipeline naming a phase twice → the entry the snapshot recorded"
      (is (= ["Resuming from phase: verify (2 phases remaining)"
              {:from-state :running :from-phase :verify :skipping [:plan :verify]}]
             (report {:machine-snapshot (snapshot :verify 2)} (pipeline :plan :verify :verify :release)))))
    (testing "given a recorded index that is another phase's, or none → the phase's first entry"
      (doseq [index [0 9 nil]]
        (is (= ["Resuming from phase: verify (2 phases remaining)"
                {:from-state :running :from-phase :verify :skipping [:plan :implement]}]
               (report {:machine-snapshot (snapshot :verify index)}
                       (pipeline :plan :implement :verify :release))))))))

(deftest ^{:stratum 1} a-non-terminal-resume-names-its-phase-and-run-test
  (testing "given a quiet new attempt that stops at :running → the failure names the phase it
            started from and the attempt's run id, where its events are, not the resumed run's"
    (let [source (random-uuid)
          attempt (random-uuid)
          {:keys [thrown]} (resume-with {:completed-phases [:plan]
                                         :phase-results {:plan {}}
                                         :machine-snapshot {:execution/id source :execution/mode :local
                                                            :execution/current-phase :opsv/verify
                                                            :execution/fsm-state {:_state :running}}}
                                        {::pipeline [{:phase :plan} {:phase :opsv/verify}]
                                         ::workflow-id source ::status :running :run-id (str attempt)})]
      (is (= (str "Resume from phase opsv/verify returned non-terminal status :running; treating as failure."
                  " The events log of run " attempt " shows how far it got.")
             (:anomaly/message (ex-data thrown))))
      (is (= {:workflow-id source :run-id (str attempt) :phase :opsv/verify :status :running}
             (update (select-keys (ex-data thrown) [:workflow-id :run-id :phase :status]) :run-id str))))))

(deftest ^{:stratum 1} a-resume-prints-one-outcome-test
  (let [outcome (fn [status]
                  (let [{:keys [printed thrown]}
                        (resume-with {:completed-phases [:plan] :phase-results {:plan {}}
                                      :machine-snapshot {:execution/mode :local :execution/id (random-uuid)}}
                                     {::status status :quiet false})
                        data (ex-data thrown)]
                    {:completion-lines (filterv #(str/starts-with? % "Resumed workflow completed") printed)
                     :failure (some->> (:anomaly/message data) (re-find #"non-terminal status [^;]*"))
                     :data (find data :status)}))]
    (testing "given a terminal status → the completion line and no failure"
      (is (= {:completion-lines ["Resumed workflow completed with status: :failed"] :failure nil :data nil}
             (outcome :failed))))
    (testing "given a run that did not finish → the failure and no completion line"
      (is (= {:completion-lines [] :failure "non-terminal status :running" :data [:status :running]}
             (outcome :running))))
    (testing "given no status at all → the failure says so, and its data keeps the nil"
      (is (= {:completion-lines [] :failure "non-terminal status (none)" :data [:status nil]}
             (outcome nil))))))
