;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.cli.workflow-runner.dependency-health-test
  "Run a spec with an external pipeline result or exception. No fabricated
   failure events, metrics, engine state or supervisory rows."
  (:require [ai.miniforge.agent.interface :as agent]
            [ai.miniforge.cli.workflow-runner :as runner]
            [ai.miniforge.cli.workflow-runner.context :as context]
            [ai.miniforge.cli.workflow-runner.control :as control]
            [ai.miniforge.cli.workflow-runner.lifecycle :as lifecycle]
            [ai.miniforge.cli.workflow-runner.paths :as paths]
            [ai.miniforge.cli.workflow-runner.preflight :as preflight]
            [ai.miniforge.cli.workflow-runner.preflight-support :as support]
            [ai.miniforge.cli.workflow-runner.process :as process]
            [ai.miniforge.cli.workflow-runner.spec-run-harness :as harness]
            [ai.miniforge.event-stream.interface :as es]
            [ai.miniforge.llm.interface :as llm]
            [ai.miniforge.reliability.interface :as rel]
            [ai.miniforge.supervisory-state.interface :as supervisory]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} system []
  (let [operator (es/create-event-stream {:sinks []})
        view (supervisory/attach! operator)
        ctx (agent/create-meta-loop-context operator {:reliability {:tiers [:standard]}})]
    {:operator operator :view view :ctx ctx}))

(defn- ^{:stratum 0} run-spec!
  [{:keys [ctx]} pipeline & [overrides]]
  (harness/run-spec!
   pipeline
   (merge {#'control/meta-loop-context! (constantly ctx)
           #'control/meta-loop-cycle-wait-ms (constantly @#'control/default-meta-loop-cycle-wait-ms)
           #'runner/trigger-meta-loop-after-workflow! @#'runner/trigger-meta-loop-after-workflow!}
          overrides)))

(defn- ^{:stratum 0} row [{:keys [view]} id]
  (get-in (supervisory/table view) [:dependencies id]))

(defn- ^{:stratum 0} failed [& messages]
  (constantly {:execution/status :failed
               :execution/errors (mapv (fn [m] {:type :failure :message m}) messages)}))

(defn- ^{:stratum 0} probe-ports [output]
  ;; Exercise version gating, parsing, retries and the runner's stamp consumer.
  {#'preflight/run-backend-preflight! @#'preflight/run-backend-preflight!
   #'context/create-llm-client (constantly (llm/mock-client {:output output}))
   #'paths/resolve-cli-command-path (constantly "/test/claude")
   #'support/backend-preflight-attempts (constantly 1)
   #'process/run-cli-command (fn [cmd _ & _]
                               {:exit 0 :err "" :out (if (= "--version" (second cmd))
                                                       "1.0" output)})})

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} returned-failure-reaches-the-operator-table
  (let [{:keys [operator ctx] :as sys} (system)
        run (run-spec! sys (failed "GitHub 503" "Claude 429 private-detail"))
        [event] (es/get-events (:stream run) {:event-type :workflow/failed})
        [change] (es/get-events operator {:event-type :dependency/health-updated})
        dep (row sys :anthropic)]
    (is (= :failed (get-in run [:result :execution/status])))
    (is (= {:failure/vendor :anthropic :failure/source :external-provider
            :dependency/retryability :retryable :dependency/class :rate-limit}
           (:failure/attribution event)))
    (is (nil? (row sys :github)) "an earlier diagnostic cannot supply attribution")
    (is (nil? (:workflow/id change)))
    (is (= :degraded (:dependency/status dep)))
    (is (= (:event/timestamp event) (:dependency/last-observed-at dep)))
    (is (= (:failure/class event) (:failure/class dep)))
    (is (= dep (get-in (rel/current-state (:reliability-engine ctx))
                       [:dependency-health :anthropic])))
    (is (= 1 (count (:failure-events @(:metrics-store ctx)))))
    (is (empty? (:dependency/incidents @(:metrics-store ctx))))
    (is (not (.contains (pr-str [change dep @(:metrics-store ctx)]) "private-detail")))))

