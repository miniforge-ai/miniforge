;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.job-service.interface.signed
  "Class 1. Internal EDN composition for a protected job service."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.job-service.injected :as injected]
            [ai.miniforge.job-service.interface :as jobs]
            [ai.miniforge.job-service.refusal :as refusal]
            [ai.miniforge.job-service.signed-job :as signed]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} service
  "Install inside a qualified controller using a dedicated protected job store.
   Never share that store with an unsigned service. Supply the normal service
   ports with :write-fence! and a controller-only runner. The identity controller
   must independently resolve the winning request by ID and digest, pin its
   inputs and resources and use :job/intent as :workflow/intent.
   :authorize-job? receives stage, expected claims with :job/intent and the
   stored job attempt. Require true for admission, replay, queue and claim.
   The runner still needs native ownership, signed start or continuation,
   live grants and capsule enforcement before dispatch. A job attempt counter
   never grants workflow authority. The optional :execution-log receives
   :admit with the reserved UUID after a confirmed creation loses admission
   or write acknowledgement. Reconcile against the protected store even
   if a crash prevented logging. Never reissue an unsigned reservation."
  [ports controller]
  (if (and (fn? (:write-fence! ports)) (fn? (:authorize-job? controller)))
    (anomaly/let-ok [svc (jobs/service ports)]
      (assoc svc ::signed/check! (partial signed/check! controller (:store svc))
             ::claimed (partial signed/claimed controller (:store svc))))
    (refusal/refusal :invalid-input :anomalies.job-service/invalid-ports {})))

(defn ^{:stratum 0} claimed-job
  "After a successful claim, match the original launch against the running job
   and its signed admission under the deployment fence. Require :dispatch
   approval. Return the pinned first-start subject or nil. Never use this to
   authorize a restart. Keep this service and its results in the controller."
  [svc launch]
  (when-let [read! (::claimed svc)]
    (let [answer (injected/called :workflow-identity read! launch)]
      (when (:workflow/identity-digest answer) answer))))

(comment ::signed-jobs)
