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
   each record, so nothing leaves this process. It refuses a request whose
   :publish/record-ids are not the ids of its records."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.connector.interface :as conn]
   [ai.miniforge.data-quality.interface :as dq]
   [ai.miniforge.etl.registry :as registry]
   [ai.miniforge.pipeline-config.interface :as pc]
   [clojure.edn :as edn])
  (:import
   (java.util.concurrent TimeoutException)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private ids-differ
  "What the service says of a request whose ids are not its records'."
  "the ids given beside the records are not the ids of those records")

(defn- ^{:stratum 0} receipts-for
  "One receipt for each of `ids`, as `answers` says, with the first
   record's broken as `fault` says."
  [answers fault ids]
  (let [[one & others :as sound] (map #(conn/receipt % (get answers % :acknowledged)) ids)]
    (case fault
      :malformed     (cons (assoc one :receipt/status :maybe) others)
      :contradictory (cons (conn/receipt (first ids) :failed) sound)
      :duplicate     (cons one sound)
      :missing       others
      sound)))

(defn ^{:stratum 0} new-service
  "A service that has got no request."
  []
  (atom {:requests [] :taken {}}))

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
  "The gate's custom rules, by the id a fixture names."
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
  (publish [_ _handle _schema-name records opts]
    (let [ids   (mapv :id records)
          given (:publish/record-ids opts)]
      (if (= ids given)
        (do (swap! service take-records answers ids)
            (conn/publish-result (receipts-for answers fault ids)))
        (anomaly/anomaly :invalid-input ids-differ {:record/ids ids :publish/record-ids given})))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} with-service
  "Call `f` while the runner's connector registry also has the type
   :gate-service, a sink that writes to `service` and answers as `fixture`
   says, and its rule registry the gate's validators."
  [service {:fixture/keys [answers receipts] :or {answers {}}} f]
  (let [connectors (registry/build-registry)
        types      (conj (registry/supported-types) :gate-service)
        rules      (pc/create-rule-registry)
        sink       #(->ServiceSink service answers receipts)]
    (pc/register-connector! connectors :gate-service sink {:connector/type :sink})
    (doseq [[id check] validators]
      (pc/register-rule! rules id (dq/custom-rule id check)))
    (with-redefs [registry/supported-types (constantly types)
                  registry/build-registry  (constantly connectors)
                  pc/create-rule-registry  (constantly rules)]
      (f))))

(comment
  (take-records @(new-service) {"b" :failed} ["a" "b"]))
