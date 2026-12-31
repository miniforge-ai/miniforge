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
(ns ai.miniforge.sandbox-admission.restart-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.sandbox-admission.fixtures :as fx]
   [ai.miniforge.sandbox-admission.interface :as admission]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} page! [db]
  (admission/restart-page! db fx/tenant nil 8))

(defn- ^{:stratum 0} create! [db n]
  (:operation-id (admission/accept-create! db fx/context (assoc fx/request :key (str "orders_" n)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} restart! [open]
  (let [first-page #(admission/restart-page! (open) fx/tenant nil 2)
        before (:operation-id (admission/record-create! (open) fx/context fx/request))
        _ (is (uuid? before))
        _ (is (= {:operations []} (first-page)))
        ids (vec (sort-by str (mapv (partial create! (open)) [1 2 3])))
        page (first-page)
        after (:after page)
        rows (store/entries (:ledger (open)))]
    (is (every? uuid? ids))
    (is (some #{before} ids))
    (is (= {:operations (subvec ids 0 2) :after (second ids)} page))
    (is (= {:operations [(last ids)]} (admission/restart-page! (open) fx/tenant after 2)))
    (is (= {:operations []} (admission/restart-page! (open) fx/tenant (last ids) 2)))
    (is (= {:operations []} (admission/restart-page! (open) (random-uuid) nil 2)))
    (is (= {:operations ids} (page! (open))))
    (is (= page (first-page)))
    (is (= (set rows) (set (store/entries (:ledger (open))))))))

(defn- ^{:stratum 1} damaged! [kind open]
  (let [db (open)
        id (create! db 1)
        index [:sandbox/create-lookup fx/tenant id]
        record [:sandbox/standalone fx/tenant (:caller fx/context) :sandbox/create "orders_1"]
        ledger (:ledger db)
        bad (fx/instrument db store/write-entry! (fn [db k row]
                                                   (if (= record k) (assoc row :ledger/revision 2)
                                                       (store/confirm-entry! db k row))))]
    (is (anomaly/anomaly? (page! (fx/unconfirmed db))))
    (is (anomaly/anomaly? (page! bad)))
    (is (= {:operations [id]} (page! db)))
    (let [key (if (= kind :index) index record)
          entry (:ledger/entry (store/read-entry ledger key))]
      (is (= {:ledger/revision 2} (store/write-entry! ledger key 1 entry)))
      (is (anomaly/anomaly? (page! (open)))))))

(deftest ^{:stratum 1} test-refuse-substituted-pointer
  (fx/with-store
    (fn [open]
      (let [db (open)
            id (create! db 1)
            pointer {:caller (:caller fx/context) :key "orders_1"}
            k [:sandbox/create-lookup fx/tenant (random-uuid)]]
        (is (uuid? id))
        (is (= {:ledger/revision 1} (store/write-entry! (:ledger db) k nil pointer)))
        (is (anomaly/anomaly? (page! (open))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-reopen-by-tenant
  (fx/with-store restart!))

(deftest ^{:stratum 2} test-refuse-unconfirmed-page
  (doseq [kind [:index :record]] (fx/with-store (partial damaged! kind)))
  (fx/with-replacement
    (fn [db replacement]
      (is (uuid? (create! db 1)))
      (is (anomaly/anomaly? (page! replacement)))
      (doseq [limit [-1 0 1.5 nil]] (is (anomaly/anomaly? (admission/restart-page! db fx/tenant nil limit))))
      (is (anomaly/anomaly? (admission/restart-page! db fx/tenant "after" 1)))
      (is (anomaly/anomaly? (admission/restart-page! db "tenant" nil 1))))))

(comment (test-reopen-by-tenant))
