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
(ns ai.miniforge.pipeline-runner.connector-stage
  "Ingest and publish stage executors: open the stage's connector, extract or
   publish through it, and close it. Also builds the cursor entries a
   run's progress keeps for ingest stages."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.connector.interface :as conn]
            [ai.miniforge.pipeline-runner.delivery :as delivery]
            [ai.miniforge.pipeline-runner.messages :as msg]
            [ai.miniforge.pipeline-runner.publication :as publication]
            [ai.miniforge.pipeline-runner.record-identity :refer [record-ids]]
            [ai.miniforge.pipeline-runner.recovery :as recovery]
            [ai.miniforge.pipeline-runner.stage-result
             :refer [stage-result timestamps exception-context anomaly-context]])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} default-config
  "Default execution configuration. Override via stage :config map."
  {:connector/page-size 1000})

(defn- ^{:stratum 0} close-handle!
  "Best-effort connector cleanup; close failures must not mask stage outcomes."
  [connector handle]
  (when handle
    (try
      (conn/close connector handle)
      (catch Exception _ nil))))

(def ^{:stratum 0} ^:private auth-keys
  "Keys that belong to auth config, extracted from stage config."
  #{:auth/method :auth/credential-id :auth/credential-scope
    :auth/client-id :auth/token-endpoint :auth/certificate-path :auth/vault-path})

