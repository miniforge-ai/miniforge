;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.effect-transaction.workflow-scope-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.effect-transaction.fixtures :as fixture]
            [ai.miniforge.effect-transaction.interface :as effect]
            [ai.miniforge.runtime-signing.interface :as signing]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} generic-commit-refused! [proposal]
  (let [dir (fixture/tmp-dir)
        current (fixture/merge-grant {:scope proposal})
        t (fixture/propose-merge! dir current proposal)
        id (:effect/id t)
        calls (atom 0)
        unexpected! (fn [& _] (fixture/count-success! calls))
        clock (constantly fixture/now)]
    (is (= :proposed (:effect/state t)))
    (is (anomaly/anomaly? (effect/commit! dir (assoc t :effect/proposal {}) :authority/unenforced
                                          fixture/no-usage fixture/now unexpected!)))
    (is (anomaly/anomaly? (effect/commit-current! dir id (constantly current) clock unexpected!)))
    (is (anomaly/anomaly? (effect/commit-current! dir id (:grant/id current) unexpected! clock unexpected!)))
    (is (anomaly/anomaly? (effect/commit-guarded! dir t clock unexpected! unexpected!)))
    (is (zero? @calls))
    (is (= t (effect/read-record dir id)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} even-one-durable-owner-field-reserves-workflow-admission
  (with-redefs [signing/runtime-custody (constantly (signing/memory-custody))]
    (generic-commit-refused! {:effect/action :merge :effect/target "example/pr/42" :effect/payload "revision-A"})
    (doseq [field [:workflow/id :workflow/identity-digest :workflow/attempt-id :authority/fence-generation]]
      (generic-commit-refused! (assoc fixture/merge-proposal field nil)))))

(comment ::durable-proposal-controls-routing)
