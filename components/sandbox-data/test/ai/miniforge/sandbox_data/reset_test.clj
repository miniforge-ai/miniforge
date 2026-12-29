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
(ns ai.miniforge.sandbox-data.reset-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.sandbox-data.interface :as data]
   [ai.miniforge.sandbox-data.interface.reset :as reset]
   [ai.miniforge.sandbox-data.interface.seed :as seed]
   [ai.miniforge.sandbox-data.readiness-test :as sample]
   [ai.miniforge.sandbox-data.seeding-test :as fixture]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} with-test-ledger [exercise!]
  (let [db (ledger/memory-ledger)
        pin {:ledger/generation (str (random-uuid)) :ledger/identity (str (random-uuid)) :ledger/kind :file}
        simulated (reify
                    store/DurableLedger
                    (durable? [_] true)
                    store/PinnedStore
                    (store-identity! [_ _] pin)
                    (probe-pinned! [_] true)
                    store/LedgerStore
                    (entries [_] (store/entries db))
                    (read-entry [_ k] (store/read-entry db k))
                    (write-entry! [_ k revision entry] (store/write-entry! db k revision entry))
                    store/ConfirmEntry
                    (confirm-entry! [_ k row] (when (= row (store/read-entry db k)) row))
                    store/ReplaceEntry
                    (replace-entry! [_ k row entry] (store/replace-entry! db k row entry)))]
    (exercise! #(hash-map :ledger simulated :expected pin :authorized? (constantly true)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} paid! [exercise!]
  (with-test-ledger
    (fn [open]
      (let [seed (fixture/ticket)
            baseline (data/orders-baseline sample/plan)
            scope (assoc (select-keys seed [:tenant :environment]) :fingerprint (:fingerprint baseline))
            request {:ticket (assoc seed :operation (random-uuid) :attempt (random-uuid)
                                    :intent-digest (apply str (repeat 64 "d")))
                     :confirm true :revision 2}
            read! (fn [challenge]
                    (assoc (select-keys seed [:tenant :environment]) :challenge challenge
                           :revision 3 :orders sample/joined))]
        (is (= {:revision 1} (seed/deliver! (open) seed sample/plan (constantly {:revision 1}))))
        (is (= 2 (:ledger/revision (data/pay-order! (:ledger (open)) scope 4281 1))))
        (exercise! open request read! #(data/outstanding-orders (:ledger (open)) scope))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} reconcile-only-after-independent-confirmation
  (paid!
   (fn [open request read! current]
     (let [calls (atom [])
           submit! #(reset/submit! (open) % sample/plan (fn [body] (swap! calls conj body) nil))
           check! #(reset/reconcile! (open) %1 sample/plan %2)]
       (is (anomaly/anomaly? (check! request (fn [_] (is false)))))
       (is (anomaly/anomaly? (submit! request)))
       (is (= [{:revision 2}] @calls))
       (is (anomaly/anomaly? (submit! request)))
       (is (anomaly/anomaly? (submit! (assoc-in request [:ticket :operation] (random-uuid)))))
       (doseq [bad [nil (constantly nil) #(assoc (read! %) :revision 2)
                    #(assoc (read! %) :orders []) #(assoc (read! %) :challenge (random-uuid))]]
         (is (anomaly/anomaly? (check! request bad))))
       (is (= {:revision 2 :orders []} (current)))
       (is (= 3 (:ledger/revision (check! request read!))))
       (is (= {:revision 3 :orders sample/joined} (current)))
       (is (= 3 (:ledger/revision (check! request read!))))
       (is (anomaly/anomaly? (submit! (assoc request :revision 3))))
       (is (= [{:revision 2}] @calls))))))

(deftest ^{:stratum 2} refuse-foreign-or-unconfirmed-reset
  (paid!
   (fn [open request read! current]
     (let [never (fn [_] (is false))
           changed (fn [field] (assoc-in request [:ticket field] (random-uuid)))]
       (doseq [bad [(assoc request :confirm false) (assoc request :confirm :yes) (dissoc request :confirm)
                    (assoc request :revision 1) (assoc request :revision 3) (assoc request :extra true)
                    (changed :target) (changed :run) (changed :tenant) (changed :environment)
                    (assoc-in request [:ticket :generation] 2) (assoc-in request [:ticket :uid] "other")]]
         (is (anomaly/anomaly? (reset/submit! (open) bad sample/plan never))))
       (is (anomaly/anomaly? (reset/submit! (assoc (open) :authorized? (constantly false)) request sample/plan never)))
       (is (= {:revision 3} (reset/submit! (open) request sample/plan (constantly {:revision 3}))))
       (is (= {:revision 2 :orders []} (current)))
       (doseq [field [:operation :attempt :session :principal :correlation]]
         (is (anomaly/anomaly? (reset/reconcile! (open) (changed field) sample/plan never))))
       (let [active (atom true)
             ports (assoc (open) :authorized? (fn [_ _] @active))]
         (is (anomaly/anomaly? (reset/reconcile! ports request sample/plan
                                                 (fn [q] (reset! active false) (read! q)))))
         (is (false? @active))
         (is (= {:revision 2 :orders []} (current))))
       (is (= 3 (:ledger/revision (reset/reconcile! (open) request sample/plan read!))))))))

(deftest ^{:stratum 2} require-both-permissions-through-recovery
  (paid!
   (fn [open request read! current]
     (let [active (atom true)
           check (fn [action claim] (and @active (= action :reset) (= claim request)))
           ports (assoc (open) :authorized? check)
           never (fn [_] (is false))]
       (is (anomaly/anomaly? (reset/submit! ports request sample/plan
                                            (fn [_] (reset! active false) {:revision 3}))))
       (is (false? @active))
       (reset! active true)
       (is (anomaly/anomaly? (reset/submit! (open) request sample/plan never)))
       (doseq [allowed [:reset :read]]
         (let [allow? (fn [action req] (and (= action allowed) (= req request)))]
           (is (anomaly/anomaly? (reset/reconcile! (assoc (open) :authorized? allow?) request sample/plan never)))))
       (is (= {:revision 2 :orders []} (current)))
       (is (= 3 (:ledger/revision (reset/reconcile! (open) request sample/plan read!))))))))

(deftest ^{:stratum 2} withhold-recovery-if-the-reference-changes-during-observation
  (paid!
   (fn [open request read! current]
     (let [ticket (:ticket request)
           scope (assoc (select-keys ticket [:tenant :environment]) :fingerprint (:fingerprint sample/scope))
           advance! (fn [challenge]
                      (is (= 3 (:ledger/revision (data/reset-orders! (:ledger (open)) scope sample/plan 2))))
                      (read! challenge))]
       (is (= {:revision 3} (reset/submit! (open) request sample/plan (constantly {:revision 3}))))
       (is (anomaly/anomaly? (reset/reconcile! (open) request sample/plan advance!)))
       (is (= {:revision 3 :orders sample/joined} (current)))
       (is (= 3 (:ledger/revision (reset/reconcile! (open) request sample/plan read!))))
       (is (= 4 (:ledger/revision (data/pay-order! (:ledger (open)) scope 4281 3))))
       (is (anomaly/anomaly? (reset/reconcile! (open) request sample/plan (fn [_] (is false)))))))))

(deftest ^{:stratum 2} require-the-pinned-store-and-plan-and-preserve-interrupts
  (paid!
   (fn [open request read! current]
     (let [never (fn [_] (is false))
           fail! (fn [cause]
                   (reset/reconcile! (open) request sample/plan
                                     (fn [_] (throw (java.io.IOException. "private" cause)))))]
       (doseq [bad [nil {} (sorted-map "x" 1) (assoc request :revision 2.0)
                    (assoc request :revision 9007199254740991) (assoc-in request [:ticket :extra] true)]]
         (is (anomaly/anomaly? (reset/submit! (open) bad sample/plan never))))
       (is (anomaly/anomaly? (reset/submit! (assoc (open) :expected {}) request sample/plan never)))
       (is (anomaly/anomaly? (reset/submit! (open) request (assoc sample/plan :pins {}) never)))
       (is (anomaly/anomaly? (reset/submit! (open) request sample/plan (constantly {:revision 3 :extra 1}))))
       (is (anomaly/anomaly? (fail! (ex-info "private" {}))))
       (is (thrown? AssertionError (fail! (AssertionError. "fatal"))))
       (let [[answer flag] (try
                             [(fail! (InterruptedException.)) (.isInterrupted (Thread/currentThread))]
                             (finally (Thread/interrupted)))]
         (is flag)
         (is (anomaly/anomaly? answer)))
       (is (= {:revision 2 :orders []} (current)))
       (is (= 3 (:ledger/revision (reset/reconcile! (open) request sample/plan read!))))))))

(deftest ^{:stratum 2} partial-reservation-cannot-authorize-recovery
  (paid!
   (fn [open request read! current]
     (let [db (:ledger (open))
           key [:example/reset-operation (get-in request [:ticket :operation])]
           allow? (fn [_ _] (= store/absent (store/read-entry db key)))
           never (fn [_] (is false))]
       (is (anomaly/anomaly? (reset/submit! (assoc (open) :authorized? allow?) request sample/plan never)))
       (is (= 1 (:ledger/revision (store/read-entry db key))))
       (is (anomaly/anomaly? (reset/submit! (open) request sample/plan never)))
       (is (anomaly/anomaly? (reset/reconcile! (open) request sample/plan never)))
       (is (= {:revision 2 :orders []} (current)))
       (let [other (assoc-in request [:ticket :operation] (random-uuid))]
         (is (= {:revision 3} (reset/submit! (open) other sample/plan (constantly {:revision 3}))))
         (is (anomaly/anomaly? (reset/reconcile! (open) request sample/plan never)))
         (is (= 3 (:ledger/revision (reset/reconcile! (open) other sample/plan read!)))))))))
