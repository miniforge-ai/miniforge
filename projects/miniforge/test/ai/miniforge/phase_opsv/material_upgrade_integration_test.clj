;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.material-upgrade-integration-test
  (:require [ai.miniforge.artifact.interface :as artifact]
            [ai.miniforge.evidence-bundle.interface :as evidence]
            [ai.miniforge.phase-opsv.artifact-model :as model]
            [ai.miniforge.phase-opsv.artifact-test-support :as fixture]
            [ai.miniforge.phase-opsv.finalization-boundary :as finalization]
            [ai.miniforge.phase-opsv.test-support :as support]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} previous-writer
  {:experiment-pack :manifest :policy :manifest :metric-snapshot :telemetry
   :verification-measurements :telemetry :verification :review})

(defn- ^{:stratum 0} write-as [types record ctx output [kind type key]]
  (record ctx output [kind (get types kind type) key]))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} finish [types ctx directory]
  (let [completed (with-redefs [model/record (partial write-as types model/record)]
                    (reduce fixture/step ctx support/handlers))
        output (support/phase-output completed :opsv/actuate)]
    (doseq [[kind expected] types]
      (let [id (get-in output [:opsv/phase-artifact-ids kind])]
        (is (= expected (:artifact/type (artifact/read-published directory id))))))
    (finalization/finalize! (fixture/configured completed) output)))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} retained-generic-records-can-finish-after-upgrade-test
  (doseq [types [previous-writer (select-keys previous-writer [:experiment-pack :metric-snapshot])]]
    (let [result (fixture/with-context (partial finish types))]
      (is (:valid? (evidence/validate-published-bundle (:opsv/evidence-bundle result)))))))

(deftest ^{:stratum 2} a-valid-tag-for-another-kind-cannot-finalize-test
  (doseq [types [{:policy :telemetry} {:verification :opsv-metric-snapshot}]]
    (let [result (fixture/with-context (partial finish types))]
      (is (= :unavailable-material (get-in result [:anomaly/data :opsv/finalization-reason])))
      (is (nil? (:opsv/evidence-bundle result))))))

(comment (clojure.test/run-tests 'ai.miniforge.phase-opsv.material-upgrade-integration-test))
