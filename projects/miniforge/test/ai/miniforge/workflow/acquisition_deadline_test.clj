;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.acquisition-deadline-test
  "A governed run whose deadline passes while its capsule is acquired, run
   through `run-pipeline`: it is returned failed with its timeout (N11
   §2.2), starts no phase, and frees its owner lock; a resume whose
   deadline passed first keeps its checkpoint; and a phase callback that
   throws after the deadline gives the timeout. Here, not in the workflow
   component, because a whole run takes over 100 ms.

   It uses no brick's test namespace: `bb test:integration` runs project
   tests without the bricks' test directories. Its one phase is
   registered below, and its checkpoint root comes from this project's
   `checkpoint-root-support`."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.clock.interface :as clock]
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.phase.interface :as phase]
   [ai.miniforge.response.interface :as response]
   [ai.miniforge.tenancy.interface :as tenancy]
   [ai.miniforge.workflow.checkpoint-store :as checkpoint-store]
   [ai.miniforge.workflow.checkpoint-store-records :as checkpoint-records]
   [ai.miniforge.workflow.checkpoint-root-support :as checkpoint-root-support]
   [ai.miniforge.workflow.context :as ctx]
   [ai.miniforge.workflow.messages :as messages]
   [ai.miniforge.workflow.runner :as runner]
   [ai.miniforge.workflow.runner-cleanup :as cleanup]
   [ai.miniforge.workflow.runner-environment :as environment]
   [ai.miniforge.workflow.runner-phase-step :as phase-step]
   [clojure.test :refer [deftest is testing use-fixtures]]
   [slingshot.slingshot :refer [throw+]]))

(use-fixtures :each checkpoint-root-support/with-temp-checkpoint-root)

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private refusal-message
  "What :acquisition-deadline-refusing says of every input."
  "this phase takes no input")

(def ^{:stratum 0} ^:private start-ms
  "The epoch millisecond the test clock reads when the run starts."
  1000000)

