;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.suite-test
  "What the suite does with an adapter around a need's checks."
  (:require
   [ai.miniforge.hosting-target.suite :as sut]
   [babashka.fs :as fs]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} steps-of
  "The steps that a need takes whose checks are `checks`, a function, on an
   adapter that can be closed, and the statuses it ends in."
  [checks]
  (fs/with-temp-dir [directory {}]
    (let [steps (atom [])
          step! (fn [step] (swap! steps conj step))
          adapter {:adapter/name `any/adapter
                   :adapter/open (fn [_settings _directory] (step! :opened) {:close! #(step! :closed)})}
          need {:need/id :any :need/checks [:check/one] :need/run (fn [_adapter] (step! :checked) (checks))}
          results (doall (sut/results {:any adapter} directory need))]
      [@steps (map :criterion/status results)])))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} an-adapter-is-closed-after-its-checks-test
  (doseq [[given checks status] [["checks that pass" (constantly [{:check/id :check/one :check/outcome :check/passed}]) :status/pass]
                                 ["a fixture that throws" #(throw (ex-info "broken" {})) :status/fail]
                                 ["a fixture that fails an assertion" #(throw (AssertionError. "broken")) :status/fail]]]
    (testing (str "given " given " → the adapter is closed after them")
      (is (= [[:opened :checked :closed] [status]] (steps-of checks))))))
