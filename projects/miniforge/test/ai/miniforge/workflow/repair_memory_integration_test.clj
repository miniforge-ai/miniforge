;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow.repair-memory-integration-test
  (:require [ai.miniforge.agent.interface :as agent]
            [ai.miniforge.phase.interface.repair-memory :as memory]
            [ai.miniforge.phase-software-factory.implement :as implement]
            [ai.miniforge.policy-pack.detection :as policy]
            [ai.miniforge.workflow.checkpoint-store :as store]
            [ai.miniforge.workflow.checkpoint-test-support :as support]
            [ai.miniforge.workflow.context :as context]
            [ai.miniforge.workflow.execution-lifecycle :as lifecycle]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} workflow
  {:workflow/id :factory :workflow/version "1.0.0"
   :workflow/pipeline [{:phase :implement} {:phase :verify}]})

(defn- ^{:stratum 0} record [ctx phase result]
  (lifecycle/process-phase-result ctx phase result (fn [metrics _] metrics)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} fresh-attempt-restores-only-the-committed-prefix
  (support/call-with-temp-checkpoint-root
   (fn [root]
     (let [opts {:checkpoint/root root :repair-memory/read? (constantly true)}
           start (assoc (context/create-context workflow {:task/id :a} opts) :execution/mode :local)
           first-id (:execution/id start)
           ctx (-> start
                   (record :implement {:status :retrying})
                   (record :implement {:status :completed})
                   (record :verify {:status :failed :phase/gate-failures
                                    [{:gate :lint :errors [{:check/unfinished "timeout"}]}]}))
           _ (store/persist-execution-state! ctx)
           loaded (store/load-checkpoint-data first-id opts)
           snapshot (:machine-snapshot loaded)
           next-id (random-uuid)
           restored (context/restore-context workflow {} (assoc snapshot :execution/id next-id)
                                             (:phase-results loaded) (assoc opts :resume-reset-terminal? true))
           resumed (record restored :implement {:status :completed})]
       (is (= (:execution/repair-memory ctx) (:execution/repair-memory snapshot)))
       (is (= [:retrying :completed :denied] (mapv :outcome (memory/recent restored))))
       (is (= 1 (:unassessed (last (memory/recent restored)))))
       (is (= [first-id first-id first-id next-id]
              (mapv :attempt (get-in resumed [:execution/repair-memory :rows]))))
       (is (= [2 3 4] (mapv :position (memory/recent resumed))))
       (is (= snapshot (:machine-snapshot (store/load-checkpoint-data first-id opts))))
       (is (nil? (memory/recent (dissoc restored :execution/opts))))
       (is (not (contains? snapshot :execution/opts)))
       (is (= {} @(:execution/judge-verdicts restored)))
       (is (nil? (memory/recent start)))))))

(deftest ^{:stratum 1} a-mixed-denial-preserves-the-gate-but-guides-only-assessed-repairs
  (support/call-with-temp-checkpoint-root
   (fn [root]
     (let [opts {:checkpoint/root root :repair-memory/read? (constantly true)}
           input {:description "Repair the conversion." :files-in-scope ["a.clj"]}
           start (assoc (context/create-context workflow input opts)
                        :execution/worktree-path root :execution/mode :local)
           hits [{:file "other" :rationale "judge offline" :semantic/judge-failure true}
                 {:file "a.clj" :line 35 :rationale "use the configured value"}]
           error (policy/violation->error {:rule {:rule/id :std/named-constants}
                                           :violation {:type :semantic :message "rule" :violations hits}})
           result {:status :failed :phase/status :failed
                   :phase/gate-failures [{:gate :policy-verify :errors [error]}]}
           ctx (record start :verify result)
           render #(agent/implementer-task->text (:task (implement/build-implement-task %)))
           text (render ctx)
           control (render (dissoc ctx :execution/opts))]
       (is (= result (get-in ctx [:execution/phase-results :verify])))
       (is (str/includes? (:message error) "judge offline"))
       (doseq [prompt [text control]]
         (is (str/includes? prompt "use the configured value"))
         (is (not (str/includes? prompt "judge offline"))))
       (is (str/includes? text "reported=1 unassessed=1 std/named-constants#F1@35"))
       (is (not (str/includes? control "Recent evidence only")))))))
