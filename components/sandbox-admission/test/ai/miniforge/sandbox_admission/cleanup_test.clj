;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns ai.miniforge.sandbox-admission.cleanup-test
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.sandbox-admission.fixtures :as fx]
   [ai.miniforge.sandbox-admission.interface.cleanup :as cleanup]
   [clojure.test :refer [deftest is]])
  (:import (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} now (Instant/parse "2026-01-01T00:00:00Z"))

(def ^{:stratum 0} owner
  {:acting/tenant-id fx/tenant :acting/principal-id fx/actor :acting/established-at "2025-12-31T23:00:00Z"})

(def ^{:stratum 0} target
  {:installation (random-uuid) :environment (random-uuid) :operation (random-uuid) :owner fx/actor
   :lease {:lease/tenant-id fx/tenant :lease/run-id (random-uuid) :lease/task-id (random-uuid)
           :lease/environment-uid "uid-one" :lease/generation 2}})

(def ^{:stratum 0} unknown {:cleanup :unknown})

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} permit
  {:decision (random-uuid) :target target :action :cleanup :issued now :expires (.plusSeconds now 60)})

(defn- ^{:stratum 1} exercise [check!]
  (fx/with-store
    (fn [open]
      (let [{:keys [ledger expected]} (open)
            calls (atom [])
            controller (env/create-controller {:provider (env/fake-provider) :clock (constantly now)
                                               :ledger ledger :emit! identity :persist! (constantly nil)
                                               :current-grant (constantly nil)})
            record! (fn [intent] (swap! calls conj :record) intent)
            release! (fn [_ acting lease permitted?]
                       (is (true? (permitted?)))
                       (is (= owner acting))
                       (is (= (:lease target) lease))
                       (swap! calls conj :release)
                       {:call/outcome :outcome/applied})
            observe! (fn [query]
                       (is (= target (:target query)))
                       (let [state (if (some #{:release} @calls) :absent :withdrawn)]
                         (swap! calls conj state)
                         (assoc query :status state :observation (random-uuid))))]
        (with-redefs [env/release-if! release!]
          (check! {:controller controller :expected expected :acting owner :clock (constantly now)
                   :observe! observe! :record! record!} calls))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} independently-confirm-removal
  (exercise
   (fn [ports calls]
     (let [run! #(cleanup/reconcile! ports target permit)
           result (run!)]
       (is (= :confirmed (:cleanup result)))
       (is (uuid? (:observation result)))
       (is (= [:withdrawn :record :release :absent] @calls))
       (is (= :confirmed (:cleanup (run!))))
       (is (= [:withdrawn :record :release :absent :absent] @calls))))))

(deftest ^{:stratum 2} refuse-other-authority-and-stale-bindings
  (exercise
   (fn [ports calls]
     (doseq [bad [nil {} (assoc permit :action :withdraw-access) (dissoc permit :decision)
                  (assoc permit :expires now) (assoc permit :issued (.plusSeconds now 1))]]
       (is (= unknown (cleanup/reconcile! ports target bad))))
     (doseq [path [[:installation] [:environment] [:owner] [:operation] [:lease :lease/tenant-id]
                   [:lease :lease/run-id] [:lease :lease/task-id]]]
       (is (= unknown (cleanup/reconcile! ports (assoc-in target path (random-uuid)) permit))))
     (doseq [bad [(assoc-in target [:lease :lease/environment-uid] "new")
                  (update-in target [:lease :lease/generation] inc) (sorted-map "bad" 1)]]
       (is (= unknown (cleanup/reconcile! ports bad permit))))
     (doseq [bad [(assoc-in ports [:acting :acting/principal-id] (random-uuid))
                  (assoc-in ports [:acting :acting/tenant-id] (random-uuid))
                  (assoc-in ports [:expected :other] true)]]
       (is (= unknown (cleanup/reconcile! bad target permit))))
     (is (empty? @calls)))))

(deftest ^{:stratum 2} never-release-during-audit-loss
  (exercise
   (fn [ports calls]
     (let [clock (atom now)
           late! (fn [intent] (reset! clock (:expires permit)) intent)
           error! (fn [_] (throw (ex-info "private" {})))]
       (doseq [record! [error! (constantly nil) (constantly true) #(dissoc % :decision) late!]]
         (let [p (assoc ports :clock #(deref clock) :record! record!)]
           (is (= unknown (cleanup/reconcile! p target permit)))))
       (is (= (repeat 5 :withdrawn) @calls))))))

(deftest ^{:stratum 2} distrust-stale-and-unavailable-inventory
  (exercise
   (fn [ports calls]
     (let [answer (fn [query] (assoc query :observation (random-uuid) :status :withdrawn))]
       (doseq [observe! [(constantly nil) #(assoc (answer %) :challenge (random-uuid))
                         #(assoc (answer %) :status :running)
                         #(update-in (answer %) [:target :lease :lease/generation] inc)
                         (fn [_] (throw (ex-info "private" {})))]]
         (is (= unknown (cleanup/reconcile! (assoc ports :observe! observe!) target permit))))
       (is (empty? @calls))))))

(deftest ^{:stratum 2} a-delete-reply-is-insufficient
  (doseq [mode [:present :lost :old-reference :wrong-target]]
    (exercise
     (fn [ports calls]
       (let [ref-id (random-uuid)
             read! (fn [q]
                     (if (empty? @calls)
                       (assoc q :observation ref-id :status :withdrawn)
                       (let [gone (assoc q :observation (random-uuid) :status :absent)]
                         (case mode
                           :present (assoc gone :status :withdrawn)
                           :lost nil
                           :old-reference (assoc gone :observation ref-id)
                           :wrong-target (assoc-in gone [:target :environment] (random-uuid))))))]
         (is (= unknown (cleanup/reconcile! (assoc ports :observe! read!) target permit)))
         (is (= [:record :release] @calls)))))))

(deftest ^{:stratum 2} uncertain-release-needs-reconciliation
  (doseq [release! [(constantly {:call/outcome :outcome/uncertain})
                    (fn [& _] (throw (ex-info "private" {})))]]
    (exercise
     (fn [ports calls]
       (with-redefs [env/release-if! release!]
         (is (= unknown (cleanup/reconcile! ports target permit)))
         (is (= [:withdrawn :record] @calls)))))))

(deftest ^{:stratum 2} expiry-after-controller-intent
  (exercise
   (fn [ports calls]
     (let [clock (atom now)
           dispatch! (fn [_ _ _ permitted?]
                       (swap! calls conj :intent)
                       (reset! clock (:expires permit))
                       (when (permitted?) (swap! calls conj :release))
                       {:call/outcome :outcome/uncertain})]
       (with-redefs [env/release-if! dispatch!]
         (is (= unknown (cleanup/reconcile! (assoc ports :clock #(deref clock)) target permit)))
         (is (= [:withdrawn :record :intent] @calls)))))))

(deftest ^{:stratum 2} refuse-clock-regression-within-permit
  (doseq [step [2 3 4]]
    (exercise
     (fn [ports calls]
       (let [samples (atom 0)
             clock #(.plusSeconds now (if (= step (swap! samples inc)) 40 50))
             release! (fn [_ _ _ permitted?]
                        (swap! calls conj :intent)
                        (if (permitted?)
                          (do (swap! calls conj :release) {:call/outcome :outcome/applied})
                          {:call/outcome :outcome/uncertain}))]
         (with-redefs [env/release-if! release!]
           (is (= unknown (cleanup/reconcile! (assoc ports :clock clock) target permit)))
           (is (= (take (dec step) [:withdrawn :record :intent]) @calls))))))))
