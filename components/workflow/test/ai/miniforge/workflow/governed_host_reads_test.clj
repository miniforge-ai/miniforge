;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.governed-host-reads-test
  "A governed run stops, with a cataloged refusal, before a phase or gate
   not traced as reading nothing from the host worktree runs, an unknown
   one included; a local run is unchanged."
  (:require
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.workflow.context :as context]
   [ai.miniforge.workflow.execution :as execution]
   [ai.miniforge.workflow.governed-host-reads :as sut]
   [ai.miniforge.workflow.messages :as messages]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} no-verify
  "A published workflow with no verify phase: implement goes straight to
   release."
  [{:phase :plan}
   {:phase :implement}
   {:phase :release}
   {:phase :done}])

(def ^{:stratum 0} governed
  "A governed run's context with all of its capsule wiring."
  {:execution/mode :governed :execution/executor ::capsule :execution/environment-id "env-1"
   :execution/execute-fn (fn [& _] {:ok? true :data {:exit-code 0}})})

(defn- ^{:stratum 0} interceptor
  "ENTRY's interceptor: its :enter records the phase in RAN and completes."
  [ran entry]
  {:name   (:phase entry)
   :config entry
   :enter  (fn [ctx]
             (swap! ran conj (:phase entry))
             (assoc ctx :phase {:name (:phase entry) :status :completed :started-at 0
                                :result {:status :success :output {}}}))})

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} only-the-allowed-phases-and-gates-run-when-governed-test
  (testing "each allowed phase, with every allowed gate, runs"
    (doseq [phase sut/capsule-safe-phases]
      (is (nil? (sut/refusal {:config {:phase phase :gates (vec sut/capsule-safe-gates)}} governed)) (str phase))))
  (testing "a phase off the list is refused, an unknown or unnamed one too, and runs when local"
    (doseq [phase [:explore :implement :verify :review :release :compliance-execute :made-up nil]]
      (let [refused (sut/refusal {:config {:phase phase}} governed)]
        (is (= [phase (messages/t :governed/host-read-phase-refused {:phase (str (some-> phase name))})]
               [(:phase refused) (:message refused)])
            (str phase)))
      (is (nil? (sut/refusal {:config {:phase phase}} {:execution/mode :local})) (str phase " local"))))
  (testing "a gate off the list refuses its phase, an unknown one too, and runs when local"
    (doseq [gate [:format :stale-references :policy-verify :tests-pass :precommit-discipline :made-up-gate]]
      (is (= [gate] (:gates (sut/refusal {:config {:phase :plan :gates [:plan-complete gate]}} governed)))
          (str gate))
      (is (nil? (sut/refusal {:config {:phase :plan :gates [gate]}} {:execution/mode :local}))
          (str gate " local"))))
  (testing "of the implement phase type's default gates, only format and stale-references are refused"
    (is (= [:format :stale-references]
           (:gates (sut/refusal {:config {:phase :plan :gates [:syntax :format :lint :no-secrets
                                                               :codex-consultation :stale-references]}}
                                governed))))))

(deftest ^{:stratum 1} any-sign-of-a-governed-run-turns-the-guard-on-test
  (let [client (llm/create-client {:backend :claude :exec-fn (fn [& _] {:out "" :err "" :exit 0})})
        plan {:config {:phase :plan}}
        incomplete (messages/t :governed/capsule-wiring-incomplete {:phase "plan"})]
    (testing "one sign alone turns the guard on, and refuses even an allowed phase"
      (doseq [[label ctx] [["mode" {:execution/mode :governed}]
                           ["a governed client" {:llm-backend (llm/governed-client client)}]
                           ["the executor's execute!" {:execution/execute-fn (fn [& _] {:ok? true})}]]]
        (is (sut/governed? ctx) label)
        (is (= incomplete (:message (sut/refusal plan ctx))) label)))
    (testing "the full wiring lets plan run; any part missing, or an unmarked client, refuses it"
      (is (nil? (sut/refusal plan (assoc governed :llm-backend (llm/governed-client client)))))
      (doseq [k [:execution/executor :execution/environment-id :execution/execute-fn]]
        (is (= incomplete (:message (sut/refusal plan (dissoc governed k)))) (str k)))
      (is (= incomplete (:message (sut/refusal plan (assoc governed :llm-backend client))))))
    (testing "a local run with an unmarked client is not guarded"
      (is (not (sut/governed? {:execution/mode :local :llm-backend client})))
      (is (nil? (sut/refusal {:config {:phase :release}} {:execution/mode :local :llm-backend client}))))))

(defn- ^{:stratum 1} run
  "Run ENTRIES in MODE until the run leaves :running. Returns [ctx phases
   entered phases started], the last from the start callback."
  [entries mode]
  (let [ran      (atom [])
        started  (atom [])
        pipeline (mapv (partial interceptor ran) entries)
        workflow {:workflow/id :governed-host-reads :workflow/version "1.0.0" :workflow/pipeline entries}
        callbacks {:on-phase-start (fn [ctx _] (swap! started conj (:execution/current-phase ctx)) nil)}]
    (loop [ctx (merge (context/create-context workflow {:task "Test"} {})
                      (if (= :governed mode) governed {:execution/mode mode}))
           n   20]
      (if (or (zero? n) (not= :running (:execution/status ctx)))
        [ctx @ran @started]
        (recur (execution/execute-phase-step pipeline ctx callbacks context/merge-metrics
                                             context/transition-to-completed context/transition-to-failed)
               (dec n))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-governed-run-with-no-verify-never-reaches-release-test
  (let [[ctx ran started] (run no-verify :governed)
        error (last (:execution/errors ctx))]
    (is (= [:plan] ran) "implement and release are not entered")
    (is (= [:plan] started) "nor started")
    (is (= :failed (:execution/status ctx)))
    (is (= [:governed-host-read-refused :implement []] [(:type error) (:phase error) (:gates error)]))
    (is (= (messages/t :governed/host-read-phase-refused {:phase "implement"}) (:message error))))
  (testing "a local run of the same workflow releases"
    (let [[ctx ran] (run no-verify :local)]
      (is (= [:plan :implement :release :done] ran))
      (is (= :completed (:execution/status ctx))))))

(deftest ^{:stratum 2} a-refused-phase-ends-the-run-without-a-redirect-test
  (let [[ctx ran] (run [{:phase :plan} {:phase :verify :on-fail :plan} {:phase :done}] :governed)]
    (is (= [:plan] ran) "plan does not run again")
    (is (= :failed (:execution/status ctx)))))

(deftest ^{:stratum 2} a-gate-off-the-list-refuses-its-phase-before-it-runs-test
  (let [[ctx ran] (run [{:phase :plan :gates [:plan-complete :stale-references]} {:phase :done}] :governed)
        error (last (:execution/errors ctx))]
    (is (= [] ran))
    (is (= [:plan [:stale-references]] [(:phase error) (:gates error)]))
    (is (= (messages/t :governed/host-read-gates-refused {:phase "plan" :gates "stale-references"})
           (:message error)))))
