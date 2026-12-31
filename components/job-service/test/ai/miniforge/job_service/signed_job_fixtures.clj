;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.job-service.signed-job-fixtures
  "Local controller, protected ledger doubles and a runner that records launches."
  (:require [ai.miniforge.job-runner.interface.protocol :as runner]
            [ai.miniforge.job-service.fixtures :as f]
            [ai.miniforge.job-service.interface.signed :as signed]
            [ai.miniforge.runtime-signing.interface :as signing]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} write! [data key revision entry]
  (let [prior @data
        row {:ledger/revision (inc (or revision 0)) :ledger/entry entry}]
    (when (and (= revision (get-in prior [key :ledger/revision]))
               (compare-and-set! data prior (assoc prior key row)))
      row)))

(defn ^{:stratum 0} resolve-job [expected acting]
  (let [definition {:workflow/id :implement :workflow/version "1.0.0"}]
    {:inputs {:workflow/definition definition :workflow/spec definition :workflow/intent (:job/intent expected)
              :workflow/contract {:input :task} :execution/constraints {:network :deny}
              :policy/baseline {:revision "r1"}}
     :principal/id (:acting/principal-id acting) :policy/revision "r1" :execution/allowed-runtime-classes #{:k8s}}))

(defn- ^{:stratum 0} capture [queue]
  (let [start (fn [launch] (swap! queue conj launch) {:job-runner/run-id (:launch/run-id launch)})]
    (reify runner/JobRunner
      (start! [_ launch] (start launch))
      (shutdown! [_] {:job-runner/dropped #{} :job-runner/unfinished #{}})
      runner/RunningRecovery
      (recover! [_ launch] (start launch)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} controller [denied calls]
  (let [copies (atom {})
        permitted? (fn [stage expected attempt]
                     (swap! calls conj [stage expected attempt])
                     (not= stage @denied))]
    {:tenant/id (f/id "tenant-a") :authority/root-id "test" :issuer "test"
     :store (atom {}) :custody (signing/memory-custody) :qualified-target? (fn [_] (not= :offline @denied))
     :ledger {:durable? (constantly true) :one-based-contiguous? (constantly true)
              :read-entry (fn [db k] (get @db k {:ledger/entry nil :ledger/revision nil}))
              :write-entry! write!}
     :read-snapshot (fn [k d] (get @copies [k d]))
     :retain-snapshot! (fn [k d data] (swap! copies assoc [k d] data) true)
     :resolve-inputs resolve-job :authorize-job? permitted?
     :authorize? (fn [stage claims _ actor]
                   (and (= :admit stage) (= (:principal/id claims) (:acting/principal-id actor))))}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} scenario []
  (let [deny (atom nil)
        calls (atom [])
        queue (atom [])
        ports (f/ports {:runner (capture queue) :authorizer f/allowing :write-fence! (fn [f _] (f))})
        control (controller deny calls)]
    {:svc (signed/service ports control) :ports ports :deny deny :control control :calls calls :queue queue}))

(comment ::signed-job-fixtures)
