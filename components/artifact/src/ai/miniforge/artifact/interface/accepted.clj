;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.artifact.interface.accepted
  "API surface class 1. Read access to independently accepted retained artifacts."
  (:require [ai.miniforge.artifact.accepted :as accepted]
            [ai.miniforge.artifact.accepted-binding :as binding]
            [ai.miniforge.artifact.candidate :as candidate]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} read!
  "Read accepted content for an authenticated reader. The trusted host supplies
   :authorize! (request -> permit with unchanged :access/request, current
   :access/allowed-labels, :access/at Instant and :access/policy-revision).
   Authorization is checked again after the acceptance lookup.
   :read-acceptance! (binding -> :acceptance/binding and :acceptance/proof)
   independently confirms durable approval history and prior candidate publication.
   The binding names artifact ID, tenant/run scope, whole retained-record digest
   and policy revision. The proof uses the existing private acceptance fields.
   Either port returning nil or an anomaly refuses release. Returns the artifact,
   proof and candidate-record digest, or an anomaly."
  [target ports request]
  (if (and (m/validate binding/Ports ports)
           (m/validate binding/Request request)
           (binding/same-tenant? request))
    (accepted/read! target ports request)
    (candidate/denied nil)))
