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
(ns ai.miniforge.connector.receipt
  "What a sink says became of each record it was given, and the check that
   its answer accounts for every one of them."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.connector.messages :as msg]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Receipt
  "One record's receipt. :acknowledged: the sink holds the record. :failed:
   it does not. :unknown: the sink cannot say, as when its own call timed
   out."
  [:map
   [:receipt/record-id [:string {:min 1}]]
   [:receipt/status [:enum :acknowledged :failed :unknown]]
   [:receipt/error {:optional true} :string]])

(defn ^{:stratum 0} receipt
  "A receipt for `record-id`, with what went wrong when there is an `error`."
  ([record-id status]
   {:receipt/record-id record-id :receipt/status status})
  ([record-id status error]
   (assoc (receipt record-id status) :receipt/error error)))

(defn ^{:stratum 0} publish-result
  "The SinkConnector/publish result holding `receipts`."
  [receipts]
  {:publish/receipts (vec receipts)})

(defn- ^{:stratum 0} problem [kind record-id]
  {:receipt/problem kind :receipt/record-id record-id})

(defn- ^{:stratum 0} repeat-problem
  "The problem with a record's `receipts` when there is more than one: they
   contradict each other, or only repeat. Nil for a single receipt."
  [[record-id receipts]]
  (when (next receipts)
    {:receipt/problem   (if (apply = (map :receipt/status receipts)) :receipt/duplicate :receipt/contradictory)
     :receipt/record-id record-id}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} acknowledge-all
  "The publish result of a sink that wrote every record or none, such as
   one that replaces a file."
  [record-ids]
  (publish-result (map #(receipt % :acknowledged) record-ids)))

(defn- ^{:stratum 1} receipt-problems
  "Why `receipts` do not account for `record-ids` exactly once each. A
   malformed receipt is named by its record id when it has one."
  [record-ids receipts]
  (let [{valid true malformed false} (group-by (m/validator Receipt) receipts)
        id->receipts (group-by :receipt/record-id valid)
        requested    (set record-ids)]
    (-> []
        (into (map #(problem :receipt/malformed (when (map? %) (:receipt/record-id %)))) malformed)
        (into (keep repeat-problem) id->receipts)
        (into (comp (remove requested) (map (partial problem :receipt/unrequested))) (keys id->receipts))
        (into (comp (remove id->receipts) (map (partial problem :receipt/missing))) record-ids))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} check-receipts
  "The receipts in a sink's publish `result` as {record-id receipt}, when
   there is exactly one for each of `record-ids`, which must be distinct.
   Otherwise an :invalid-input anomaly whose data lists each problem under
   :receipt/problems: :receipt/malformed, :receipt/duplicate,
   :receipt/contradictory, :receipt/unrequested or :receipt/missing. A
   result with no list of receipts has every one missing. One that holds
   something else under :publish/receipts is also :receipt/malformed, with
   no record id, even when there are no records."
  [record-ids result]
  (let [given    (when (map? result) (:publish/receipts result))
        listed?  (sequential? given)
        problems (cond->> (receipt-problems record-ids (if listed? given []))
                   (and (some? given) (not listed?)) (into [(problem :receipt/malformed nil)]))]
    (if (seq problems)
      (anomaly/anomaly :invalid-input
                       (msg/t :receipt/unaccounted {:problems (count problems) :records (count record-ids)})
                       {:receipt/problems problems})
      (into {} (map (juxt :receipt/record-id identity)) given))))

(comment
  (check-receipts ["r-1" "r-2"] (publish-result [(receipt "r-1" :acknowledged)])))
