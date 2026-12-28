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
(ns ai.miniforge.sandbox-admission.lookup-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.sandbox-admission.fixtures :as fx :refer [context request with-store]]
   [ai.miniforge.sandbox-admission.interface :as admission]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} read-after-restart
  (with-store
    (fn [open]
      (let [accept #(admission/accept-create! (open) context %)
            result (accept request)
            id (:operation-id result)
            reader (-> context (dissoc :targets) (assoc :session (random-uuid) :snapshot (fx/snapshot ["status"])))
            visible? #(true? (admission/readable-create? (open) %1 %2))
            other (random-uuid)
            different (-> reader (assoc-in [:principal :principal/id] other)
                          (assoc-in [:snapshot :controllers] {other (random-uuid)}))]
        (is (uuid? id))
        (is (= result (admission/record-create! (open) context request)))
        (is (= result (admission/accept-create! (open) reader request)))
        (is (= :conflict (:anomaly/type (accept (assoc request :plan-ref "changed")))))
        (is (visible? reader id))
        (is (not (visible? reader (random-uuid))))
        (is (not (visible? reader (str id))))
        (is (not (visible? (assoc reader :snapshot (fx/snapshot [])) id)))
        (is (not (visible? different id)))
        (let [seen (atom nil)
              inspect (assoc different :checker (fn [& inputs] (reset! seen inputs) :allow))]
          (is (visible? inspect id))
          (is (anomaly/anomaly? (admission/create-facts! (open) inspect request id)))
          (is (= [(:snapshot different) (:principal different) :sandbox/read
                  {:tenant fx/tenant :project fx/project :kind :sandbox/operation
                   :id id :creator [:tenant fx/person]}] @seen))
          (is (not (visible? (assoc-in inspect [:principal :principal/tenant-id] (random-uuid)) id))))
        (is (= 2 (count (store/entries (:ledger (open))))))))))