(deftest ^{:stratum 1} distinct-failures-cross-the-configured-threshold
  (let [{:keys [ctx operator] :as sys} (system)
        failure (ex-info "GitHub 503" {})]
    (is (identical? failure (:thrown (run-spec! sys (fn [& _] (throw failure))))))
    (let [cycles (repeatedly 3 #(future (agent/run-cycle-from-context! ctx)))]
      (doseq [job (doall cycles)] @job))
    (is (= 1 (:dependency/failure-count (row sys :github))))
    (is (= 1 (count (es/get-events operator {:event-type :dependency/health-updated}))))
    (run-spec! sys (failed "GitHub 503"))
    (is (= :healthy (:dependency/status (row sys :github))))
    (run-spec! sys (failed "GitHub 503"))
    (is (= :unavailable (:dependency/status (row sys :github))))
    (is (= :platform (:dependency/kind (row sys :github))))
    (is (= 3 (count (:workflow-metrics @(:metrics-store ctx)))))
    (is (= 3 (count (:failure-events @(:metrics-store ctx)))))))

(deftest ^{:stratum 1} only-a-verified-matching-probe-clears-a-provider
  (let [{:keys [ctx operator] :as sys} (system)
        ok (constantly {:execution/status :completed})
        ports (probe-ports "{\"ok\":true}")]
    (run-spec! sys (failed "Claude 429"))
    (run-spec! sys (failed "GitHub 403 forbidden"))
    (run-spec! sys ok)
    (is (= :degraded (:dependency/status (row sys :anthropic))))
    (is (some? (:thrown (run-spec! sys ok (probe-ports "{\"ok\":false}")))))
    (is (empty? (:dependency/recoveries @(:metrics-store ctx))))
    (is (= :completed (get-in (run-spec! sys ok ports) [:result :execution/status])))
    (is (= :healthy (:dependency/status (row sys :anthropic))))
    (is (= 0 (:dependency/failure-count (row sys :anthropic))))
    (is (= :operator-action-required (:dependency/status (row sys :github))))
    (is (= [:degraded] (mapv :dependency/previous-status
                             (es/get-events operator {:event-type :dependency/recovered}))))
    (run-spec! sys (failed "Claude 429") ports)
    (is (= :degraded (:dependency/status (row sys :anthropic))))
    (is (= 1 (:dependency/failure-count (row sys :anthropic))))
    (is (= 1 (count (es/get-events operator {:event-type :dependency/recovered}))))))

(deftest ^{:stratum 1} no-attribution-from-class-alone-or-interruption
  (let [{:keys [view] :as sys} (system)]
    (run-spec! sys (failed "ordinary assertion failure"))
    (run-spec! sys (fn [& _] (throw (InterruptedException. "Claude 429"))))
    (run-spec! sys (constantly {:execution/status :cancelled :execution/metrics {:duration-ms 1}}))
    (is (empty? (:dependencies (supervisory/table view))))
    (run-spec! sys (failed "Codex cannot access session files permission denied"))
    (is (= :environment (:dependency/kind (row sys :codex))))
    (is (= :operator-action-required (:dependency/status (row sys :codex))))))

(deftest ^{:stratum 1} an-append-during-publication-survives-acknowledgement
  (let [{:keys [ctx operator] :as sys} (system)
        second-run (es/create-event-stream {:sinks []})
        captured (atom nil)]
    (agent/attach-run-stream! ctx second-run ::second-run)
    (es/subscribe! operator ::during-publication
                   (fn [event]
                     (when (and (= :dependency/health-updated (:event/type event))
                                (compare-and-set! captured nil event))
                       (lifecycle/publish-completion-event
                        second-run (random-uuid) ((failed "GitHub 503"))))))
    (run-spec! sys (failed "Claude 429"))
    (is (= [:github] (mapv :failure/vendor (:dependency/incidents @(:metrics-store ctx)))))
    (is (nil? (row sys :github)))
    (agent/run-cycle-from-context! ctx)
    (is (= 1 (:dependency/failure-count (row sys :github))))
    (is (= 1 (:dependency/failure-count (row sys :anthropic))))
    (is (empty? (:dependency/incidents @(:metrics-store ctx))))))

(deftest ^{:stratum 1} an-engine-failure-leaves-the-input-for-retry
  (let [{:keys [ctx] :as sys} (system)
        error (ex-info "cycle interrupted" {})
        run (run-spec! sys (failed "GitHub 503")
                       {#'rel/compute-cycle! (fn [& _] (throw error))})]
    (is (= :failed (get-in run [:result :execution/status])))
    (is (= 1 (count (:dependency/incidents @(:metrics-store ctx)))))
    (agent/run-cycle-from-context! ctx)
    (agent/run-cycle-from-context! ctx)
    (is (= 1 (:dependency/failure-count (row sys :github))))
    (is (empty? (:dependency/incidents @(:metrics-store ctx))))))

(deftest ^{:stratum 1} a-later-cycle-failure-cannot-replay-committed-incidents
  (let [{:keys [ctx] :as sys} (system)
        calls (atom 0)
        run (run-spec! sys (failed "GitHub 503")
                       {#'rel/evaluate-degradation!
                        (fn [manager budgets]
                          (is (identical? (:degradation-manager ctx) manager))
                          (is (= (:budgets (rel/current-state (:reliability-engine ctx))) budgets))
                          (swap! calls inc)
                          (throw (ex-info "after the engine commit" {})))})]
    (is (= :failed (get-in run [:result :execution/status])))
    (is (= 1 @calls))
    (is (empty? (:dependency/incidents @(:metrics-store ctx))))
    (agent/run-cycle-from-context! ctx)
    (is (= 1 (:dependency/failure-count (row sys :github))))))

(deftest ^{:stratum 1} test-codex-probe-clears-only-openai
  (let [sys (system)
        ok (constantly {:execution/status :completed})
        client (llm/create-client {:backend :codex})
        output (str "{\"type\":\"item.completed\",\"item\":{\"type\":\"agent_message\","
                    "\"text\":\"{\\\"ok\\\":true}\"}}\n{\"type\":\"turn.completed\"}")
        ports (assoc (probe-ports output)
                     #'context/create-llm-client (constantly client)
                     #'paths/resolve-cli-command-path (constantly "/test/codex"))
        governed (assoc ports #'context/create-llm-client (constantly (llm/governed-client client)))]
    (run-spec! sys (failed "Codex 429"))
    (run-spec! sys (failed "Claude 429"))
    (is (= :degraded (:dependency/status (row sys :openai))))
    (is (= :completed (get-in (run-spec! sys ok governed) [:result :execution/status])))
    (is (= :degraded (:dependency/status (row sys :openai))))
    (is (= :completed (get-in (run-spec! sys ok ports) [:result :execution/status])))
    (is (= :healthy (:dependency/status (row sys :openai))))
    (is (= :degraded (:dependency/status (row sys :anthropic))))))

(deftest ^{:stratum 1} test-a-recursive-cycle-cannot-acknowledge-uncommitted-inputs
  (let [{:keys [operator ctx] :as sys} (system)
        during (promise)]
    (es/subscribe! operator ::nested
                   (fn [event]
                     (when (= :dependency/health-updated (:event/type event))
                       (let [nested (agent/run-cycle-from-context! ctx)
                             pending (:dependency/incidents @(:metrics-store ctx))]
                         (deliver during [nested (count pending)])))))
    (run-spec! sys (failed "Claude 429"))
    (is (= [nil 1] (deref during 5000 ::missing)))
    (is (empty? (:dependency/incidents @(:metrics-store ctx))))
    (is (= 1 (:dependency/failure-count (row sys :anthropic))))))

(comment ::dependency-health-test)
