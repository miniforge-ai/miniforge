;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.full-stop-host-fixtures
  (:require [ai.miniforge.control-plane.full-stop-fixtures :as fixture]
            [ai.miniforge.runtime-signing.interface :as signing]
            [ai.miniforge.workflow-identity.interface :as identity]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} verifier [issuer]
  {:issuer issuer :custody (signing/memory-custody)})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} setup []
  (let [controller (verifier "workflow")
        approver (verifier "approval")
        {:keys [subject] :as registered} (fixture/signed-run controller :k8s)
        owner (select-keys subject [:workflow/id :workflow/identity-digest])
        {:keys [action session access decision]} (fixture/scenario owner)
        id (:action/id action)
        receipt (identity/bind-record approver owner :control/full-stop (str id) decision)
        host {:identity-verifier controller :approval-verifier approver
              :clock (constantly fixture/now) :authenticate! (constantly session)
              :read-run! {(:workflow/id owner) registered}
              :read-approval! {id receipt}
              :current-access! (fn [target requester]
                                 (when (= [target requester] [owner (:requester session)]) access))}]
    {:host host :owner owner :action action :session session :access access :receipt receipt}))

(comment (setup))
