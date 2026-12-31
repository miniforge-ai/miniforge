;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase.repair-observation-test
  (:require [ai.miniforge.phase.interface.gate :as gate]
            [ai.miniforge.phase.repair-observation :as observation]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} assessment-availability-is-separate-from-denial
  (let [unavailable {:semantic/judge-failure true}
        mixed {:code :std/rule :location {:matches [unavailable {:file "a" :line 3}]}}
        failure {:gate :policy-verify :errors [unavailable mixed]}
        phase {:phase/status :failed :phase/gate-failures [failure]}
        row (observation/observation (random-uuid) 1 :verify phase ["a"])]
    (is (gate/gate-failed? phase))
    (is (nil? (gate/unfinished-reason phase)))
    (is (= [{:gate :policy-verify
             :errors [{:code :std/rule :location {:path "a" :matches [{:file "a" :line 3}]}}]}]
           (gate/code-failures [failure])))
    (is (= [:denied 1 2 ["std/rule#F1@3"]]
           ((juxt :outcome :reported :unassessed :rules) row)))))

(deftest ^{:stratum 0} skipped-work-is-not-a-completed-repair
  (let [phase {:status :completed :result {:output {:skipped true}}}]
    (is (= :skipped (:outcome (observation/observation (random-uuid) 1 :implement phase []))))))

(deftest ^{:stratum 0} mechanical-sites-and-mixed-checks
  (let [snapshot (fn [path hit]
                   (let [location {:path path :matches [{:check/unfinished "stopped"} hit]}
                         failure {:errors [{:code :std/example :location location}]}]
                     (observation/observation (random-uuid) 1 :verify
                                              {:phase/gate-failures [failure]} ["a" "b"])))
        row (snapshot "b" {:line 3})]
    (is (observation/valid? row))
    (is (= [1 1 ["std/example#F2@3"]] ((juxt :reported :unassessed :rules) row)))
    (is (= ["std/example#F1@3"] (:rules (snapshot "b" {:file "a" :line 3}))))
    (is (= ["std/example@3"] (:rules (snapshot "a" {:file "outside" :line 3}))))))

(deftest ^{:stratum 0} malformed-replay-is-unavailable
  (doseq [row [nil 1 [] '(:position 1 :attempt) "invalid"]]
    (is (false? (observation/valid? row)))))

(deftest ^{:stratum 0} grouped-unavailable-sites-never-become-repair-instructions
  (let [timeout {:check/unfinished true :file "timeout"}
        failed {:semantic/judge-failure true :file "failed"}
        assessed {:file "a" :line 3}
        project (fn [error] (gate/code-failures [{:gate :lint :errors [error]}]))
        raw {:message "timeout and failed" :location {:path "timeout" :matches [timeout failed]}}
        mixed (update-in raw [:location :matches] conj assessed)
        clean {:location {:path "a" :matches [assessed]}}]
    (is (empty? (project raw)))
    (is (= [{:gate :lint :errors [clean]}] (project mixed)))
    (is (= [{:gate :lint :errors [(assoc clean :message "a:3")]}]
           (project (assoc mixed :repair/message "a:3"))))
    (is (= [timeout failed assessed] (get-in mixed [:location :matches])))))

(deftest ^{:stratum 0} failed-or-retrying-turns-override-skip-markers
  (let [outcome #(-> (observation/observation (random-uuid) 1 :implement
                                              (assoc % :skipped-reason :already-implemented) [])
                     :outcome)]
    (is (= :failed (outcome {:status :failed})))
    (is (= :failed (outcome {:status :completed :phase/status :failed})))
    (is (= :retrying (outcome {:status :retrying})))
    (is (= :denied (outcome {:status :failed :phase/gate-failures [{:gate :lint}]})))))
