;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.agent.implementer-history-test
  (:require [ai.miniforge.agent.implementer :as impl]
            [ai.miniforge.agent.implementer.collect :as collect]
            [ai.miniforge.agent.implementer.prompt :as prompt]
            [ai.miniforge.agent.implementer.repair-history :as history]
            [ai.miniforge.agent.model :as model]
            [ai.miniforge.agent.specialized :as specialized]
            [ai.miniforge.agent.submission-recovery :as recovery]
            [ai.miniforge.llm.interface :as llm]
            [ai.miniforge.logging.interface :as log]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} rows
  [{:position 1 :phase :verify :outcome :denied :reported 1
    :unassessed 0 :rules ["std/earlier@58"]}])

(def ^{:stratum 0} large-text (apply str (repeat 300000 "x")))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} title-only-fallback
  (let [task {:task/title "KEEP"}
        rendered #(prompt/task->text (assoc task :task/repair-history %))]
    (is (= (str (history/section rows) (pr-str task)) (rendered rows)))
    (doseq [invalid [[{:untrusted large-text}] (vec (repeat 4 (first rows)))]]
      (is (= (pr-str task) (rendered invalid))))))

(deftest ^{:stratum 1} dispatch-and-telemetry-agree
  (doseq [[model-id addendum include?] [["codellama-34b" "small" true]
                                        ["codellama-34b" large-text false]
                                        [nil "small" false]]]
    (let [event (atom nil)
          input {:task/description "keep task" :task/repair-history rows
                 :task/gate-failures [{:gate :g :errors [{:message "CURRENT"}]}]
                 :task/behavior-addendum addendum}]
      (with-redefs [specialized/create-base-agent identity
                    model/resolve-llm-client-for-role (constantly :resolved)
                    llm/client-model (fn [client] (is (= :resolved client)) model-id)
                    log/info (fn [_ _ kind details]
                               (when (= kind :implementer/prompt-sections)
                                 (reset! event (:data details))))
                    impl/invoke-with-llm (fn [client text system & args]
                                           [client text system (last args)])]
        (let [invoke (:invoke-fn (impl/create-implementer {:logger :logger}))
              [client text system task] (invoke {} input)]
          (is (= :resolved client))
          (is (str/ends-with? system addendum))
          (is (str/includes? text "CURRENT"))
          (is (= include? (str/includes? text "std/earlier@58")))
          (is (= include? (contains? task :task/repair-history)))
          (is (= {:prompt-chars (count text)
                  :sections (cond-> [:task/gate-failures] include? (conj :task/repair-history))}
                 @event)))))))

(deftest ^{:stratum 1} recheck-submission-turn
  (let [input {:task/description "keep task" :task/repair-history rows}
        system (prompt/build-effective-system-prompt input)
        model-id "codellama-34b"]
    (is (history/fits? system (prompt/build-user-prompt (prompt/task->text input) input) model-id))
    (doseq [[prior include?] [["short" true] [large-text false]]]
      (let [sent (atom nil)]
        (with-redefs [llm/client-model (constantly model-id)
                      recovery/run-recovery-session #(do (reset! sent %) {})
                      collect/session-stop (constantly :stopped)
                      log/info (constantly nil)]
          (#'impl/recover-implementer-submission
           {:llm-client :resolved :input input :effective-system-prompt system
            :normalized {:content prior}}))
        (is (= system (:effective-system @sent)))
        (is (str/includes? (:retry-prompt @sent) prior))
        (is (str/includes? (:retry-prompt @sent) "keep task"))
        (is (= include? (str/includes? (:retry-prompt @sent) "std/earlier@58")))))))
