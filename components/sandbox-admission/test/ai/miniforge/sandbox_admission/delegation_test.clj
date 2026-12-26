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
(ns ai.miniforge.sandbox-admission.delegation-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.sandbox-admission.interface :as api]
   [ai.miniforge.sandbox-admission.delegation :as delegation]
   [ai.miniforge.sandbox-admission.fixtures :as fx]
   [clojure.test :refer [deftest is]])
  (:import (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} example []
  (let [now (Instant/parse "2026-01-01T00:00:00Z")
        parent (random-uuid)
        owner {:principal fx/actor :session (random-uuid) :kind :human}
        agent {:principal (random-uuid) :session (random-uuid) :kind :agent-instance}
        scope {:tenant fx/tenant :project fx/project :environment (random-uuid)
               :action :sandbox/exec :lease (:plan-digest fx/request)
               :policy (apply str (repeat 64 "b")) :revision 2 :mapping-revision 1}
        order {:operation (random-uuid) :task (random-uuid) :attempt 1 :request (apply str (repeat 64 "c"))}
        terms {:scope scope :active? true :issued now :expires (.plusSeconds now 15)}]
    [{:owner owner :recipient agent :scope scope :order order}
     (assoc terms :id parent :holder owner :depth 1 :units {:microusd 5 :slots 2 :count 3})
     (assoc terms :id (random-uuid) :parent parent :holder agent :depth 0 :order order
            :units {:microusd 2 :slots 1 :count 1})
     now]))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} require-an-unbroken-current-chain
  (let [[context root child now :as inputs] (example)
        allocation #(apply api/execution-allocation %)]
    (doseq [i [1 2] field (keys (inputs i))]
      (is (nil? (allocation (update inputs i dissoc field))) (str i " " field)))
    (doseq [i [1 2]]
      (is (nil? (allocation (assoc-in inputs [i :active?] false))))
      (is (nil? (allocation (assoc-in inputs [i :issued] (.plusNanos now 1))))))
    (doseq [bad [(assoc inputs 3 (:expires child))
                 (assoc inputs 3 (.minusNanos now 1))
                 (assoc inputs 2 (sorted-map "x" true))
                 (assoc-in inputs [1 :depth] 0)
                 (assoc-in inputs [2 :depth] 1)
                 (assoc-in inputs [2 :id] (:id root))
                 (assoc-in inputs [2 :parent] (random-uuid))
                 (assoc-in inputs [2 :expires] (.plusSeconds now 20))
                 (assoc-in inputs [2 :units :microusd] 6)
                 (assoc-in inputs [2 :units :slots] 2)
                 (assoc-in inputs [2 :units :count] 2)
                 (assoc-in inputs [0 :recipient :session] (random-uuid))
                 (assoc-in inputs [0 :recipient :principal] (random-uuid))
                 (assoc-in inputs [0 :owner :session] (random-uuid))
                 (assoc-in inputs [0 :order :attempt] 2)
                 (assoc-in inputs [0 :order :task] (random-uuid))
                 (assoc-in inputs [0 :order :request] (:plan-digest fx/request))
                 (mapv #(if (map? %) (assoc-in % [:scope :action] :sandbox/create) %) inputs)]]
      (is (nil? (allocation bad))))
    (doseq [i [0 1 2] [k v] (:scope context)]
      (is (nil? (allocation (assoc-in inputs [i :scope k]
                                      (cond (uuid? v) (random-uuid) (int? v) (inc v)
                                            (string? v) (apply str (repeat 64 "d")) :else :sandbox/reset))))))
    (let [{:keys [pool claim]} (allocation inputs)]
      (is (= (:id root) (:root pool) (:root claim)))
      (is (= (:id child) (:grant claim)))
      (is (= (:units child) (:units claim)))
      (is (= (:units root) (:units pool)))
      (is (= (:recipient context) (assoc (select-keys claim [:principal :session]) :kind :agent-instance)))
      (is (= (allocation inputs) (allocation (assoc inputs 3 (.plusSeconds now 1))))))))

(deftest ^{:stratum 1} even-consistent-substitutions-cannot-transfer-a-claim
  (let [[context root child now :as inputs] (example)
        allocate #(apply api/execution-allocation %)
        change (fn [field v]
                 (-> inputs (assoc-in [0 :recipient field] v) (assoc-in [2 :holder field] v)))
        original (allocate inputs)]
    (doseq [field [:session :principal]]
      (is (nil? (allocate (change field (get-in context [:owner field])))))
      (let [other (allocate (change field (random-uuid)))]
        (is (= (:pool original) (:pool other)))
        (is (not= (get-in original [:claim :intent]) (get-in other [:claim :intent])))))
    (doseq [field [:request :attempt :task]]
      (let [order (update (:order child) field #(cond (uuid? %) (random-uuid) (int? %) (inc %) :else (apply str (repeat 64 "d"))))
            other (api/execution-allocation (assoc context :order order) root (assoc child :order order) now)]
        (is (some? other))
        (is (not= (get-in original [:claim :intent]) (get-in other [:claim :intent])))))
    (is (nil? (allocate (assoc-in inputs [1 :issued] (.plusNanos now 1)))))
    (is (nil? (allocate (assoc-in inputs [2 :issued] (.minusNanos now 1)))))
    (is (nil? (allocate (assoc-in inputs [2 :depth] 1.0))))))

(deftest ^{:stratum 1} checking-a-claim-never-reserves-or-reactivates
  (fx/with-store
    (fn [open]
      (let [[context root child now] (example)
            {:keys [pool claim]} (api/execution-allocation context root child now)
            clock (constantly now)
            check #(api/check-execution! % context root child clock)
            rows #(mapv :ledger/revision (store/entries (:ledger (open))))]
        (is (anomaly/anomaly? (check (open))))
        (is (= [] (rows)))
        (is (= :reserved (api/reserve! (open) pool claim)))
        (is (= :existing (api/reserve! (open) pool claim)))
        (is (anomaly/anomaly? (check (fx/unconfirmed (open)))))
        (doseq [denied [(assoc root :active? false) (assoc root :depth 0) (assoc root :expires (.plusSeconds now 17))]]
          (is (anomaly/anomaly? (api/check-execution! (open) context denied child clock))))
        (is (anomaly/anomaly? (api/check-execution! (open) context root (assoc child :active? false) clock)))
        (let [time (atom now)
              confirm (fn [& args] (reset! time (:expires child)) (apply store/confirm-entry! args))
              db (fx/instrument (open) store/write-entry! confirm)]
          (is (anomaly/anomaly? (api/check-execution! db context root child #(deref time))))
          (is (= (:expires child) @time)))
        (doseq [invalid [nil (anomaly/anomaly :fault "private clock" {})]]
          (let [tick (atom now)
                clock! #(first (reset-vals! tick invalid))
                refused (api/check-execution! (open) context root child clock!)]
            (is (anomaly/anomaly? refused))
            (is (not= invalid refused))))
        (is (= :held (check (open))))
        (is (= [1] (rows)))
        (is (= :settled (api/settle! (open) pool claim)))
        (is (anomaly/anomaly? (check (open))))
        (is (= [2] (rows)))))))

(deftest ^{:stratum 1} no-reservation-transfer-across-fresh-sessions-or-store-replacement
  (fx/with-replacement
    (fn [db replaced]
      (let [[context root child now] (example)
            {:keys [pool claim]} (api/execution-allocation context root child now)
            clock (constantly now)
            other (assoc (:recipient context) :session (random-uuid))]
        (is (= :reserved (api/reserve! db pool claim)))
        (is (anomaly/anomaly? (api/check-execution! db (assoc context :recipient other)
                                                    root (assoc child :holder other) clock)))
        (is (anomaly/anomaly? (api/check-execution! replaced context root child clock)))
        (is (empty? (store/entries (:ledger replaced))))
        (is (.tryAcquire (:gate db) Integer/MAX_VALUE))
        (is (anomaly/anomaly? (api/check-execution! db context root child clock)))))))

(deftest ^{:stratum 1} validate-before-deriving-a-claim
  (let [inputs (example)
        calls (atom 0)]
    (with-redefs [delegation/allocation (fn [& _] (swap! calls inc) :called)]
      (doseq [i (range (count inputs))]
        (is (nil? (apply api/execution-allocation (assoc inputs i nil)))))
      (is (zero? @calls))
      (is (= :called (apply api/execution-allocation inputs)))
      (is (= 1 @calls)))))
