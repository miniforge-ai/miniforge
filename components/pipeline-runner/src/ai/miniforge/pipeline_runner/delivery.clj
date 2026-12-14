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
(ns ai.miniforge.pipeline-runner.delivery
  "What became of each record a publish stage handed to its sink, and
   whether the stage delivered them all."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.connector.interface :as conn]
   [ai.miniforge.pipeline-runner.messages :as msg]
   [ai.miniforge.pipeline-runner.stage-result :refer [exception-context anomaly-context]]
   [ai.miniforge.response.interface :as response]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} delivery-counts
  "{:delivered n :failed n :unknown n} for a publish stage's deliveries."
  [deliveries]
  (merge {:delivered 0 :failed 0 :unknown 0}
         (frequencies (map :record/delivery deliveries))))

(defn- ^{:stratum 0} receipt->delivery
  "A record is delivered when the sink acknowledged it; :failed and :unknown
   mean the same for the delivery as for the receipt."
  [{:receipt/keys [record-id status error]}]
  (cond-> {:record/id       record-id
           :record/delivery (if (= :acknowledged status) :delivered status)}
    error (assoc :delivery/error error)))

(defn- ^{:stratum 0} unaccounted
  "A failed outcome for `context`, what went wrong. The sink did not account
   for the records it was sent, so it may have written any of them: each
   delivery is :unknown. The `kept` ones stand."
  [ids kept context]
  (let [sent (mapv (fn [id] {:record/id id :record/delivery :unknown}) ids)]
    (merge context {:status :failed :publish/deliveries (into sent kept)})))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} accounted
  "The outcome of publish stage `stage-name` with one delivery for each of
   its records: :completed when the sink has them all, or some of them under
   the :allow-partial policy; :failed otherwise."
  [stage-name policy deliveries]
  (let [counts     (delivery-counts deliveries)
        params     (assoc counts :name stage-name :records (count deliveries))
        complete?  (= (count deliveries) (:delivered counts))
        allowed?   (and (= :allow-partial policy) (pos? (:delivered counts)))]
    (if (or complete? allowed?)
      {:status :completed :publish/deliveries deliveries}
      {:status             :failed
       :error-kind         :delivery
       :error-message      (msg/t :run/publish-incomplete params)
       :publish/deliveries deliveries})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} publish-outcome
  "Call `publish!`, which hands the records named by `ids` to the sink and
   returns its answer, and say how it ended: :status, :publish/deliveries
   with one {:record/id :record/delivery} per id, in order, and what went
   wrong. A delivery is :delivered or :failed only on the sink's own receipt.
   When the sink throws, returns an anomaly or returns receipts that do not
   account for every record, each one is :unknown. `kept` are deliveries an
   earlier run made that stand, and they count as the stage's own. Plain
   try: pipeline-runner has no slingshot dependency (rule 211)."
  [stage-name policy ids kept publish!]
  (try
    (let [answer   (publish!)
          receipts (when-not (response/anomaly-map? answer) (conn/check-receipts ids answer))]
      (cond
        (response/anomaly-map? answer) (unaccounted ids kept (anomaly-context answer))
        (anomaly/anomaly? receipts)    (unaccounted ids kept {:error-message (:anomaly/message receipts)
                                                              :error-kind    :receipts
                                                              :anomaly       receipts})
        :else                          (accounted stage-name policy
                                                  (into (mapv (comp receipt->delivery receipts) ids) kept))))
    (catch Exception e
      (unaccounted ids kept (exception-context e)))))

(comment
  (publish-outcome "Publish" :require-complete ["0" "1"] [] #(conn/acknowledge-all ["0" "1"])))
