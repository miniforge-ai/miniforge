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
(ns ai.miniforge.etl.qualification.record-outcomes-service
  "The fake service the record outcomes gate publishes to, and the
   validators it checks records with. The service is an atom that keeps the
   ids of the records in the :requests it got, and how often it has :taken
   each record, so nothing leaves this process."
  (:require
   [ai.miniforge.connector.interface :as conn]
   [ai.miniforge.data-quality.interface :as dq]
   [ai.miniforge.etl.registry :as registry]
   [ai.miniforge.pipeline-config.interface :as pc]
   [clojure.edn :as edn])
  (:import
   (java.util.concurrent TimeoutException)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} break-receipts
  "`receipts` with the first record's broken as `fault` says."
  [fault [{:receipt/keys [record-id] :as one} & others :as receipts]]
  (case fault
    :malformed     (cons (assoc one :receipt/status :maybe) others)
    :contradictory (cons (conn/receipt record-id :failed) receipts)
    :duplicate     (cons one receipts)
    :missing       others
    receipts))

(defn- ^{:stratum 0} take-records
  "The service's state after a request to write the records `ids`, of which
   it does not take those `answers` says failed."
  [service answers ids]
  (let [taken (remove (comp #{:failed} answers) ids)]
    (-> service
        (update :requests conj (vec ids))
        (update :taken #(merge-with + % (zipmap taken (repeat 1)))))))

(defn- ^{:stratum 0} accept [_record] {:valid? true})

(defn- ^{:stratum 0} time-out [_record]
  (throw (TimeoutException. "no answer from the validator")))

(defn- ^{:stratum 0} parse-answer
  "The verdict a validator's unreadable answer gives: none, as reading it
   throws."
  [{:keys [id]}]
  {:valid? (edn/read-string (str "{:answer-for " id))})

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private validators
  {:accepts     accept
   :times-out   time-out
   :parse-error parse-answer})

(defrecord ^{:stratum 1} ServiceSink [service answers fault]
  conn/Connector
  (connect [_ _config _auth]
    {:connection/handle "service" :connector/status :connected})
  (close [_ _handle]
    {:connector/status :closed})

  conn/SinkConnector
  (publish [_ _handle _schema-name records _opts]
    (let [ids      (mapv :id records)
          receipts (map #(conn/receipt % (get answers % :acknowledged)) ids)]
      (swap! service take-records answers ids)
      (conn/publish-result (break-receipts fault receipts)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} with-service
  "Call `f` while the runner's connector registry also has the type
   :gate-service, a sink that writes to `service` and answers as `fixture`
   says, and its rule registry the gate's validators."
  [service {:fixture/keys [answers receipts]} f]
  (let [connectors (registry/build-registry)
        types      (conj (registry/supported-types) :gate-service)
        rules      (pc/create-rule-registry)
        sink       #(->ServiceSink service (or answers {}) receipts)]
    (pc/register-connector! connectors :gate-service sink {:connector/type :sink})
    (run! (fn [[id check]] (pc/register-rule! rules id (dq/custom-rule id check))) validators)
    (with-redefs [registry/supported-types (constantly types)
                  registry/build-registry  (constantly connectors)
                  pc/create-rule-registry  (constantly rules)]
      (f))))

(comment
  (take-records {:requests [] :taken {}} {"b" :failed} ["a" "b"]))
