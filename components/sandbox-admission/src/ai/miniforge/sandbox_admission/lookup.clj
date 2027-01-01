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
(ns ai.miniforge.sandbox-admission.lookup
  "A durable reverse reference into immutable local create admissions."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.sandbox-admission.access :as access]
   [ai.miniforge.sandbox-admission.intent :as intent]
   [ai.miniforge.sandbox-admission.provision :as provision]
   [ai.miniforge.sandbox-admission.registry :as registry]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} pointer?
  (m/validator [:map {:closed true} [:caller intent/Reference]
                [:key [:and :string [:re #"\A[a-zA-Z0-9_-]{1,128}\z"]]]]))

(defn- ^{:stratum 0} address [context id]
  [:sandbox/create-lookup (get-in context [:principal :principal/tenant-id]) id])

(defn- ^{:stratum 0} located? [db k pointer]
  (let [before (store/read-entry db k)
        saved {:ledger/revision 1 :ledger/entry pointer}
        exact? #(and (= % saved) (= saved (store/confirm-entry! db k saved)))]
    (if (= store/absent before)
      (let [write (store/write-entry! db k nil pointer)]
        (or (= {:ledger/revision 1} write)
            (and (= :anomalies.agent-environment/ledger-conflict (anomaly/subtype write))
                 (exact? (store/read-entry db k)))))
      (exact? before))))

(defn- ^{:stratum 0} input-for [context id r]
  (cond
    (anomaly/anomaly? r) (registry/refusal :unavailable :unavailable)
    (and r (= id (:operation-id r)) (= (:actor r) (intent/actor context))
         (= (:revision r) (get-in context [:snapshot :revision]))
         (= (:mapping-revision r) (get-in context [:snapshot :mapping-revision]))
         (access/creatable? context r))
    (assoc (select-keys r [:operation-id :request :correlation]) :scope (provision/scope r))
    :else (registry/refusal :not-found :refused)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} candidate? [db tenant {:ledger/keys [key revision entry]}]
  (let [id (nth key 2 nil)]
    (when (and (= 3 (count key)) (uuid? id) (= 1 revision) (intent/plain? entry) (pointer? entry)
               (= {:ledger/entry entry :ledger/revision 1} (registry/confirmed-read! db key)))
      (let [k [:sandbox/standalone tenant (:caller entry) :sandbox/create (:key entry)]
            row (registry/confirmed-read! db k)
            record (:ledger/entry row)]
        (and (= 1 (:ledger/revision row)) (intent/plain? record) (access/intact? record)
             (= id (:operation-id record)) (= tenant (get-in record [:actor :tenant]))
             (= (:caller entry) (get-in record [:actor :caller]))
             (= (:key entry) (get-in record [:request :key])))))))

(defn- ^{:stratum 1} indexed! [db context id]
  ;; Check current read authority before a row-specific confirmation can reveal the operation.
  (anomaly/let-ok [{pointer :ledger/entry revision :ledger/revision :as index}
                   (store/read-entry db (address context id))]
    (when (and (= 1 revision) (pointer? pointer))
      (let [k (intent/key-for (assoc context :caller (:caller pointer)) pointer)]
        (anomaly/let-ok [{record :ledger/entry version :ledger/revision :as row} (store/read-entry db k)]
          (when (and (= 1 version) (= id (:operation-id record))
                     (= (:caller pointer) (get-in record [:actor :caller]))
                     (= (:key pointer) (get-in record [:request :key]))
                     (access/inspectable? context id record))
            (anomaly/let-ok [pointer-row (store/confirm-entry! db (address context id) index)
                             admission (store/confirm-entry! db k row)]
              (if (= [index row] [pointer-row admission]) record (registry/refusal :unavailable :unavailable)))))))))

(defn ^{:stratum 1} publish! [db context request {:keys [operation-id] :as result}]
  (if (and (uuid? operation-id)
           (located? db (address context operation-id) {:caller (:caller context) :key (:key request)}))
    result
    (registry/refusal :unavailable :unavailable)))

(defn ^{:stratum 1} facts! [db context request id]
  (let [index (registry/confirmed-read! db (address context id))
        row (registry/confirmed-read! db (intent/key-for context request))
        record (:ledger/entry row)]
    (if (and (= {:ledger/revision 1 :ledger/entry {:caller (:caller context) :key (:key request)}} index)
             (= 1 (:ledger/revision row))
             (= request (:request record)) (= id (:operation-id record))
             (access/readable? context record))
      (let [tenant (get-in record [:actor :tenant])
            ;; One name per admitted first position, independent of the retrying session.
            event-name (str "sandbox/1.0/" tenant "/" id "/1")]
        {:requested-at (:requested-at record)
         :facts {:operation id :tenant tenant :event (java.util.UUID/nameUUIDFromBytes (.getBytes event-name "UTF-8"))
                 :request (:task-id record) :digest (:digest record) :producer "controller"
                 :policy (str "policy-" (:mapping-revision record) "-relations-" (:revision record))}})
      (registry/refusal :unavailable :unavailable))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} view! [db context id]
  (anomaly/let-ok [record (indexed! db context id)]
    (when record (select-keys record [:operation-id :requested-at]))))

(defn ^{:stratum 2} provision-input! [db context id]
  (input-for context id (indexed! db context id)))

(defn ^{:stratum 2} review-input! [db context id]
  (let [record (indexed! db context id)
        basis (input-for context id record)]
    (when (= id (:operation-id basis))
      {:basis basis
       :current? (fn [fresh]
                   (and (intent/plain? fresh) (fn? (:checker fresh))
                        (= (dissoc context :checker) (dissoc fresh :checker))
                        (= basis (input-for fresh id record))))})))

(defn ^{:stratum 2} restart-page! [db tenant after limit]
  (let [rows (store/entries db)
        relevant? (fn [{k :ledger/key}]
                    (and (vector? k) (= :sandbox/create-lookup (first k)) (= tenant (second k))))
        indexes (when (vector? rows) (filterv relevant? rows))
        id #(nth (:ledger/key %) 2 nil)]
    (if (and indexes (every? (comp uuid? id) indexes)
             (= (count indexes) (count (into #{} (map id) indexes))))
      (let [ordered (sort-by (comp str id) indexes)
            restarts (if after (drop-while #(not (pos? (compare (str (id %)) (str after)))) ordered) ordered)
            page (vec (take limit restarts))]
        (if (every? (partial candidate? db tenant) page)
          (cond-> {:operations (mapv id page)}
            (seq (drop limit restarts)) (assoc :after (id (peek page))))
          (registry/refusal :unavailable :unavailable)))
      (registry/refusal :unavailable :unavailable))))
