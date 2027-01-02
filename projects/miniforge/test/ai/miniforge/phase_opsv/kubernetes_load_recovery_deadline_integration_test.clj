;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-load-recovery-deadline-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.phase-opsv.boundary.bounded-io :as io]
            [ai.miniforge.phase-opsv.boundary.kubernetes-load-target :as target]
            [ai.miniforge.phase-opsv.kubernetes-forward-execution-fixtures :as forward]
            [ai.miniforge.phase-opsv.kubernetes-load-recovery-execution-fixtures :as fixtures]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} expire-after-roots! [operation fixture]
  (let [expired (atom nil)
        remaining io/remaining-ms
        confirm! target/confirm!
        expire! (fn [settings until roots]
                  (let [result (confirm! settings until roots)]
                    (reset! expired until)
                    result))
        [result calls issued] (with-redefs [target/confirm! expire!
                                            io/remaining-ms #(if (= % @expired) 0 (remaining %))]
                                (fixtures/execute operation fixture))]
    (is (some? @expired))
    (is (anomaly/anomaly? result))
    (is (= [:get :get] (mapv :method calls)))
    (is (empty? issued))
    (is (empty? (forward/dispositions fixture)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} owned-pod-read-cannot-renew-an-expired-root-deadline
  (doseq [operation [:stop-load :cleanup-load]]
    (fixtures/with-input operation (partial expire-after-roots! operation))))

(comment (clojure.test/run-tests 'ai.miniforge.phase-opsv.kubernetes-load-recovery-deadline-integration-test))
