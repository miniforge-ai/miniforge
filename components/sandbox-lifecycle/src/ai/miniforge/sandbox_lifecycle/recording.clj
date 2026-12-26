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
(ns ai.miniforge.sandbox-lifecycle.recording
  "Record the operation snapshot and observation together under one ledger key.
   The caller holds current authority, provides a pinned store and owns clock,
   projection and transition checks."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.messages.interface :as messages]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-lifecycle.window :as window]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} projection?
  (m/validator
   [:and [:fn #(and (map? %) (not (record? %)) (not (sorted? %)))]
    [:map {:closed true}
     [:state [:and :string [:re #"\A[a-z][a-z0-9-]{0,63}\z"]]]
     [:environmentId {:optional true} [:and :string [:re #"\A[A-Za-z0-9_-]{1,256}\z"]]]]]))

(defn- ^{:stratum 0} key-for [scope]
  [:sandbox/replay-v1 (get scope "tenantId") (get scope "operationId") (get scope "version")])

(def ^{:private true :stratum 0} refuse
  (let [translate (messages/create-translator "config/sandbox-lifecycle/messages/audit.edn" :sandbox-lifecycle/messages)]
    (fn [] (anomaly/anomaly :conflict (translate :unavailable) {}))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} intact? [custody scope {:ledger/keys [revision entry]}]
  (and (pos-int? revision) (map? entry) (not (sorted? entry))
       (= #{:signature :state :projection} (set (keys entry)))
       (map? (:state entry)) (not (sorted? (:state entry)))
       (map? (:signature entry)) (not (sorted? (:signature entry)))
       (= #{:signature/key-id :signature/value} (set (keys (:signature entry))))
       (not (sorted? (get-in entry [:state :scope])))
       (= scope (get-in entry [:state :scope]))
       (projection? (:projection entry))
       (pos-int? (get-in entry [:state :revision]))
       (signing/signed? custody [:sandbox/record-v1 revision (dissoc entry :signature)] (:signature entry))))

(defn- ^{:stratum 1} write! [db custody scope row value]
  (let [k (key-for scope)
        revision (inc (or (:ledger/revision row) 0))]
    (anomaly/let-ok [signature (signing/sign custody [:sandbox/record-v1 revision value])
                     entry (assoc value :signature signature)]
      (if (= row store/absent)
        (store/write-entry! db k nil entry)
        (store/replace-entry! db k row entry)))))

(defn- ^{:stratum 1} confirm! [db scope row]
  (anomaly/let-ok [confirmed (store/confirm-entry! db (key-for scope) row)]
    (if (= row confirmed) row (refuse))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} load! [db custody scope]
  (let [k (key-for scope)]
    (anomaly/let-ok [row (store/read-entry db k)]
      (cond
        (= row store/absent) row
        (intact? custody scope row) (confirm! db scope row)
        :else (refuse)))))

(defn ^{:stratum 2} save! [db custody scope row event projection]
  (let [fresh? (= store/absent row)]
    (if (and (projection? projection) (or fresh? (intact? custody scope row)))
      (let [before (if fresh? (window/open scope) (get-in row [:ledger/entry :state]))
            after (window/append before event)
            prior (get-in row [:ledger/entry :projection])
            changed? (not= projection prior)]
        (cond
          (nil? after) (refuse)
          (= before after)
          (if changed?
            (refuse)
            (anomaly/let-ok [confirmed (confirm! db scope row)]
              (select-keys confirmed [:ledger/revision])))
          (not= (:environmentId projection) (get event "environmentId")) (refuse)
          (and (:environmentId prior) (not= (:environmentId prior) (:environmentId projection))) (refuse)
          :else
          (write! db custody scope row {:state (cond-> after changed? (update :revision inc))
                                        :projection projection})))
      (refuse))))

(defn ^{:stratum 2} expire! [db custody scope row now controls]
  (if (intact? custody scope row)
    (let [{:keys [state projection]} (:ledger/entry row)
          remaining (window/expire state now controls)]
      (if (= remaining state)
        (anomaly/let-ok [confirmed (confirm! db scope row)]
          (select-keys confirmed [:ledger/revision]))
        (write! db custody scope row {:state remaining :projection projection})))
    (refuse)))
