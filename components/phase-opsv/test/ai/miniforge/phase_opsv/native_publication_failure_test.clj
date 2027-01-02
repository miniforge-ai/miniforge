;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.native-publication-failure-test
  (:require [ai.miniforge.artifact.interface :as artifact]
            [ai.miniforge.evidence-bundle.interface :as evidence]
            [ai.miniforge.phase-opsv.boundary.effect-disposition-event :as event]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-audit-publication :as audit]
            [ai.miniforge.phase-opsv.boundary.native-report-publication :as native]
            [ai.miniforge.phase-opsv.event-delivery :as delivery]
            [ai.miniforge.phase-opsv.kubernetes-load-quiescence-material :as quiescence]
            [clojure.test :refer [deftest is testing]]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} acknowledge [workflow-id _store bundle-id refs]
  {:evidence-bundle/id bundle-id
   :evidence-bundle/workflow-id workflow-id
   :opsv.assembly/status :assembling
   :opsv/artifact-refs (set (:opsv/artifact-refs refs))})

(defn- ^{:stratum 0} publish! [path ctx record]
  (case path
    :audit (audit/publish! ctx record {})
    :report (native/publish! ctx quiescence/material record)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} exercise [path stage failure]
  (let [ctx {:execution/id (random-uuid) :execution/input {:opsv/evidence-bundle-id (random-uuid)}}
        record {:effect/id (random-uuid)}
        draft {:event/id (random-uuid)}
        fail! (fn [& _] (throw failure))]
    (with-redefs [artifact/publish! (if (= stage :publish) fail! (fn [_ value] value))
                  evidence/accumulate-opsv-evidence! (if (= stage :acknowledge) fail!
                                                         (partial acknowledge (:execution/id ctx)))
                  event/draft (constantly draft)
                  delivery/emit! (if (= stage :deliver) fail! (constantly nil))]
      (try+
        [(publish! path ctx record) false record draft]
        (catch Object _ [(:throwable &throw-context) (Thread/interrupted)])
        (finally (Thread/interrupted))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} native-retention-and-delivery-preserve-critical-causes
  (doseq [[path stage] [[:audit :publish] [:audit :acknowledge] [:audit :deliver]
                        [:report :publish] [:report :acknowledge]]]
    (testing (str path stage)
      (let [fatal (Error.)
            interrupted (InterruptedException.)
            wrapped (ex-info "nested" {} (java.io.IOException. fatal))
            [result _ record draft] (exercise path stage (java.io.IOException.))]
        (is (= [fatal false] (exercise path stage wrapped)))
        (is (= [interrupted true] (exercise path stage (java.util.concurrent.ExecutionException. interrupted))))
        (is (= :unavailable (:anomaly/type result)))
        (when (= path :audit)
          (is (= record (get-in result [:anomaly/data :effect/transaction])))
          (is (= (when (= stage :deliver) draft) (get-in result [:anomaly/data :opsv/disposition-event]))))))))