(deftest ^{:stratum 0} lost-index-acknowledgement
  (with-store
    (fn [open]
      (let [original (admission/record-create! (open) context request)
            id (:operation-id original)
            write (fn [& args]
                    (apply store/write-entry! args)
                    (anomaly/anomaly :unavailable "private" {}))
            db (fx/instrument (open) write store/confirm-entry!)
            accept #(admission/accept-create! % context request)]
        (is (not (true? (admission/readable-create? (open) context id))))
        (is (= :unavailable (:anomaly/type (accept db))))
        (is (anomaly/anomaly? (accept (fx/unconfirmed (open)))))
        (is (not (true? (admission/readable-create? (fx/unconfirmed (open)) context id))))
        (is (= original (accept (open))))
        (is (true? (admission/readable-create? (open) context id)))
        (is (= 2 (count (store/entries (:ledger (open))))))))))

(deftest ^{:stratum 0} never-retarget-an-index
  (with-store
    (fn [open]
      (let [accept #(admission/accept-create! % context request)
            id (:operation-id (accept (open)))
            other (assoc request :key "orders_2")
            second-id (:operation-id (admission/accept-create! (open) context other))
            k [:sandbox/create-lookup fx/tenant id]
            pointer {:caller (:caller context) :key (:key other)}
            redirect (fn [db key]
                       (if (= key k)
                         {:ledger/entry pointer :ledger/revision 1}
                         (store/read-entry db key)))
            injected (fx/instrument (assoc (open) :read! redirect) store/write-entry! (fn [_ _ row] row))]
        (is (not= id second-id))
        (is (false? (admission/readable-create? injected context id)))
        (is (anomaly/anomaly? (admission/create-facts! injected context request id)))
        (is (= :unavailable (:anomaly/type (accept injected))))
        (is (= {:ledger/revision 2} (store/write-entry! (:ledger (open)) k 1 pointer)))
        (is (false? (admission/readable-create? (open) context id)))
        (is (true? (admission/readable-create? (open) context second-id)))
        (is (= :unavailable (:anomaly/type (accept (open)))))
        (is (= 4 (count (store/entries (:ledger (open))))))))))

(deftest ^{:stratum 0} competing-publishers
  (with-store
    (fn [open]
      (let [original (admission/record-create! (open) context request)
            {:keys [results conflicts]} (fx/race open #(admission/accept-create! %1 context %2) [request request])]
        (is (= 1 conflicts))
        (is (= [original original] results))
        (is (= 2 (count (store/entries (:ledger (open))))))))))

(deftest ^{:stratum 0} confirmation-at-both-keys
  (fx/with-replacement
    (fn [db replacement]
      (let [result (admission/accept-create! db context request)
            id (:operation-id result)
            visible? #(admission/readable-create? % context id)]
        (is (true? (visible? db)))
        (is (false? (visible? replacement)))
        (is (= :not-found (:anomaly/type (admission/provision-input! db context (random-uuid)))))
        (is (= id (:operation-id (admission/provision-input! db context id))))
        (doseq [domain [:sandbox/standalone :sandbox/create-lookup]]
          (let [confirm (fn [backing k row]
                          (if (= domain (first k))
                            (anomaly/anomaly :fault "private" {})
                            (store/confirm-entry! backing k row)))
                broken (fx/instrument db store/write-entry! confirm)]
            (is (false? (visible? broken)))
            (let [failure (admission/provision-input! broken context id)]
              (is (= :unavailable (:anomaly/type failure)))
              (is (not (re-find #"private" (pr-str failure)))))
            (is (anomaly/anomaly? (admission/create-facts! broken context request id)))
            (is (= :unavailable (:anomaly/type (admission/accept-create! broken context request))))))
        (is (= result (admission/accept-create! db context request)))))))

(deftest ^{:stratum 0} malformed-map-keys
  (let [bad (sorted-map "foreign" 1)]
    (doseq [ctx [bad (assoc context :principal bad) (assoc context :snapshot bad)]]
      (is (false? (admission/readable-create? {} ctx (random-uuid))))
      (is (anomaly/anomaly? (admission/accept-create! {} ctx request))))
    (is (anomaly/anomaly? (admission/accept-create! {} context bad)))))

(deftest ^{:stratum 0} refuse-rewritten-admissions
  (doseq [publish? [false true]]
    (with-store
      (fn [open]
        (let [save! (if publish? admission/accept-create! admission/record-create!)
              id (:operation-id (save! (open) context request))
              db (:ledger (open))
              key [:sandbox/standalone fx/tenant (:caller context) :sandbox/create (:key request)]
              row (store/read-entry db key)]
          (is (uuid? id))
          (is (= {:ledger/revision 2} (store/write-entry! db key 1 (:ledger/entry row))))
          (is (false? (admission/readable-create? (open) context id)))
          (is (= :not-found (:anomaly/type (admission/accept-create! (open) context request))))
          (is (= :not-found (:anomaly/type (admission/record-create! (open) context request))))
          (is (anomaly/anomaly? (admission/create-facts! (open) context request id)))
          (is (= (if publish? 2 1) (count (store/entries db)))))))))

(deftest ^{:stratum 0} recover-first-observation
  (with-store
    (fn [open]
      (let [now (java.time.Instant/parse "2026-12-27T10:00:00Z")
            origin (assoc-in (assoc context :requested-at now) [:snapshot :revision] 7)
            accepted (admission/record-create! (open) origin request)
            id (:operation-id accepted)
            k [:sandbox/standalone fx/tenant (:caller origin) :sandbox/create (:key request)]
            row (:ledger/entry (store/read-entry (:ledger (open)) k))
            retry (-> context (dissoc :targets) (assoc :session (random-uuid) :snapshot (fx/snapshot ["status"])))
            read! #(admission/create-facts! (open) retry request id)]
        (is (anomaly/anomaly? (read!)))
        (is (= accepted (admission/accept-create! (open) retry request)))
        (let [facts (read!)]
          (is (uuid? (:event facts)))
          (is (= {:facts facts :requested-at (str now)} (admission/create-observation! (open) retry request id)))
          (is (= {:operation id :tenant fx/tenant :request (:task-id row)
                  :digest (:digest row) :producer "controller" :policy "policy-1-relations-7"}
                 (dissoc facts :event)))
          (is (= facts (admission/create-facts! (open) origin request id)))
          (doseq [[db actor intent op] [[(open) retry request (random-uuid)]
                                        [(open) retry (assoc request :plan-ref "other") id]
                                        [(open) (assoc retry :caller "other") request id]
                                        [(fx/unconfirmed (open)) retry request id]
                                        [(open) (assoc retry :snapshot (fx/snapshot [])) request id]
                                        [(open) retry request (str id)]
                                        [(open) retry (sorted-map "foreign" "") id]]]
            (is (anomaly/anomaly? (admission/create-facts! db actor intent op))))
          (let [other (assoc request :key "orders_2")
                result (admission/accept-create! (open) context other)]
            (is (not= (:event facts) (:event (admission/create-facts! (open) context other (:operation-id result))))))
          (is (= facts (read!))))))))

(deftest ^{:stratum 0} recover-only-the-original-provision-scope
  (with-store
    (fn [open]
      (let [id (:operation-id (admission/record-create! (open) context request))
            load! #(admission/provision-input! (open) % id)
            reader (assoc context :session (random-uuid))]
        (is (anomaly/anomaly? (load! context)))
        (is (= {:operation-id id} (admission/accept-create! (open) context request)))
        (let [second-id (:operation-id (admission/accept-create! (open) context (assoc request :key "second")))
              db (:ledger (open))
              k [:sandbox/standalone fx/tenant (:caller context) :sandbox/create (:key request)]
              record (:ledger/entry (store/read-entry db k))
              recovered (load! context)]
          (is (= {:operation-id id :request request :correlation (:correlation record)
                  :scope {:environment/tenant-id fx/tenant
                          :environment/run-id (:environment-run record)
                          :environment/task-id (:environment-task record)}} recovered))
          (is (not= (:scope recovered) (:scope (admission/provision-input! (open) context second-id))))
          (is (= recovered (load! context)))
          (is (true? (admission/readable-create? (open) reader id)))
          (doseq [ctx [reader (assoc context :caller "different")
                       (assoc context :snapshot (fx/snapshot ["status"]))
                       (update-in context [:snapshot :revision] inc)
                       (update-in context [:snapshot :mapping-revision] inc)
                       (assoc-in context [:targets :plan :plan-ref] "other")]]
            (is (= :not-found (:anomaly/type (load! ctx)))))
          (is (= 4 (count (store/entries db))))
          (is (= {:ledger/revision 2} (store/write-entry! db k 1 record)))
          (is (anomaly/anomaly? (load! context))))))))

(deftest ^{:stratum 0} require-both-durable-records-for-provision-input
  (fx/with-replacement
    (fn [db replacement]
      (let [id (:operation-id (admission/accept-create! db context request))
            load! #(admission/provision-input! % context id)]
        (is (= request (:request (load! db))))
        (is (anomaly/anomaly? (load! replacement)))
        (doseq [domain [:sandbox/standalone :sandbox/create-lookup]]
          (let [confirm (fn [backing k row]
                          (if (= domain (first k))
                            (anomaly/anomaly :fault "private" {})
                            (store/confirm-entry! backing k row)))]
            (is (anomaly/anomaly? (load! (fx/instrument db store/write-entry! confirm))))))
        (is (anomaly/anomaly? (admission/provision-input! db context (str id))))))))
