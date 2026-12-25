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
(ns ai.miniforge.cli.workflow-runner.display-result-document
  "The JSON documents `mf workflow run --output json` prints (N5 §8.4): one
   for a run's result, or one error document (§8.4.4) for a run that threw.
   A run's result is its whole execution context, which holds runtime
   handles and host paths. The result document carries only what a caller
   reads, as plain values: the run's identity, status and times, its
   phases, failed tasks, PR URLs, metrics and errors. Their keys are a
   contract: adding one is a minor change, removing or renaming one a major
   one (N5 §8.5)."
  (:require
   [ai.miniforge.cli.workflow-runner.display-result-facts :as facts]
   [ai.miniforge.cli.workflow-runner.display-summary-lines :as lines]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} unclassified-code
  ;; The code of an error that names no type, so has no stable code of its
  ;; own. A caller can branch on it as "some other error".
  "unclassified")

(defn ^{:stratum 0} keyword-text
  "Identifier `k` as JSON text: a keyword without its colon, its namespace
   kept; a string as given; anything else as `str`. nil stays nil."
  [k]
  (cond
    (keyword? k) (subs (str k) 1)
    (nil? k)     nil
    :else        (str k)))

(defn ^{:stratum 0} enum-text
  "Enum value `v` as JSON text: a keyword's name (N5 §8.4.3); a string as
   given; anything else as `str`. nil stays nil."
  [v]
  (cond
    (nil? v)                         nil
    (instance? clojure.lang.Named v) (name v)
    :else                            (str v)))

(defn ^{:stratum 0} timestamp
  "Run time `t` as ISO-8601 text. A context holds epoch millis (context.clj)
   or an Instant (runner.clj); a Date is accepted too. nil for anything
   else."
  [t]
  (cond
    (instance? java.time.Instant t) (str t)
    (instance? java.util.Date t)    (str (.toInstant ^java.util.Date t))
    (int? t)                        (str (java.time.Instant/ofEpochMilli t))
    :else                           nil))

(defn ^{:stratum 0} metrics-entry
  "The run's metrics (`lines/run-metrics`) as plain numbers and flags, or
   nil when the run has none."
  [metrics]
  (when metrics
    {:tokens             (get metrics :tokens 0)
     :cost-usd           (get metrics :cost-usd 0.0)
     :duration-ms        (get metrics :duration-ms 0)
     :tokens-unavailable (boolean (:tokens-unavailable? metrics))
     :cost-unavailable   (boolean (:cost-unavailable? metrics))}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} anomaly-code
  "The code of an anomaly with data `data`, or nil when it names none: the
   text of its domain :anomaly/subtype, else of its legacy
   :anomaly/category, else of its canonical :anomaly/type."
  [data]
  (some keyword-text ((juxt :anomaly/subtype :anomaly/category :anomaly/type) data)))

(defn ^{:stratum 1} error-entry
  "An `:execution/errors` entry as {:code :message}. An entry names its
   kind by :type (`make-execution-error`), whose text is the code. An entry
   with no keyword :type, or that is not a map, has `unclassified-code`."
  [entry]
  (if (map? entry)
    {:code    (if (keyword? (:type entry)) (keyword-text (:type entry)) unclassified-code)
     :message (some-> (:message entry) str)}
    {:code    unclassified-code
     :message (if (instance? Throwable entry) (ex-message entry) (str entry))}))

(defn ^{:stratum 1} phase-entry
  "A phase summary (`facts/extract-phase-summaries`) as plain values."
  [{:keys [phase outcome duration-ms]}]
  {:phase       (keyword-text phase)
   :outcome     (enum-text outcome)
   :duration-ms duration-ms})

(defn ^{:stratum 1} plain-value
  "`x` as JSON values: a map with text keys, a list for any other
   collection, a keyword as `keyword-text`, a string, number, boolean or nil
   as given, and anything else, such as a uuid or an Instant, as `str`."
  [x]
  (cond
    (map? x)     (into {} (map (fn [[k v]] [(keyword-text k) (plain-value v)])) x)
    (coll? x)    (mapv plain-value x)
    (keyword? x) (keyword-text x)
    (or (nil? x) (string? x) (number? x) (boolean? x)) x
    :else        (str x)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} result-document
  "The document for run result `result`. Every key is present; a value the
   run did not record is null or an empty list."
  [result]
  {:workflow/id               (keyword-text (:execution/workflow-id result))
   :workflow/version          (keyword-text (:execution/workflow-version result))
   :execution/id              (keyword-text (:execution/id result))
   :execution/status          (enum-text (:execution/status result))
   :execution/started-at      (timestamp (:execution/started-at result))
   :execution/ended-at        (timestamp (:execution/ended-at result))
   :execution/phases          (mapv phase-entry (facts/extract-phase-summaries result))
   :execution/failed-task-ids (vec (facts/extract-failed-tasks result))
   :execution/pr-urls         (vec (facts/extract-pr-urls result))
   :execution/metrics         (metrics-entry (lines/run-metrics result))
   :execution/errors          (mapv error-entry (:execution/errors result))})

(defn ^{:stratum 2} error-document
  "The §8.4.4 document for a run that threw `e`. The code is the
   anomaly's (`anomaly-code`), or `unclassified-code` for a throw that is
   not an anomaly; the message is the anomaly's, else the exception's; the
   details are the anomaly's other data as plain values."
  [e]
  (let [data (ex-data e)]
    {:error {:code    (or (anomaly-code data) unclassified-code)
             :message (or (:anomaly/message data) (ex-message e))
             :details (plain-value (dissoc (or data {}) :anomaly/subtype :anomaly/category
                                           :anomaly/type :anomaly/message))}}))
