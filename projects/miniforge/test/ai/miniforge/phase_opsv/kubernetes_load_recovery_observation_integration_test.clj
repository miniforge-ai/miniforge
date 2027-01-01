;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.kubernetes-load-recovery-observation-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.phase-opsv.boundary.bounded-io :as io]
            [ai.miniforge.phase-opsv.boundary.http-transport :as http]
            [ai.miniforge.phase-opsv.boundary.kubernetes-load-recovery-observation :as observation]
            [ai.miniforge.phase-opsv.kubernetes-capture-test-support :as wire]
            [ai.miniforge.phase-opsv.kubernetes-inventory-fixtures :as inventory]
            [ai.miniforge.phase-opsv.kubernetes-verification-fixtures :as native]
            [ai.miniforge.phase-opsv.kubernetes-load-absence-fixtures :as fixtures]
            [ai.miniforge.phase-opsv.recovery-plan-retention-fixtures :as retained]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} observe [{:keys [ctx request] :as fixture} respond!]
  (let [calls (atom [])
        plan (:recovery/plan (retained/read-plan fixture))]
    (with-redefs [http/start! (partial respond! calls) http/response-fields identity]
      [(observation/observe! ctx request plan) @calls])))

(defn- ^{:stratum 0} routes [{:keys [native pod] :as fixture}]
  (assoc (:routes native) (fixtures/pod-path fixture) pod))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check-observation [{:keys [pod] :as fixture}]
  (let [deadline io/deadline
        observed (atom [])
        trace! (fn [ms] (let [due (deadline ms)] (swap! observed conj due) due))
        [result calls] (with-redefs [io/deadline trace!]
                         (observe fixture (partial wire/reply! (routes fixture))))]
    (is (= pod (:load/pod result)))
    (is (= [native/cluster-path inventory/namespace-path (fixtures/pod-path fixture)
            native/cluster-path inventory/namespace-path] (mapv wire/path calls)))
    (is (every? #(= :get (:method %)) calls))
    (is (= 1 (count @observed)))))

(defn- ^{:stratum 1} check-changed-root [path fixture]
  (let [original (routes fixture)
        changed (assoc-in original [path "metadata" "uid"] "replaced-root")
        reply! (fn [calls options]
                 (wire/reply! (if (< (count @calls) 3) original changed) calls options))
        [result calls] (observe fixture reply!)]
    (is (= (fixtures/pod-path fixture) (wire/path (nth calls 2))))
    (is (anomaly/anomaly? result))
    (is (not (contains? result :load/pod)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} one-deadline-covers-roots-and-the-actual-pod
  (fixtures/with-created check-observation))

(deftest ^{:stratum 2} a-matching-pod-cannot-survive-a-replaced-root
  (doseq [path [native/cluster-path inventory/namespace-path]]
    (fixtures/with-created (partial check-changed-root path))))

(comment (clojure.test/run-tests 'ai.miniforge.phase-opsv.kubernetes-load-recovery-observation-integration-test))
