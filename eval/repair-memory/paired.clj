;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns paired
  (:require [clojure.edn]
            [ai.miniforge.agent.implementer.prompt :as prompt]
            [ai.miniforge.agent.implementer.repair-history :as history]
            [ai.miniforge.phase-software-factory.implement :as implement]
            [ai.miniforge.policy-pack.detection :as policy]
            [ai.miniforge.workflow.checkpoint-store :as store]
            [ai.miniforge.workflow.checkpoint-test-support :as support]
            [ai.miniforge.workflow.context :as context]
            [ai.miniforge.workflow.execution-lifecycle :as lifecycle]
            [clojure.string :as str]
            [clojure.test :refer [deftest is run-tests]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} workflow {:workflow/id :factory :workflow/version "1"
                             :workflow/pipeline [{:phase :implement} {:phase :verify}]})

(defn ^{:stratum 0} denial [rule hits]
  (let [error (policy/violation->error
               {:rule {:rule/id rule}
                :violation {:type :semantic :message "policy" :violations hits}})]
    {:phase/gate-failures [{:gate :policy-verify :errors [error]}]
     :status :failed :phase/status :failed}))

(defn ^{:stratum 0} record [ctx phase result]
  (lifecycle/process-phase-result ctx phase result (fn [metrics _] metrics)))

(defn ^{:stratum 0} prompts [ctx outage]
  (let [task (:task (implement/build-implement-task ctx))
        neutral (dissoc task :task/repair-history)
        history (:task/repair-history task)
        labels (->> history butlast (mapcat :rules) distinct (take-last 2))
        system (prompt/build-effective-system-prompt task)
        base (prompt/build-user-prompt (prompt/task->text neutral) neutral)
        minimal (str base (when (seq labels) (str "\nPrior reports: " (str/join " " labels))))
        temporal (prompt/build-user-prompt (prompt/task->text task) task)]
    (is (every? #(history/fits? system % "codellama-34b") [base minimal temporal]))
    (is (not (str/includes? temporal "private outage detail")))
    (is (= outage (get-in ctx [:execution/phase-results :verify])))
    {:current base :minimal minimal :temporal temporal}))

(defn ^{:stratum 0} check-repair [root arm text]
  (let [file (str root "/disposable.edn")
        repaired (if (str/includes? text "std/named-constants")
                   {:constants {:limit 8} :default :limit}
                   {:default 8})]
    (spit file (pr-str repaired))
    (let [{:keys [constants default]} (clojure.edn/read-string (slurp file))
          behavior (= 8 (get constants default default))
          lint (keyword? default)]
      (prn :repair arm {:behavior behavior :named-constant lint})
      (is behavior)
      (is (= (not= :current arm) lint)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} sample [root {:keys [rule line file repair? paths]
                                  :or {rule :std/named-constants line 58 file "a.clj" repair? true}}]
  (let [opts {:checkpoint/root root :repair-memory/read? (constantly true)}
        start (assoc (context/create-context workflow {:description "Repair the function." :files-in-scope paths} opts)
                     :execution/worktree-path root :execution/mode :local)
        old (denial rule [{:file file :line line}])
        outage (denial :std/named-constants
                       (vec (repeat 8 {:file "a.clj" :semantic/judge-failure :call-failed
                                       :rationale "private outage detail"})))
        before (cond-> (record start :verify old)
                 repair? (record :implement {:status :completed})
                 true (record :verify outage))
        _ (store/persist-execution-state! before)
        saved (store/load-checkpoint-data (:execution/id start) opts)
        snapshot (:machine-snapshot saved)
        restored (context/restore-context workflow {} (assoc snapshot :execution/id (random-uuid))
                                          (:phase-results saved) opts)
        live (prompts before outage)
        recovered (prompts restored outage)]
    (is (= (:execution/fsm-state before) (:execution/fsm-state restored)))
    (is (= (:execution/acting before) (:execution/acting restored)))
    (is (= (:execution/repair-memory before) (:execution/repair-memory restored)))
    (is (= (get-in before [:execution/phase-results :verify])
           (get-in restored [:execution/phase-results :verify])))
    (is (str/includes? (:current live) (str file ":" line)) (str "live baseline " rule file line))
    (is (not (str/includes? (:current recovered) "Earlier gate denials")))
    (is (= (last (str/split (:temporal live) #"Recent evidence only"))
           (last (str/split (:temporal recovered) #"Recent evidence only"))))
    recovered))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} paired-recovery
  (support/call-with-temp-checkpoint-root
   (fn [root]
     (doseq [paths [nil ["a.clj" "b.clj"]]
             :let [reference (sample root {:paths paths})]]
       (prn :scope paths)
       (doseq [arm [:current :minimal :temporal]] (check-repair root arm (reference arm)))
       (doseq [[label variant] [[:rule {:rule :std/no-dead-code}]
                                [:intervening {:repair? false}]
                                [:line {:line 165}]
                                [:file {:file "b.clj"}]]]
         (let [other (sample root (assoc variant :paths paths))
               different (mapv #(not= (reference %) (other %)) [:current :minimal :temporal])]
           (prn label different)
           (is (= (cond
                    (and (= :file label) (nil? paths)) [false false false]
                    (= :intervening label) [false false true]
                    :else [false true true])
                  different))))
       (is (str/includes? (:temporal reference) "#2 implement completed"))
       (is (str/includes? (:temporal reference) "#3 verify denied unassessed=8"))
       (prn :added-chars (mapv #(- (count (reference %)) (count (:current reference)))
                               [:current :minimal :temporal]))))))

(let [{:keys [fail error]} (run-tests 'paired)]
  (when (pos? (+ fail error)) (System/exit 1)))
