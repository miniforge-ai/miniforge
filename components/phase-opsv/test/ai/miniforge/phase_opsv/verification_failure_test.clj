;; Title: Miniforge.ai
;; Copyright 2025-2027 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.phase-opsv.verification-failure-test
  (:require [ai.miniforge.phase-opsv.boundary.kubernetes-effect-audit :as audit]
            [ai.miniforge.phase-opsv.boundary.kubernetes-effect-audit-publication :as publication]
            [ai.miniforge.phase-opsv.boundary.kubernetes-environment-verification :as environment]
            [ai.miniforge.phase-opsv.boundary.kubernetes-load-absence :as absence]
            [ai.miniforge.phase-opsv.boundary.kubernetes-load-ownership :as ownership]
            [ai.miniforge.phase-opsv.boundary.kubernetes-load-quiescence-retention :as retention]
            [ai.miniforge.phase-opsv.boundary.retained-apply-verification :as apply-proof]
            [ai.miniforge.phase-opsv.boundary.retained-preparation :as preparation]
            [ai.miniforge.phase-opsv.boundary.retained-recovery-plan :as recovery]
            [ai.miniforge.phase-opsv.boundary.verification-adapter :as adapter]
            [ai.miniforge.phase-opsv.boundary.verification-reporting :as reporting]
            [ai.miniforge.phase-opsv.kubernetes-effect-audit :as model]
            [ai.miniforge.phase-opsv.runtime-context :as context]
            [ai.miniforge.phase-opsv.verification-drift :as drift]
            [clojure.test :refer [deftest is testing]]
            [slingshot.slingshot :refer [try+ throw+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} report! []
  (let [result (drift/record! {} {:anomaly/data {:opsv/environment-drift {:signal :changed}}})]
    (get-in result [:anomaly/data :opsv/drift-publication-failure])))

(defn- ^{:stratum 0} observe! [read! failure]
  (let [fail (fn [& _] (throw+ failure))]
    (with-redefs [reporting/admit fail context/stream fail model/material fail]
      (try+
        (read!)
        (catch Object _ (:throwable &throw-context))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} critical-causes-remain-visible-through-data-and-io
  (doseq [[label read!] [[:adapter #(adapter/invoke reporting/admit nil nil)]
                         [:preparation #(preparation/read! {} {} nil)]
                         [:recovery #(recovery/read! {} {} nil)]
                         [:apply #(apply-proof/read! {} {})]
                         [:audit #(audit/record! {} nil nil {})]
                         [:publication #(publication/publish! {} {} {})]
                         [:absence #(:load/diagnostic (absence/observe! {} {}))]
                         [:ownership #(ownership/read! {} {})]
                         [:retention #(retention/retain! {} {})]
                         [:environment #(environment/verify! {:refusal-key :verification/failed} {} {})]
                         [:drift report!]]]
    (testing (name label)
      (let [fatal (Error.)
            interrupt (InterruptedException.)]
        (is (identical? fatal (observe! read! (ex-info "retained" {} (java.io.IOException. fatal)))))
        (try+
          (let [result (observe! read! (java.util.concurrent.ExecutionException. interrupt))
                restored? (Thread/interrupted)]
            (is (identical? interrupt result))
            (is restored?))
          (finally (Thread/interrupted)))
        (is (= :unavailable (:anomaly/type (observe! read! (java.io.IOException.)))))
        (is (= :unavailable (:anomaly/type (observe! read! {:failure :ordinary}))))))))
