;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.worker-model.checkpoint
  "Admission of portable state to a fresh native worker attempt."
  (:require [ai.miniforge.agent-environment.interface :as env]
            [ai.miniforge.agent-worker.interface :as worker]
            [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.content-hash.interface :as hash]
            [ai.miniforge.worker-model.binding :as binding]
            [ai.miniforge.worker-model.checkpoint.effects :as effects]
            [ai.miniforge.worker-model.schema :as schema]
            [malli.core :as m])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Digest [:re #"\A[0-9a-f]{64}\z"])

(def ^{:stratum 0} Ports
  [:map {:closed true}
   [:environment env/Controller]
   [:read-accepted! fn?]
   [:read-checkpoint! fn?]
   [:read-artifact-digest! fn?]
   [:read-effects! fn?]
   [:reconcile! fn?]])

(defn- ^{:stratum 0} lease [source]
  {:lease/tenant-id (:worker/tenant-id source)
   :lease/run-id (:worker/run-id source)
   :lease/task-id (:worker/task-id source)
   :lease/environment-uid (:worker/environment-uid source)
   :lease/generation (:worker/lease-generation source)})

(defn- ^{:stratum 0} task-scope [source]
  (select-keys source [:worker/tenant-id :worker/run-id :worker/task-id]))

(defn- ^{:stratum 0} refused [reason]
  (binding/refused :conflict reason))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} Checkpoint
  [:map {:closed true}
   [:checkpoint/source worker/Binding]
   [:checkpoint/workflow [:map {:closed true}
                          [:workflow/id :uuid]
                          [:checkpoint/generation schema/nonblank]
                          [:checkpoint/content-hash Digest]
                          [:checkpoint/recorded-at [:fn #(instance? Instant %)]]]]
   [:checkpoint/artifacts [:map-of :uuid Digest]]])

(defn- ^{:stratum 1} successor? [source destination acting]
  (and (= (task-scope source) (task-scope destination))
       (= (:acting/tenant-id acting) (:worker/tenant-id source))
       (= (:acting/principal-id acting) (:worker/principal-id source) (:worker/principal-id destination))
       (= (:worker/config-digest source) (:worker/config-digest destination))
       (= (:worker/attempt destination) (inc (:worker/attempt source)))
       (> (:worker/lease-generation destination) (:worker/lease-generation source))
       (not= (:worker/environment-uid source) (:worker/environment-uid destination))))

(defn- ^{:stratum 1} require-accepted! [read-accepted! source checkpoint]
  (anomaly/let-ok [proof (read-accepted! source)]
    (if (and (uuid? (:proof/receipt-id proof))
             (m/validate Digest (:proof/sha256 proof))
             (= :approve (:proof/decision proof))
             (= (:worker/run-id source) (:proof/run-id proof))
             (= (hash/content-hash checkpoint) (:proof/candidate-hash proof)))
      (select-keys proof [:proof/receipt-id :proof/sha256 :proof/candidate-hash :proof/run-id :proof/decision])
      (refused :anomalies.worker-model/checkpoint-unaccepted))))

(defn- ^{:stratum 1} require-material! [{:keys [read-checkpoint! read-artifact-digest!]} checkpoint]
  (anomaly/let-ok [reference (read-checkpoint! (:checkpoint/workflow checkpoint))]
    (if (= reference (:checkpoint/workflow checkpoint))
      (reduce-kv (fn [_ id expected]
                   (let [actual (read-artifact-digest! (:checkpoint/source checkpoint) id)]
                     (cond
                       (anomaly/anomaly? actual) (reduced actual)
                       (not= expected actual) (reduced (refused :anomalies.worker-model/checkpoint-material-mismatch)))))
                 nil (:checkpoint/artifacts checkpoint))
      (refused :anomalies.worker-model/checkpoint-material-mismatch))))

(defn- ^{:stratum 1} require-deleted! [environment acting source]
  (anomaly/let-ok [deleted (env/placement-deleted? environment acting (lease source))]
    (when-not (true? deleted)
      (refused :anomalies.worker-model/checkpoint-source-live))))

(defn- ^{:stratum 1} require-live! [environment acting destination]
  (anomaly/let-ok [live (env/active-lease environment acting (lease destination))]
    (when-not (= (lease destination) (:environment/lease live))
      (refused :anomalies.worker-model/checkpoint-destination-stale))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} prepare! [{:keys [environment read-accepted!] :as ports} acting checkpoint submission]
  (let [source (:checkpoint/source checkpoint)
        destination (:submission/binding submission)]
    (if (and (= (:worker/run-id source) (get-in checkpoint [:checkpoint/workflow :workflow/id]))
             (successor? source destination acting)
             (= (:worker/config-digest destination) (hash/content-hash (:submission/config submission))))
      (anomaly/let-ok [accepted (require-accepted! read-accepted! source checkpoint)
                       _ (require-deleted! environment acting source)
                       _ (require-material! ports checkpoint)
                       ids (effects/require-settled! ports source)
                       _ (require-live! environment acting destination)
                       current (require-accepted! read-accepted! source checkpoint)
                       _ (when-not (= accepted current) (refused :anomalies.worker-model/checkpoint-unaccepted))]
        {:continuation/checkpoint checkpoint :continuation/checkpoint-digest (:proof/candidate-hash accepted)
         :continuation/acceptance accepted :continuation/effect-ids ids :continuation/submission submission})
      (refused :anomalies.worker-model/checkpoint-binding-mismatch))))
