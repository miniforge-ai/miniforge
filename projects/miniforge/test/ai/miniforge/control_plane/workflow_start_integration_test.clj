;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.workflow-start-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.interface.workflow-start :as start]
            [ai.miniforge.event-journal-test-support :as support]
            [ai.miniforge.event-stream.interface.attested :as journal]
            [ai.miniforge.execution-grant.run-authority-native-fixtures :as native]
            [ai.miniforge.runtime-signing.interface :as signing]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} write! [store key revision value]
  (let [before @store
        entry {:ledger/revision (inc (or revision 0)) :ledger/entry value}]
    (when (and (= revision (get-in before [key :ledger/revision]))
               (compare-and-set! store before (assoc before key entry)))
      entry)))

(defn- ^{:stratum 0} resolution [_ actor]
  {:inputs {:workflow/definition {:workflow/id :build :workflow/version "1"}
            :workflow/spec {:workflow/id :build} :workflow/intent {:repo "example"}
            :workflow/contract {:phases [:plan]} :execution/constraints {:network :deny}
            :policy/baseline {:revision "r1"}}
   :principal/id actor :policy/revision "r1" :execution/allowed-runtime-classes #{:k8s}})

(defn- ^{:stratum 0} check-start! [sample directory]
  (let [{:keys [host request actor recorded submitted]} sample
        launch! (start/launcher host)]
    (is (= ::launched (launch! request actor)))
    (is (anomaly/anomaly? (launch! request actor)))
    (is (= 1 (count @submitted)))
    (let [[evidence owner claims snapshots] (first @submitted)
          [producer receipt] @recorded
          reopened (journal/open! directory (:controller host) (:workflow/id request) 1 (constantly producer))]
      (is (= [owner receipt] evidence))
      (is (= producer owner))
      (is (= :governed (:execution/mode claims)))
      (is (= 6 (count snapshots)))
      (is (= :workflow/started (:event/type receipt)))
      (is (= {:workflow/id :build} (:workflow/spec receipt)))
      (is (= [receipt] (:attested/history reopened)))
      (when (:journal reopened) (journal/close! reopened)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} scenario [root directory]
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
                                   :read-entry (fn [database key] (get @database key)) :write-entry! write!}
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

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} start-before-handoff
  (native/call-with-root
    (fn [root]
      (support/with-directory (fn [dir] (check-start! (scenario root dir) dir))))))

(comment ::controller-qualification)
