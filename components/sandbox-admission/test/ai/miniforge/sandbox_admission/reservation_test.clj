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
(ns ai.miniforge.sandbox-admission.reservation-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.sandbox-admission.account :as account]
   [ai.miniforge.sandbox-admission.fixtures :as fixtures]
   [ai.miniforge.sandbox-admission.interface :as admission]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} pool
  {:root (random-uuid) :tenant fixtures/tenant :project fixtures/project
   :units {:microusd 10 :slots 2 :count 3}})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} child []
  {:root (:root pool) :tenant (:tenant pool) :project (:project pool)
   :operation (random-uuid) :grant (random-uuid) :principal (random-uuid) :session (random-uuid)
   :intent (:plan-digest fixtures/request) :units {:microusd 4 :slots 1 :count 1}})

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} refuse-unbounded-or-unattributed-spend
  (fixtures/with-store
    (fn [open]
      (let [request (child)]
        (is (= :invalid-input (:anomaly/type (admission/reserve! (open) pool (update request :intent #(StringBuilder. ^String %))))))
        (is (anomaly/anomaly? (admission/reserve! (ledger/memory-ledger) pool request)))
        (doseq [bad [(dissoc request :session) (assoc request :name "worker") (assoc request :grant (:root pool))
                     (assoc-in request [:units :microusd] -1) (assoc-in request [:units :microusd] 1.5)
                     (assoc-in request [:units :count] 0) (assoc-in request [:units :slots] 0)
                     (update request :units dissoc :microusd)]]
          (is (anomaly/anomaly? (admission/reserve! (open) pool bad))))
        (is (empty? (store/entries (:ledger (open)))))))))

(deftest ^{:stratum 2} sibling-race-on-each-axis
  (doseq [[axis limit] [[:slots 1] [:count 1] [:microusd 7]]]
    (fixtures/with-store
      (fn [open]
        (let [base (assoc-in pool [:units axis] limit)
              siblings [(child) (child)]
              {:keys [results conflicts]} (fixtures/race open #(admission/reserve! %1 base %2) siblings)
              [winner loser] (if (= :reserved (first results)) siblings (reverse siblings))]
          (is (= 1 conflicts))
          (is (= 1 (count (filter #{:reserved} results))))
          (is (= :exhausted (:anomaly/type (admission/reserve! (open) base loser))))
          (is (= :existing (admission/reserve! (open) base winner)))
          (is (= [1] (mapv :ledger/revision (store/entries (:ledger (open)))))))))))

(deftest ^{:stratum 2} reservation-cannot-move-or-be-refunded-twice
  (fixtures/with-store
    (fn [open]
      (let [[a b c] (repeatedly 3 child)
            reserve #(admission/reserve! (open) pool %)]
        (is (anomaly/anomaly? (admission/settle! (open) pool a)))
        (is (= :reserved (reserve a)))
        (is (anomaly/anomaly? (admission/reserve! (fixtures/unconfirmed (open)) pool a)))
        (doseq [field [:root :tenant :project]]
          (is (anomaly/anomaly? (admission/reserve! (open) (assoc pool field (random-uuid)) a))))
        (is (= 1 (count (store/entries (:ledger (open))))))
        (doseq [bad [(assoc a :session (random-uuid)) (assoc a :operation (random-uuid))
                     (assoc a :principal (random-uuid)) (assoc a :grant (random-uuid))
                     (assoc-in a [:units :count] 2)]]
          (is (anomaly/anomaly? (reserve bad)))
          (is (anomaly/anomaly? (admission/settle! (open) pool bad))))
        (doseq [changed [(assoc pool :tenant (random-uuid)) (assoc pool :project (random-uuid))
                         (assoc-in pool [:units :slots] 5)]]
          (is (anomaly/anomaly? (admission/reserve! (open) changed b))))
        (is (= :reserved (reserve b)))
        (is (= :settled (admission/settle! (open) pool a)))
        (is (= :settled (admission/settle! (open) pool a)))
        (is (= :settled (reserve a)))
        (is (anomaly/anomaly? (admission/settle! (fixtures/unconfirmed (open)) pool a)))
        (is (anomaly/anomaly? (reserve c)))
        (is (anomaly/anomaly? (reserve (assoc c :units {:slots 2 :count 1 :microusd 2}))))
        (is (= :reserved (reserve (assoc-in c [:units :microusd] 2))))
        (is (.tryAcquire (:gate (open)) Integer/MAX_VALUE))
        (doseq [call [admission/reserve! admission/settle!]]
          (is (= :unavailable (:anomaly/type (call (open) pool b)))))
        (is (= [4] (mapv :ledger/revision (store/entries (:ledger (open))))))))))

(deftest ^{:stratum 2} cannot-restart-with-an-empty-budget
  (fixtures/with-replacement
    (fn [db swapped]
      (let [a (child)]
        (is (= :reserved (admission/reserve! db pool a)))
        (is (anomaly/anomaly? (admission/reserve! swapped pool (child))))
        (is (anomaly/anomaly? (admission/settle! swapped pool a)))
        (is (empty? (store/entries (:ledger swapped))))))))

(deftest ^{:stratum 2} exact-ceilings-and-overflow
  (fixtures/with-store
    (fn [open]
      (let [maximum {:microusd Long/MAX_VALUE :count Long/MAX_VALUE :slots Long/MAX_VALUE}
            root (assoc pool :units maximum)
            huge (assoc (child) :units maximum)]
        (is (= :reserved (admission/reserve! (open) root huge)))
        (is (anomaly/anomaly? (admission/reserve! (open) root (child))))
        (is (= :settled (admission/settle! (open) root huge)))
        (is (anomaly/anomaly? (admission/reserve! (open) root (child))))
        (is (= [2] (mapv :ledger/revision (store/entries (:ledger (open))))))))))

(deftest ^{:stratum 2} refuse-damaged-accounting
  (doseq [damage [#(update %1 :settled conj (random-uuid) %2)
                  #(update %1 :settled conj %2)
                  #(assoc-in %1 [:claims %2 :units :microusd] 1)]]
    (fixtures/with-store
      (fn [open]
        (let [a (child)
              db (open)]
          (is (= :reserved (admission/reserve! db pool a)))
          (let [{:ledger/keys [entry key revision]} (first (store/entries (:ledger db)))]
            (is (= {:ledger/revision 2} (store/write-entry! (:ledger db) key revision (damage entry (:operation a)))))
            (is (anomaly/anomaly? (admission/reserve! (open) pool (child))))
            (is (anomaly/anomaly? (admission/settle! (open) pool a)))
            (is (= [2] (mapv :ledger/revision (store/entries (:ledger (open))))))))))))

(deftest ^{:stratum 2} bound-retained-claims-even-after-settlement
  (fixtures/with-store
    (fn [open]
      (let [db (open)
            root (assoc pool :units {:microusd 1000 :slots 100 :count 100})
            children (repeatedly 64 child)
            key [:sandbox/reservations (:root root)]
            claims (into {} (map (juxt :operation identity)) children)
            account {:pool root :claims claims :settled (set (keys claims))}]
        (is (= {:ledger/revision 1} (store/write-entry! (:ledger db) key nil (account/seal account))))
        (is (= :settled (admission/reserve! (open) root (first children))))
        (is (= :exhausted (:anomaly/type (admission/reserve! (open) root (child)))))
        (is (= 1 (:ledger/revision (store/read-entry (:ledger db) key))))))))
