;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.agent-environment.lifecycle.cancellation
  "Fence one retained lease before stopping its provider work."
  (:require
   [ai.miniforge.agent-environment.admission :as admission]
   [ai.miniforge.agent-environment.controller :as controller]
   [ai.miniforge.agent-environment.interface.protocol :as protocol]
   [ai.miniforge.agent-environment.lifecycle.grant-check :as grant-check]
   [ai.miniforge.agent-environment.lifecycle.support :as support]
   [ai.miniforge.agent-environment.receipt :as receipt]
   [ai.miniforge.anomaly.interface :as anomaly]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} key-steps! [c entry revoked?]
  (when (and revoked? (admission/key-asked? (:entry/request entry)))
    (let [outcome (if (grant-check/withdrawn? c entry) :outcome/applied :outcome/uncertain)]
      [(receipt/step :step/namespace-key-withdrawn outcome)])))

(defn- ^{:stratum 0} provider-stop! [c target revoked?]
  (let [cancel (partial protocol/cancel! (support/provider c))]
    (if revoked? (support/uninterruptible #(support/answered cancel target)) (cancel target))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} stop-provider-work! [c lease entry revoked?]
  (let [key-steps (key-steps! c entry revoked?)
        response (provider-stop! c (controller/target entry) revoked?)
        reported (support/reported-steps response :cancel/steps)
        stop-steps (support/stop-steps c lease (support/cancel-stops entry) (support/unseen-ids entry) reported)
        steps (into (vec key-steps) stop-steps)]
    {:call/value {:call/outcome (receipt/steps-outcome steps)} :call/steps steps}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} stop!
  "Record the cancellation of this exact lease before trying the provider.
   After a confirmed revocation, try key withdrawal and process stop separately."
  [c lease revoked?]
  (let [now (support/now c)
        operation (if revoked? :environment/enforce-revocation :environment/cancel)]
    (anomaly/let-ok [changed (controller/settle! c lease (partial support/cancelled lease now))
                     _ (support/lost-lease changed lease operation now)]
      (stop-provider-work! c lease (:ledger/after changed) revoked?))))

(comment (stop! nil nil false))
