;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.failure-classifier.terminal-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.failure-classifier.interface :as failure]
            [ai.miniforge.failure-classifier.taxonomy :as taxonomy]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} timeout [message]
  {:anomaly/type :timeout
   :error/message message})

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-attribution-cannot-replace-the-runtime-class
  (let [context (timeout "Claude 429")
        opts (failure/event-options context)
        invalid (anomaly/anomaly :invalid-input "invalid attribution" {})]
    (is (= :failure.class/timeout (:failure/class opts)))
    (is (= :anthropic (get-in opts [:failure/attribution :failure/vendor])))
    (is (= {:failure/class :failure.class/timeout}
           (failure/event-options (timeout {:message "Claude 429"}))))
    (with-redefs [taxonomy/make-dependency-attribution (constantly invalid)]
      (is (= {:failure/class :failure.class/timeout} (failure/event-options context))))))

(comment ::terminal-test)
