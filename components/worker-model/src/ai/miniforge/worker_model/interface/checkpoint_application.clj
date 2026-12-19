;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.worker-model.interface.checkpoint-application
  "API surface class 1. Independent application approval of portable checkpoint material."
  (:require [ai.miniforge.agent-environment.interface :as env]
            [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.caller-identity.interface :as caller]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.tenancy.interface :as tenancy]
            [ai.miniforge.worker-model.binding :as binding]
            [ai.miniforge.worker-model.checkpoint :as checkpoint]
            [ai.miniforge.worker-model.checkpoint.application-material :as material]
            [ai.miniforge.worker-model.checkpoint.application-proof :as proof]
            [ai.miniforge.worker-model.checkpoint.application-store :as app]
            [ai.miniforge.worker-model.control-ledger :as control]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Options
  [:map {:closed true}
   [:acting tenancy/ActingContext]
   [:policy-revision caller/PolicyRevision]
   [:artifact-target :any]
   [:authorize! fn?]
   [:authorize-checkpoint! fn?]
   [:source-owned? fn?]
   [:read-checkpoint! fn?]
   [:assert! fn?]])

(defn- ^{:stratum 0} permitted? [options candidate]
  (and (m/validate checkpoint/Checkpoint candidate)
       (= (get-in options [:acting :acting/tenant-id])
          (get-in candidate [:checkpoint/source :worker/tenant-id]))
       (= (get-in candidate [:checkpoint/source :worker/run-id])
          (get-in candidate [:checkpoint/workflow :workflow/id]))))

(defn- ^{:stratum 0} refused []
  (binding/refused :unauthorized :anomalies.worker-model/checkpoint-application-conflict))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} ports [ledger {:keys [policy-revision] :as options}]
  (let [read! (fn [candidate]
                (if (permitted? options candidate)
                  (anomaly/let-ok [_ (material/authorize-checkpoint! options candidate)
                                   receipt (app/read! ledger policy-revision candidate)
                                   _ (material/authorize-checkpoint! options candidate)]
                    receipt)
                  (refused)))]
    {:decide! (fn [candidate]
                (if (permitted? options candidate)
                  (anomaly/let-ok [_ (material/authorize-checkpoint! options candidate)
                                   receipt (app/decide! ledger options candidate)
                                   _ (material/authorize-checkpoint! options candidate)]
                    receipt)
                  (refused)))
     :read-checkpoint-proof! (fn [candidate]
                               (anomaly/let-ok [receipt (read! candidate)] (proof/checkpoint-proof receipt)))
     :read-artifact-acceptance! (fn [candidate artifact-binding]
                                  (anomaly/let-ok [receipt (read! candidate)] (proof/artifact-proof receipt artifact-binding)))}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} open!
  "Open on the pinned hosted authority with a trusted application context.
   :authorize-checkpoint! (acting, candidate -> current policy revision, nil
   or anomaly) confirms application acceptance authority before evaluation,
   before publication and when reading proof.
   :read-checkpoint! independently inspects the committed workflow reference.
   :source-owned? confirms exact source binding, artifact ID and digest from
   trusted provenance. :authorize! resolves the current artifact read permit
   under the supplied policy revision (same binding as accepted-artifact reads).
   :assert! is an independent read-only application assertion on the checked
   checkpoint and full immutable artifact records, returning a decision and
   evidence hash. It must be safe to repeat after an interrupted publication.
   :decide! durably retains approval or rejection. The proof readers resolve
   retained checkpoint approval and per-artifact acceptance independently of
   worker output. The internal inspection port is not an artifact release."
  [environment options]
  (if (and (m/validate env/Controller environment) (m/validate Options options))
    (if-let [owner (env/model-authority-store environment)]
      (anomaly/let-ok [ledger (grant/with-model-store! owner (fn [_] (control/open owner)))]
        (ports ledger options))
      (binding/refused :unavailable :anomalies.worker-model/authority-unavailable))
    (binding/refused :invalid-input :anomalies.worker-model/invalid-request)))

(comment (open! nil nil))
