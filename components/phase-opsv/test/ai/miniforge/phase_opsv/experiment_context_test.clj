;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.experiment-context-test
  (:require [ai.miniforge.phase-opsv.interface :as phase]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} timeout-ms 5000)

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-publication-is-ordered-against-start-not-response
  (let [{:keys [current-context update-context!]} (phase/create-experiment-context :initial)
        entered (promise)
        publishing (promise)
        pending (promise)
        order (atom [])
        send! (fn [observed]
                (deliver entered observed)
                (is (true? (deref publishing timeout-ms false)))
                (swap! order conj :submitted)
                pending)
        writer (future
                 (when (= :initial (deref entered timeout-ms ::timeout))
                   (deliver publishing true)
                   (update-context! (constantly :changed))
                   (swap! order conj :published)))]
    (try
      (is (identical? pending (current-context send!)))
      (is (= [:submitted :published] (deref writer timeout-ms ::timeout)))
      (is (not (realized? pending)))
      (is (= :changed (current-context) (current-context identity)))
      (finally
        (deliver entered ::closed)
        (future-cancel writer)))))

(comment (clojure.test/run-tests 'ai.miniforge.phase-opsv.experiment-context-test))