(defn- ^{:stratum 0} resolve-schema-name
  "Resolve the schema-name for a connector extract call.
   Connectors use a resource key (e.g. \"issues\", \"pulls\") not the stage name.
   Check for common resource config keys, falling back to the stage name."
  [config stage-name]
  (or (:github/resource config)
      (:gitlab/resource config)
      (:resource config)
      stage-name))

(defn- ^{:stratum 0} extract-cursor-map
  [context]
  (or (:pipeline-run/connector-cursors context)
      (:connector-cursors context)
      {}))

(defn- ^{:stratum 0} cursor-entry->cursor
  [entry]
  (cond
    (nil? entry) nil
    (:cursor entry) (:cursor entry)
    (:cursor/type entry) entry
    :else nil))

(defn- ^{:stratum 0} earlier-outcomes
  "The record outcomes of the run that this one goes on from, or nil: there
   is none, or the stage writes its whole target each time, so that nothing
   it delivered before stands."
  [connector stage-def context]
  (when-not (recovery/rewrites? connector stage-def)
    (get-in context [:pipeline-run/recovers :pipeline-run/record-outcomes])))

(defn- ^{:stratum 0} refusal
  "Why the stage sends nothing, as its failed result has it, or nil."
  [{:stage/keys [name connector-ref]} connector context {:publish/keys [due kept]}]
  (cond
    (nil? connector) {:error-message (msg/t :run/connector-not-found {:ref connector-ref})}
    (empty? kept)    (publication/nothing-left name (:quality/rejections context) due)))

(defn- ^{:stratum 0} kept-result
  "The stage's result when the deliveries in `kept` are all it has: its
   sink is not opened."
  [{:stage/keys [id name]} context kept]
  (let [outcome (delivery/accounted name (:pipeline/publication context) kept)]
    (stage-result id name (:status outcome) (assoc outcome :completed-at (Instant/now)))))

(defn ^{:stratum 0} cursor-entry
  [{:stage/keys [id name connector-ref]} schema-name cursor]
  {:stage/id            id
   :stage/name          name
   :stage/connector-ref connector-ref
   :stage/schema-name   schema-name
   :cursor              cursor
   :cursor/updated-at   (Instant/now)})

(defn- ^{:stratum 0} publish-due!
  "Hand the sink behind `handle` the records of `input-records` named by
   `due`, and return the stage's outcome with the deliveries in `kept`."
  [{:stage/keys [name config]} connector handle context {:publish/keys [due kept]} input-records]
  (let [record-id (:pipeline/record-id context)
        only-due  (if (seq kept) (partial recovery/due-records record-id due) identity)
        records   (only-due input-records)
        ids       (record-ids record-id records)
        mode      (publication/sink-mode config)
        datasets  (some-> (:publish/datasets context) (update-vals only-due))
        opts      {:publish/mode mode :publish/datasets datasets :publish/record-ids ids}]
    (delivery/publish-outcome name (:pipeline/publication context) ids kept
                              #(conn/publish connector handle name records opts))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} extract-auth
  "Extract auth keys from a config map into a separate auth map."
  [config]
  (not-empty (select-keys config auth-keys)))

(defn ^{:stratum 1} interrupted-publish
  "The result of a publish stage that was running when its process died. The
   sink may have written any record the stage sent it, so the delivery of
   each record that was due is :unknown. What an earlier run delivered
   stands, as in `execute-publish-stage`."
  [{:stage/keys [id name connector-ref] :as stage-def} connectors context input-records]
  (let [connector (get connectors connector-ref)
        ids       (record-ids (:pipeline/record-id context) input-records)
        earlier   (earlier-outcomes connector stage-def context)
        {:publish/keys [due kept]} (recovery/due earlier stage-def ids)
        sent      (filterv due ids)
        message   (msg/t :run/publish-interrupted {:name name})
        why       {:error-message message
                   :error-kind    :interrupted}
        outcome   (delivery/unaccounted sent kept why)]
    (stage-result id name (:status outcome) outcome)))

(defn- ^{:stratum 1} prior-cursor
  [{:stage/keys [id connector-ref config name]} context]
  (let [schema-name (resolve-schema-name config name)
        cursor-map  (extract-cursor-map context)]
    (or (some-> (get cursor-map id) cursor-entry->cursor)
        (some-> (get cursor-map [connector-ref schema-name]) cursor-entry->cursor)
        (some-> (get cursor-map connector-ref) cursor-entry->cursor))))

(defn- ^{:stratum 1} without-sink
  "The stage's result when it does not open its sink, or nil when it has
   to: it is refused, or the earlier run left it nothing to send."
  [{:stage/keys [id name] :as stage-def} connector context earlier {:publish/keys [due kept] :as work}]
  (let [refused (refusal stage-def connector context work)]
    (cond
      refused                    (stage-result id name :failed refused)
      (and earlier (empty? due)) (kept-result stage-def context kept))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} execute-ingest-stage
  "Execute an ingest stage using the connector's extract method. Extracted
   records are realized before the connection closes, inside the catch, so
   lazy records that throw when read fail this stage."
  [{:stage/keys [id name connector-ref config]} connectors context]
  (let [connector (get connectors connector-ref)]
    (if (nil? connector)
      (stage-result id name :failed
                    {:error-message (msg/t :run/connector-not-found {:ref connector-ref})})
      (let [handle (atom nil)]
        (try
          (let [auth           (or (extract-auth config) (get context :auth {}))
                schema         (resolve-schema-name config name)
                cursor         (prior-cursor {:stage/id id
                                              :stage/name name
                                              :stage/connector-ref connector-ref
                                              :stage/config config}
                                             context)
                connect-result (conn/connect connector (or config {}) auth)]
            (if (anomaly/any-anomaly? connect-result)
              (stage-result id name :failed (anomaly-context connect-result))
              (do
                (reset! handle (:connection/handle connect-result))
                (let [result (conn/extract connector @handle schema
                                           (cond-> {:extract/batch-size (get config :connector/page-size
                                                                             (:connector/page-size default-config))}
                                             cursor (assoc :extract/cursor cursor)))]
                  (if (anomaly/any-anomaly? result)
                    (stage-result id name :failed (anomaly-context result))
                    (stage-result id name :completed
                                  (merge (timestamps (get context :started-at))
                                         {:schema-name schema
                                          :records (doall (:records result))
                                          :cursor (:extract/cursor result)})))))))
          (catch Exception e
            (stage-result id name :failed (exception-context e)))
          (finally
            (close-handle! connector @handle)))))))

(defn ^{:stratum 2} execute-publish-stage
  "Execute a publish stage using the connector's publish method. The stage
   completes when the sink acknowledges every record, or some of them when
   the context's :pipeline/publication is :allow-partial; its result lists
   each record's delivery under :publish/deliveries. A stage whose connector
   is missing or does not connect has no deliveries: no record was sent.
   Nor is one when rules rejected every record: the stage fails, and what its
   target holds stays.

   When the run goes on from an earlier one, the context's
   :pipeline-run/recovers, the sink is given only the records still due,
   and is not opened when there are none; see `recovery/due`."
  [{:stage/keys [id name connector-ref config] :as stage-def} connectors context input-records]
  (let [connector (get connectors connector-ref)
        ids       (record-ids (:pipeline/record-id context) input-records)
        earlier   (earlier-outcomes connector stage-def context)
        work      (recovery/due earlier stage-def ids)
        settled   (without-sink stage-def connector context earlier work)]
    (if settled
      settled
      (let [handle (atom nil)]
        (try
          (let [auth           (or (extract-auth config) (:auth context {}))
                connect-result (conn/connect connector (or config {}) auth)]
            (if (anomaly/any-anomaly? connect-result)
              (stage-result id name :failed (anomaly-context connect-result))
              (do
                (reset! handle (:connection/handle connect-result))
                (let [outcome (publish-due! stage-def connector @handle context work input-records)]
                  (stage-result id name (:status outcome)
                                (assoc outcome :completed-at (Instant/now)))))))
          (catch Exception e
            (stage-result id name :failed (exception-context e)))
          (finally
            (close-handle! connector @handle)))))))

(comment
  (cursor-entry {:stage/id (random-uuid) :stage/name "Ingest" :stage/connector-ref (random-uuid)}
                "issues"
                {:cursor/type :offset :cursor/value 10}))
