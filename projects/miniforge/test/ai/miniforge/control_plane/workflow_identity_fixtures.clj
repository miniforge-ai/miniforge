;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.workflow-identity-fixtures
  "Shared controller, qualified test custody and compare-and-set ledger."
  (:require [ai.miniforge.runtime-signing.interface :as signing]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} write! [store key revision value]
  (let [before @store
        entry {:ledger/revision (inc (or revision 0)) :ledger/entry value}]
    (when (and (= revision (get-in before [key :ledger/revision]))
               (compare-and-set! store before (assoc before key entry)))
      entry)))

(defn ^{:stratum 0} resolution [_ actor]
  {:inputs {:workflow/definition {:workflow/id :build :workflow/version "1"}
            :workflow/spec {:workflow/id :build} :workflow/intent {:repo "example"}
            :workflow/contract {:phases [:plan]} :execution/constraints {:network :deny}
            :policy/baseline {:revision "r1"}}
   :principal/id actor :policy/revision "r1" :execution/allowed-runtime-classes #{:k8s}})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} scenario [root directory]
  (let [id (random-uuid)
        actor (random-uuid)
        scope {:tenant/id (random-uuid) :authority/root-id "alpha"}
        store (atom {})
        copies (atom {})
        consumed (atom nil)
        recorded (atom nil)
        stopped? (ref false)
        submitted (atom [])
        controller (assoc scope :issuer "test" :custody (signing/memory-custody)
                          :store store :qualified-target? (constantly true)
                          :ledger {:durable? (constantly true) :one-based-contiguous? (constantly true)
                                   :read-entry (fn [database key] (get @database key {:ledger/entry nil :ledger/revision nil}))
                                   :write-entry! write!}
                          :authorize? (fn [_ claims _ principal] (= actor principal (:principal/id claims)))
                          :resolve-inputs resolution
                          :retain-snapshot! (fn [k digest data] (swap! copies assoc [k digest] data) true)
                          :read-snapshot (fn [k digest] (get @copies [k digest])))]
    {:request {:workflow/id id} :actor actor :recorded recorded :submitted submitted
     :consumed consumed :copies copies :stopped? stopped?
     :host {:controller controller :pin (assoc scope :root root)
            :clock #(java.time.Instant/now) :directory (constantly directory)
            :authorize-start? (fn [_ claims] (= actor (:principal/id claims)))
            :consume-start! #(compare-and-set! consumed nil %)
            :stop-flag (constantly stopped?)
            :retain-start! #(compare-and-set! recorded nil [%1 %2])
            :prepare-launch! (fn [owner claims snapshots]
                               (fn []
                                 (swap! submitted conj [@recorded owner claims snapshots])
                                 ::launched))}}))

(comment ::test-host)
