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
(ns ai.miniforge.sandbox-admission.fixtures
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.ledger-store.interface.protocol :as store]
   [ai.miniforge.relation-checker.interface :as checker])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} tenant (random-uuid))

(def ^{:stratum 0} project (random-uuid))

(def ^{:stratum 0} person (random-uuid))

(def ^{:stratum 0} actor (random-uuid))

(def ^{:stratum 0} issuer "example.invalid")

(defn ^{:stratum 0} role [kind action]
  {:kind kind :includes #{} :deny #{} :own #{} :allow #{action}})

(defn ^{:stratum 0} with-store [check]
  (let [dir (.toFile (Files/createTempDirectory "sandbox-create-" (make-array FileAttribute 0)))]
    (try
      (let [open #(ledger/file-ledger (str dir))
            expected (store/store-identity! (open) true)
            gate (java.util.concurrent.Semaphore. Integer/MAX_VALUE)]
        (check #(hash-map :ledger (open) :expected expected :gate gate)))
      (finally (doseq [f (reverse (file-seq dir))] (Files/delete (.toPath f)))))))

(defn ^{:stratum 0} instrument [db write confirm]
  (let [backing (:ledger db)]
    (assoc db :ledger
           (reify
             store/PinnedStore
             (store-identity! [_ _] (if-let [pin (:pin db)] @pin (store/store-identity! backing false)))
             (probe-pinned! [_] (store/probe-pinned! backing))
             store/DurableLedger
             (durable? [_] true)
             store/LedgerStore
             (entries [_] (store/entries backing))
             (read-entry [_ k] ((:read! db store/read-entry) backing k))
             (write-entry! [_ k revision entry] (write backing k revision entry))
             store/ConfirmEntry
             (confirm-entry! [_ k row] (confirm backing k row))))))

(def ^{:stratum 0} request
  {:key "orders_1" :version "1.0" :plan-ref "orders" :plan-digest (apply str (repeat 64 "a"))})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} with-replacement [check]
  (with-store
    (fn [open]
      (let [db (open)]
        (with-store #(check db (assoc db :ledger (:ledger (%)))))))))

(defn ^{:stratum 1} unconfirmed [db]
  (instrument db store/write-entry! (fn [& _] (anomaly/anomaly :unavailable "No sync" {}))))

(defn ^{:stratum 1} race [open f inputs]
  (let [arrivals (atom 0)
        ready (promise)
        conflicts (atom 0)
        write (fn [& args]
                (when (= 2 (swap! arrivals inc)) (deliver ready true))
                (if (deref ready 10000 false)
                  (let [result (apply store/write-entry! args)]
                    (when (= :anomalies.agent-environment/ledger-conflict (anomaly/subtype result))
                      (swap! conflicts inc))
                    result)
                  (anomaly/anomaly :timeout "Writer missing" {})))
        jobs (mapv #(future (f (instrument (open) write store/confirm-entry!) %)) inputs)]
    {:results (mapv deref jobs) :conflicts @conflicts}))

(def ^{:stratum 1} principal
  {:principal/kind :human :principal/id actor :principal/tenant-id tenant :principal/display-name "Example"})

(def ^{:stratum 1} objects {:project project :definition (random-uuid) :dataset (random-uuid)})

(def ^{:stratum 1} policy
  {:revision 1 :limits {:depth 1 :fan-out 8 :work 32}
   :sets {[:orders/create 1] (role :sandbox/project :sandbox/create)
          [:orders/plan 1] (role :sandbox/definition :sandbox/plan)
          [:orders/use 1] (role :sandbox/dataset :sandbox/use)
          [:orders/status 1] (assoc (role :sandbox/operation :sandbox/read) :allow #{} :own #{:sandbox/read})}
   :bindings (into {} (for [name ["create" "plan" "use" "status"]]
                        [[tenant issuer name] [{:project project :set [(keyword "orders" name) 1]}]]))})

(defn ^{:stratum 1} snapshot [names]
  {:tenant tenant :revision 1 :mapping-revision 1 :controllers {actor person}
   :assignments {[:tenant person] (set (map #(vector issuer %) names))}})

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} context
  {:principal principal :session (random-uuid) :caller "operator"
   :targets (into {:plan (merge objects (dissoc request :version :key))}
                  (for [k [:project :definition :dataset]]
                    [k {:tenant tenant :project project :kind (keyword "sandbox" (name k)) :id (objects k)}]))
   :checker (checker/activate policy) :snapshot (snapshot ["create" "plan" "use" "status"])})
