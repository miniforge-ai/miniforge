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
(ns ai.miniforge.sandbox-admission.intent-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.relation-checker.interface :as checker]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.sandbox-admission.fixtures :as fx :refer [context instrument race request snapshot unconfirmed with-store]]
   [ai.miniforge.sandbox-admission.interface :as admission]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defrecord ^{:stratum 0} WireRequest [key version plan-ref plan-digest])

(deftest ^{:stratum 0} read-only-retry-after-restart
  (with-store
    (fn [open]
      (let [ordered #(update-in % [:snapshot :controllers] (partial into (sorted-map)))
            result (admission/record-create! (open) (ordered context) request)
            {:ledger/keys [entry revision]} (first (store/entries (:ledger (open))))
            reader (assoc context :snapshot (snapshot ["status"]))
            oversized (update-in context [:snapshot :controllers] into (map #(vector % fx/person) (range 40)))
            retry #(admission/record-create! (open) %1 %2)]
        (is (and (uuid? (:operation-id result)) (= #{:operation-id} (set (keys result)))))
        (is (= [:sandbox/standalone :queued fx/objects] ((juxt :domain :phase :objects) entry)))
        (is (not-any? #(contains? entry %) [:workflow :grant :signed-identity]))
        (is (= 4 (count (set (map entry [:operation-id :task-id :environment-run :environment-task])))))
        (is (= result (retry (dissoc (ordered reader) :targets) (into (sorted-map) request))))
        (let [changed (assoc request :plan-ref "different") revoked (assoc reader :snapshot (snapshot []))]
          (is (= :conflict (:anomaly/type (retry reader changed))))
          (is (= :not-found (:anomaly/type (admission/record-create! (unconfirmed (open)) revoked request))))
          (is (anomaly/anomaly? (retry (assoc-in reader [:snapshot :controllers] (sorted-map "x" fx/person)) request)))
          (doseq [ctx [revoked oversized (assoc-in context [:snapshot :controllers] {})] req [changed request (assoc request :key "unused")]]
            (is (= :not-found (:anomaly/type (retry ctx req)))))
          (is (= (dissoc (retry revoked request) :anomaly/at)
                 (dissoc (retry revoked (assoc request :key "unused")) :anomaly/at))))
        (let [reconnected (assoc reader :session (random-uuid)) impostor (random-uuid)
              changed (-> reconnected
                          (assoc-in [:principal :principal/id] impostor)
                          (assoc-in [:snapshot :controllers] {impostor fx/person}))]
          (is (= result (retry reconnected request)))
          (is (anomaly/anomaly? (retry changed request)))
          (is (anomaly/anomaly? (retry (assoc reconnected :snapshot (snapshot [])) request)))
          (is (= (:session context) (get-in (first (store/entries (:ledger (open)))) [:ledger/entry :actor :session]))))
        (is (anomaly/anomaly? (retry (assoc context :snapshot (snapshot ["create"])) request)))
        (is (= 1 revision (:ledger/revision (first (store/entries (:ledger (open)))))))))))

(deftest ^{:stratum 0} concurrent-same-key
  (doseq [confirm? [true false]]
    (with-store
      (fn [open]
        (let [connect (if confirm? open #(unconfirmed (open)))
              {:keys [results conflicts]} (race connect #(admission/record-create! %1 context %2) [request request])]
          (is (= 1 conflicts))
          (is (= 1 (count (store/entries (:ledger (open))))))
          (is (= (if confirm? 2 1) (count (filter #(uuid? (:operation-id %)) results))))
          (if confirm?
            (is (apply = results))
            (is (= [:unavailable] (keep :anomaly/type results)))))))))

(deftest ^{:stratum 0} hide-read-failures-before-and-after-conflict
  (with-store
    (fn [open]
      (doseq [race? [false true] lost? [false true] failure [:fault :unavailable :timeout :decode]]
        (let [writes (atom 0) pin (atom (:expected (open)))
              read! (fn [& _]
                      (if (and race? (zero? @writes)) store/absent
                          (do (when lost? (reset! pin nil))
                              (anomaly/anomaly (if (= :decode failure) :unavailable failure) "Private"
                                               {:ledger/operation failure :ledger/path "secret"}))))
              write! (fn [& _] (swap! writes inc)
                       (anomaly/sub-anomaly :conflict :anomalies.agent-environment/ledger-conflict "Race" {}))
              db (instrument (assoc (open) :read! read! :pin pin) write! store/confirm-entry!)
              result (admission/record-create! db context request)]
          (is (= [(if (or lost? (#{:unavailable :timeout} failure)) :unavailable :not-found) {}]
                 ((juxt :anomaly/type :anomaly/data) result)))
          (is (= (if race? 1 0) @writes)))))))

(deftest ^{:stratum 0} lost-write-acknowledgment
  (with-store
    (fn [open]
      (let [{:keys [gate] :as backing} (open)
            lost (instrument backing
                             (fn [& args]
                               (is (false? (.tryAcquire gate Integer/MAX_VALUE)))
                               (anomaly/let-ok [_ (apply store/write-entry! args)]
                                 (anomaly/anomaly :timeout "No reply" {})))
                             store/confirm-entry!)
            initial (admission/record-create! lost context request)
            after (admission/record-create! (open) (dissoc context :targets) request)
            records (store/entries (:ledger (open)))]
        (is (anomaly/anomaly? initial))
        (is (anomaly/anomaly? (admission/record-create! (unconfirmed backing) context request)))
        (is (uuid? (:operation-id after)))
        (is (= 1 (count records)))
        (is (= (:operation-id after) (get-in records [0 :ledger/entry :operation-id])))
        (is (= 1 (get-in records [0 :ledger/revision])))
        (is (.tryAcquire gate Integer/MAX_VALUE))
        (is (= :unavailable (:anomaly/type (admission/record-create! (open) context request))))))))

(deftest ^{:stratum 0} refuse-missing-ephemeral-or-partial-storage
  (let [partial-store (reify store/DurableLedger (durable? [_] true)
                             store/ConfirmEntry (confirm-entry! [_ _ row] row))]
    (doseq [backend [nil (ledger/memory-ledger) partial-store]
            :let [db {:ledger backend :expected {:ledger/kind :file} :gate (java.util.concurrent.Semaphore. 1)}]]
      (is (= :invalid-input (:anomaly/type (admission/record-create! db context request)))))))

(deftest ^{:stratum 0} authoritative-creators
  (with-store
    (fn [open]
      (let [policy (-> fx/policy
                       (update-in [:sets [:orders/plan 1]] assoc :allow #{} :own #{:sandbox/plan})
                       (update-in [:sets [:orders/use 1]] assoc :allow #{} :own #{:sandbox/use}))
            owner (-> context
                      (assoc :checker (checker/activate policy))
                      (assoc-in [:targets :definition :creator] [:tenant fx/person])
                      (assoc-in [:targets :dataset :creator] [:tenant fx/person]))
            create #(admission/record-create! (open) % request)]
        (doseq [k [:definition :dataset]]
          (is (anomaly/anomaly? (create (assoc-in owner [:targets k :id] (random-uuid)))))
          (is (anomaly/anomaly? (create (assoc-in owner [:targets k :creator] [:tenant (random-uuid)])))))
        (is (uuid? (:operation-id (create owner))))
        (let [revoked (assoc owner :snapshot (snapshot []))]
          (is (= :not-found (:anomaly/type (admission/record-create! (unconfirmed (open)) revoked request)))))))))

(deftest ^{:stratum 0} replay-checks-generated-identifiers
  (with-store
    (fn [open]
      (let [db (open) created (admission/record-create! db context request)
            response #(dissoc (admission/record-create! (open) %1 %2) :anomaly/at)
            revoked (assoc context :snapshot (snapshot [])) other (assoc request :key "unused")
            {:ledger/keys [key revision entry] :as row} (first (store/entries (:ledger db)))
            private! (fn [& _] (anomaly/anomaly :fault "Private" {:path "secret"}))
            check #(admission/record-create! (instrument (assoc db :read! %1) private! private!) context %2)]
        (is (uuid? (:operation-id created)))
        (is (= (response revoked request) (dissoc (check (constantly row) other) :anomaly/at)))
        (doseq [req [request other]]
          (is (= [:unavailable {}] ((juxt :anomaly/type :anomaly/data) (check store/read-entry req)))))
        (is (= 2 (:ledger/revision (store/write-entry! (:ledger db) key revision (assoc entry :operation-id (random-uuid))))))
        (is (= :not-found (:anomaly/type (response context request))))
        (is (= (response revoked request) (response revoked other)))))))

(deftest ^{:stratum 0} never-adopt-a-replacement-store
  (fx/with-replacement
    (fn [original swapped]
      (is (uuid? (:operation-id (admission/record-create! original context request))))
      (doseq [invalid [(:ledger original) (dissoc original :expected) (dissoc original :gate)]]
        (is (anomaly/anomaly? (admission/record-create! invalid context request))))
      (is (= :anomalies.agent-environment/ledger-unavailable
             (anomaly/subtype (admission/record-create! swapped context request))))
      (is (empty? (store/entries (:ledger swapped)))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} no-operation-without-authority
  (with-store
    (fn [open]
      (let [db (open)]
        (doseq [bad [(map->WireRequest request) (update request :plan-ref #(StringBuilder. ^String %))
                     (update request :key #(StringBuilder. ^String %)) (assoc request :key "") (assoc request :attempt 1)
                     (assoc request :version "2.0") (assoc request :workflow {}) (assoc request :plan-digest "malformed")
                     (dissoc request :plan-ref) (assoc request :project (random-uuid))]]
          (is (= :invalid-input (:anomaly/type (admission/record-create! db context bad)))))
        (doseq [bad [(assoc request :plan-ref "other") (assoc request :key "second" :plan-digest (apply str (repeat 64 "b")))]]
          (is (= :not-found (:anomaly/type (admission/record-create! db context bad)))))
        (is (anomaly/anomaly? (admission/record-create! db (update-in context [:targets :plan] dissoc :project) request)))
        (doseq [k [:project :definition :dataset]]
          (is (anomaly/anomaly? (admission/record-create! db (assoc-in context [:targets :plan k] (random-uuid)) request))))
        (doseq [names [["status"] ["plan" "use" "status"] ["create" "use" "status"]
                       ["create" "plan" "status"] ["create" "plan" "use"]]]
          (is (anomaly/anomaly? (admission/record-create! db (assoc context :snapshot (snapshot names)) request))))
        (doseq [bad [(assoc context :grant {}) (dissoc context :session)
                     (assoc-in context [:snapshot :revision] (float 1.2))
                     (assoc-in context [:snapshot :mapping-revision] (Object.))
                     (assoc-in context [:snapshot :controllers fx/actor] (Object.))
                     (assoc-in context [:principal :principal/kind] :agent-instance)
                     (assoc-in context [:principal :principal/tenant-id] (random-uuid))]]
          (is (anomaly/anomaly? (admission/record-create! db bad request))))
        (is (empty? (store/entries (:ledger db))))))))
