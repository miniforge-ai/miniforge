;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.governed-host-reads-test
  "A governed run stops, with a cataloged refusal, before a phase or gate
   that would read the host worktree runs; a local run is unchanged."
  (:require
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

(defn- ^{:stratum 0} interceptor
  "ENTRY's interceptor: its :enter records the phase in RAN and completes."
  [ran entry]
  {:name   (:phase entry)
   :config entry
   :enter  (fn [ctx]
             (swap! ran conj (:phase entry))
             (assoc ctx :phase {:name (:phase entry) :status :completed :started-at 0
                                :result {:status :success :output {}}}))})

(deftest ^{:stratum 0} each-host-reader-is-refused-only-when-governed-test
  (let [governed {:execution/mode :governed}]
    (doseq [phase [:verify :review :release :compliance-execute]]
      (is (= phase (:phase (sut/refusal {:config {:phase phase}} governed))) (str phase))
      (is (nil? (sut/refusal {:config {:phase phase}} {:execution/mode :local})) (str phase " local")))
    (doseq [gate [:policy-verify :policy-review :stale-references :format]]
      (is (= [gate] (:gates (sut/refusal {:config {:phase :implement :gates [:syntax gate]}} governed)))
          (str gate))
      (is (nil? (sut/refusal {:config {:phase :implement :gates [gate]}} {:execution/mode :local}))
          (str gate " local")))
    (testing "a phase and gates that read the capsule run"
      (is (nil? (sut/refusal {:config {:phase :implement :gates [:syntax :lint :no-secrets]}} governed)))
      (is (nil? (sut/refusal {:config {:phase :plan}} governed))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} run
  "Run ENTRIES in MODE until the run leaves :running. Returns [ctx phases
   entered phases started], the last from the start callback."
  [entries mode]
  (let [ran      (atom [])
        started  (atom [])
        pipeline (mapv (partial interceptor ran) entries)
        workflow {:workflow/id :governed-host-reads :workflow/version "1.0.0" :workflow/pipeline entries}
        callbacks {:on-phase-start (fn [ctx _] (swap! started conj (:execution/current-phase ctx)) nil)}]
    (loop [ctx (assoc (context/create-context workflow {:task "Test"} {}) :execution/mode mode)
           n   20]
      (if (or (zero? n) (not= :running (:execution/status ctx)))
        [ctx @ran @started]
        (recur (execution/execute-phase-step pipeline ctx callbacks context/merge-metrics
                                             context/transition-to-completed context/transition-to-failed)
               (dec n))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-governed-run-with-no-verify-stops-before-release-test
  (let [[ctx ran started] (run no-verify :governed)
        error (last (:execution/errors ctx))]
    (is (= [:plan :implement] ran) "release is not entered")
    (is (= [:plan :implement] started) "nor started")
    (is (= :failed (:execution/status ctx)))
    (is (= [:governed-host-read-refused :release []] [(:type error) (:phase error) (:gates error)]))
    (is (= (messages/t :governed/host-read-phase-refused {:phase "release"}) (:message error))))
  (testing "a local run of the same workflow releases"
    (let [[ctx ran] (run no-verify :local)]
      (is (= [:plan :implement :release :done] ran))
      (is (= :completed (:execution/status ctx))))))

(deftest ^{:stratum 2} a-refused-phase-ends-the-run-without-a-redirect-test
  (let [[ctx ran] (run [{:phase :implement} {:phase :verify :on-fail :implement} {:phase :done}] :governed)]
    (is (= [:implement] ran) "implement does not run again")
    (is (= :failed (:execution/status ctx)))))

(deftest ^{:stratum 2} a-host-reading-gate-refuses-its-phase-before-it-runs-test
  (let [[ctx ran] (run [{:phase :plan} {:phase :implement :gates [:syntax :stale-references]} {:phase :done}]
                       :governed)
        error (last (:execution/errors ctx))]
    (is (= [:plan] ran))
    (is (= [:implement [:stale-references]] [(:phase error) (:gates error)]))
    (is (= (messages/t :governed/host-read-gates-refused {:phase "implement" :gates "stale-references"})
           (:message error)))))