(defn- ^{:stratum 0} timeout-error [result]
  (some #(when (= :pipeline-timeout (:type %)) %) (:execution/errors result)))

(def ^{:stratum 0} ^:private workflow
  "A governed workflow with a 90-second limit of its own."
  {:workflow/id :acquisition-deadline
   :workflow/version "1.0.0"
   :workflow/config {:max-total-time-seconds 90}
   :workflow/pipeline [{:phase :acquisition-deadline-done}]})

;------------------------------------------------------------------------------ Layer 1

;; :acquisition-deadline-done, the phase every workflow here runs,
;; completes at once.
(defmethod ^{:stratum 1} phase/get-phase-interceptor-method :acquisition-deadline-done
  [config]
  {:name   ::done
   :config (phase/merge-with-defaults config)
   :enter  (fn [ctx]
             (phase/enter-context ctx :acquisition-deadline-done :deadline-tester [] {:tokens 1 :iterations 1 :time-seconds 1}
                                  (System/currentTimeMillis) nil))
   :leave  (fn [ctx]
             (-> ctx
                 (assoc-in [:phase :status] :completed)
                 (assoc-in [:phase :result] (phase/success nil "done" {:tokens 0 :duration-ms 0}))))
   :error  (fn [ctx _] ctx)})

;; :acquisition-deadline-refusing refuses every input before any phase runs.
(defmethod ^{:stratum 1} phase/get-phase-interceptor-method :acquisition-deadline-refusing
  [config]
  {:name         ::refusing
   :config       (phase/merge-with-defaults config)
   :refuse-input (constantly (anomaly/anomaly :invalid-input refusal-message {}))
   :enter        identity
   :leave        identity
   :error        (fn [ctx _] ctx)})

(defn- ^{:stratum 1} run-past-the-deadline
  "Run `workflow` governed as RUN-ID, with an acquisition that fails once
   the deadline has passed. PHASE-RAN is set when a phase starts."
  [run-id phase-ran]
  (let [now (atom start-ms)]
    (with-redefs [clock/now-ms (fn [] @now)
                  environment/acquire-execution-environment!
                  (fn [_ _]
                    (reset! now (+ start-ms (* 1000 (get-in workflow [:workflow/config :max-total-time-seconds]))))
                    (throw+ {:anomaly/category :anomalies.executor/acquisition-failed}))
                  phase-step/execute-phase (fn [_ context _ _] (reset! phase-ran true) context)]
      (runner/run-pipeline workflow {:task "x"}
                           {:execution-mode        :governed
                            :workflow-id           run-id
                            :skip-lifecycle-events true}))))

(defn- ^{:stratum 1} acquired-past-the-deadline
  "Run `workflow` governed, with an acquisition that moves the clock past
   the deadline and returns ACQUIRED, an environment or nil, and stops
   the run first when STOP? is set. Returns [result phase-ran? released],
   RELEASED being the environment the run's cleanup was given."
  [acquired stop?]
  (let [now      (atom start-ms)
        control  (atom {:paused false :stopped false :adjustments {}})
        ran      (atom false)
        released (atom ::none)]
    (with-redefs [clock/now-ms (fn [] @now)
                  environment/acquire-execution-environment!
                  (fn [_ _]
                    (when stop? (swap! control assoc :stopped true))
                    (reset! now (+ start-ms (* 1000 (get-in workflow [:workflow/config :max-total-time-seconds]))))
                    acquired)
                  phase-step/execute-phase (fn [_ context _ _] (reset! ran true) context)
                  cleanup/post-workflow-cleanup! (fn [_ _ _ _ env] (reset! released env))]
      [(runner/run-pipeline workflow {:task "x"}
                            {:execution-mode        :governed
                             :workflow-id           (random-uuid)
                             :skip-lifecycle-events true
                             :control-state         control})
       @ran
       @released])))

(deftest ^{:stratum 1} test-a-run-without-an-environment-times-out-before-its-input-is-checked
  (testing "given a run that acquires nothing, whose deadline passed, on input a phase
            refuses → it fails with its timeout, not the refusal"
    (let [result (runner/run-pipeline {:workflow/id :refusing-deadline
                                       :workflow/version "1.0.0"
                                       :workflow/pipeline [{:phase :acquisition-deadline-refusing}]}
                                      {:task "x"}
                                      {:skip-environment?     true
                                       :skip-lifecycle-events true
                                       :run-time-limit        {:time-limit-ms 1000 :deadline-ms 1}})]
      (is (= :failed (:execution/status result)))
      (is (some? (timeout-error result)))
      (is (not-any? #(= refusal-message (:message %)) (:execution/errors result))))))

(deftest ^{:stratum 1} test-a-resume-timed-out-before-start-keeps-its-checkpoint
  (testing "given a resume whose deadline passed before acquisition → it fails with its
            timeout on its checkpoint's context: the run id, saved
            artifacts, acting identity and phase results stay"
    (checkpoint-root-support/call-with-temp-checkpoint-root
     (fn [root]
       (let [stamp    (java.time.Instant/parse "2026-12-25T00:00:00Z")
             acting   (tenancy/establish-acting (tenancy/operator-identity "operator" stamp) stamp)
             workflow {:workflow/id :test :workflow/version "1.0.0"
                       :workflow/pipeline [{:phase :acquisition-deadline-done}]}
             artifact {:status :success :summary "from the earlier attempt"}
             saved    (-> (ctx/create-context workflow {:task "Test"} {:acting acting})
                          (assoc :execution/mode :local :execution/artifacts [artifact]))
             results  {:plan {:status :completed :summary "plan"}}
             result   (runner/run-pipeline workflow {:task "Test"}
                                           {:checkpoint/root root
                                            :resume-machine-snapshot (checkpoint-records/build-machine-snapshot saved)
                                            :resume-phase-results results
                                            :run-time-limit {:time-limit-ms 1000 :deadline-ms 1}})
             stored   (checkpoint-store/load-checkpoint-data (:execution/id result) {:checkpoint/root root})]
         (is (= :failed (:execution/status result)))
         (is (some? (timeout-error result)))
         (is (= (:execution/id saved) (:execution/id result)))
         (is (= results (select-keys (:phase-results stored) (keys results))))
         (is (= [artifact] (get-in stored [:machine-snapshot :execution/artifacts])))
         (is (= acting (get-in stored [:machine-snapshot :execution/acting]))))))))

(deftest ^{:stratum 1} test-a-callback-throwing-after-the-deadline-gives-the-timeout
  (testing "given an :on-phase-complete that throws once the deadline has passed → the
            run fails with its timeout, the exception kept as its cause"
    (let [now    (atom start-ms)
          limit  {:time-limit-ms 1000 :deadline-ms (+ start-ms 1000)}
          result (with-redefs [clock/now-ms (fn [] @now)]
                   (runner/run-pipeline {:workflow/id :callback-deadline
                                         :workflow/version "1.0.0"
                                         :workflow/pipeline [{:phase :acquisition-deadline-done}]}
                                        {:task "x"}
                                        {:skip-environment?     true
                                         :skip-lifecycle-events true
                                         :run-time-limit        limit
                                         :on-phase-complete     (fn [& _]
                                                                  (reset! now (+ start-ms 2000))
                                                                  (throw (ex-info "callback failed" {})))}))]
      (is (= :failed (:execution/status result)))
      (is (= :pipeline-exception (get-in (timeout-error result) [:data :timeout/cause])))
      (is (some #(= :pipeline-exception (:type %)) (:execution/errors result)))
      (is (= :anomalies.executor/timeout (response/last-anomaly (:execution/response-chain result)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-stop-during-acquisition-wins-over-the-deadline
  (testing "given a run stopped while its acquisition returned after the deadline → it ends
            :cancelled with the stop recorded, no timeout and no phase, and its
            environment is released"
    (let [env                      {:environment-id "env-1"}
          [result ran? released]   (acquired-past-the-deadline env true)]
      (is (= :cancelled (:execution/status result)))
      (is (some #(= :dashboard-stop (:type %)) (:execution/errors result)))
      (is (nil? (timeout-error result)))
      (is (false? ran?))
      (is (= env released))))
  (testing "given a run stopped while its acquisition returned nothing after the deadline →
            it still ends :cancelled"
    (let [[result ran?] (acquired-past-the-deadline nil true)]
      (is (= :cancelled (:execution/status result)))
      (is (nil? (timeout-error result)))
      (is (false? ran?)))))

(deftest ^{:stratum 2} test-a-capsule-returned-after-the-deadline-is-the-runs-evidence
  (testing "given a capsule returned after the deadline → the run fails with its timeout,
            its evidence names that capsule's runtime and image, and it is released"
    (let [env                 {:environment-id       "env-1"
                               :executor             (reify dag/TaskExecutor (executor-type [_] :docker))
                               :environment-metadata {:image-digest "sha256:late"}}
          [result _ released] (acquired-past-the-deadline env false)
          output              (:execution/output result)]
      (is (some? (timeout-error result)))
      (is (= :docker (:evidence/runtime-class output)))
      (is (= "sha256:late" (:evidence/image-digest output)))
      (is (= env released)))))

(deftest ^{:stratum 2} test-a-deadline-passed-in-acquisition-fails-the-run
  (testing "given a deadline passed in acquisition → run-pipeline returns the run failed with
            its timeout, no phase started, and its owner lock free for another run of the id"
    (let [run-id (random-uuid)
          ran    (atom false)
          result (run-past-the-deadline run-id ran)
          error  (timeout-error result)]
      (is (false? @ran))
      (is (= :failed (:execution/status result)))
      (is (= (messages/t :status/pipeline-timeout {:seconds (get-in workflow [:workflow/config :max-total-time-seconds])}) (:message error)))
      (is (= :anomalies.executor/acquisition-failed (get-in error [:data :timeout/cause])))
      (is (= :anomalies.executor/timeout (response/last-anomaly (:execution/response-chain result))))
      (is (= :governed (get-in result [:execution/output :evidence/execution-mode])))
      (is (= {:time-limit-ms 90000 :deadline-ms (+ start-ms 90000)} (:execution/time-limit result)))
      (is (= :failed (:execution/status (run-past-the-deadline run-id ran)))
          "a second run of the id took the lock"))))

(phase/register-phase-defaults! :acquisition-deadline-refusing
                                {:phase :acquisition-deadline-refusing :agent :deadline-tester :gates []
                                 :budget {:tokens 1 :iterations 1 :time-seconds 1}})

(phase/register-phase-defaults! :acquisition-deadline-done
                                {:phase :acquisition-deadline-done :agent :deadline-tester :gates []
                                 :budget {:tokens 1 :iterations 1 :time-seconds 1}})

(comment
  (clojure.test/run-tests 'ai.miniforge.workflow.acquisition-deadline-test))
