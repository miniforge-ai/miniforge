;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.job-runner-environment.checkpoint-launch
  "Provision and restore one reserved successor before native worker launch."
  (:require [ai.miniforge.agent-environment.interface :as env]
            [ai.miniforge.agent-worker.interface :as worker]
            [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.job-runner-environment.launch :as launch]
            [ai.miniforge.job-runner-environment.placement :as placement]
            [ai.miniforge.worker-model.interface.checkpoints :as checkpoints]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} attach! [authority handoff binding lease]
  (let [id (:placement/id handoff)]
    (if (= binding (:placement/binding handoff))
      true
      (anomaly/let-ok [record ((:record-placement-lease! authority) id lease binding)]
        (boolean (:ledger/revision record))))))

(defn- ^{:stratum 0} reserve! [{:keys [authority model-profile gateway-url]}
                               {:keys [acting request attempt config provision-grant spend-grant prompt]} predecessor]
  ((:reserve-successor! authority) predecessor acting request attempt config (:grant/id provision-grant) (:grant/id spend-grant)
                                   {:prompt prompt :profile model-profile :gateway-url gateway-url}))

(defn- ^{:stratum 0} prepare-launch! [{:keys [environment authority model-profile gateway-url]}
                                      {:keys [acting config prompt]} handoff binding lease ports restore!]
  (let [id (:placement/id handoff)
        candidate (get-in handoff [:placement/accepted-checkpoint :checkpoint/candidate])
        submission {:submission/binding binding :submission/config config :submission/prompt prompt}
        prepare! #(checkpoints/prepare-continuation! (assoc ports :environment environment) acting candidate submission)]
    (anomaly/let-ok [prepared (prepare!)
                     restored ((:restore-successor! authority) id binding prepared (partial restore! environment acting lease))
                     current (when (true? restored) (prepare!))]
      (when (and (true? restored) (= prepared current))
        (let [recorded ((:record-launch! authority) binding model-profile gateway-url)]
          (or (boolean (:ledger/revision recorded)) ((:reconcile-launch! authority) binding model-profile gateway-url)))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} start-in-lease! [{:keys [environment authority model-profile gateway-url] :as runtime}
                                      {:keys [acting spend-grant config attempt] :as plan} handoff lease ports restore!]
  (anomaly/let-ok [binding (worker/bind acting lease spend-grant config attempt)
                   live (env/active-lease environment acting lease)
                   attached (when (= lease (:environment/lease live)) (attach! authority handoff binding lease))
                   admitted (when (true? attached)
                              (if (:placement/restore-digest handoff)
                                (when (and (= binding (:placement/restore-binding handoff))
                                           (= (:placement/restore-checkpoint-digest handoff)
                                              (get-in handoff [:placement/accepted-checkpoint :checkpoint/acceptance :proof/candidate-hash])))
                                  (or ((:reconcile-launch! authority) binding model-profile gateway-url)
                                      (prepare-launch! runtime plan handoff binding lease ports restore!)))
                                (prepare-launch! runtime plan handoff binding lease ports restore!)))]
    (when (true? admitted)
      (launch/start-worker! runtime plan lease (:placement/id handoff) binding (volatile! nil)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} start!
  "Called under the hosted supervisor's run lock. Reconfirm the exact reserved
   successor plan, acquire/attach its lease, confirm the continuation gate,
   and acknowledge restoration before rechecking the gate and admitting a native launch. For a launch
   that already has durable restoration evidence, reconcile its exact launch
   and resume without restoring over the worker. The trusted restore! port
   (controller, acting, lease, prepared continuation -> true or anomaly) must
   verify the committed workflow and release each artifact through its accepted
   read boundary, then write only to trusted destinations. A retry before the
   restore marker is acknowledged must safely repeat the same restoration."
  [{:keys [environment model-profile] :as runtime}
   {:keys [acting provision-grant] :as plan}
   predecessor ports restore!]
  (when (placement/matches? plan model-profile (get-in plan [:request :environment/run-id]) {})
    (anomaly/let-ok [handoff (reserve! runtime plan predecessor)]
      (when (and (:placement/id handoff) (nil? (:placement/closing? handoff)) (nil? (:placement/outcome handoff)))
        (anomaly/let-ok [placed (when-not (:placement/lease handoff)
                                  (env/acquire! environment acting provision-grant (:placement/request handoff)))]
          (let [lease (or (:placement/lease handoff) (:environment/lease placed))]
            (when (m/validate env/Lease lease)
              (start-in-lease! runtime plan handoff lease ports restore!))))))))
