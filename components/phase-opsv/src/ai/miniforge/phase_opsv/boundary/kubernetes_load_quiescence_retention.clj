;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.boundary.kubernetes-load-quiescence-retention
  "API surface class 1: protected native observation retention, not recovery authorization."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.phase-opsv.boundary.kubernetes-load-recovery-observation :as observation]
            [ai.miniforge.phase-opsv.boundary.native-report-publication :as publication]
            [ai.miniforge.phase-opsv.boundary.retained-recovery-plan :as retained]
            [ai.miniforge.phase-opsv.boundary.verification-reporting :as reporting]
            [ai.miniforge.phase-opsv.exception-policy :as exceptions]
            [ai.miniforge.phase-opsv.kubernetes-load-absence-schema :as schema]
            [ai.miniforge.phase-opsv.kubernetes-load-quiescence-material :as material]
            [ai.miniforge.phase-opsv.messages :as msg]
            [malli.core :as m]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} valid-arguments? (m/validator schema/Arguments))

(defn- ^{:stratum 0} refused [category]
  (anomaly/anomaly category (msg/ts :load/quiescence-retention-refused) {}))

(defn- ^{:stratum 0} observe-and-publish! [ctx input admitted]
  (let [observed (observation/observe! ctx input (:recovery/plan admitted))
        report (material/report input admitted observed)]
    (publication/publish! ctx material/material report)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} retain! [ctx input]
  (try+
    (anomaly/let-ok [_bounded (reporting/admit input)]
      (if-not (valid-arguments? [ctx input])
        (refused :invalid-input)
        (anomaly/let-ok [admitted (retained/read! ctx (:recovery/input input) (:recovery/artifact-ref input))]
          (observe-and-publish! ctx input admitted))))
    (catch InterruptedException interrupted
      (.interrupt (Thread/currentThread))
      (throw interrupted))
    (catch exceptions/nonfatal? _ (refused :unavailable))))

(comment ::retain-read-failures-as-unresolved-observations-without-inventing-a-termination-claim)
