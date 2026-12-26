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
(ns ai.miniforge.agent-worker.native.stream
  "Read a native harness's stream file with that backend's own llm parser:
   the native session id, and usage only as reported."
  (:require
   [ai.miniforge.agent-worker.refusal :as refusal]
   [ai.miniforge.agent-worker.schema :as schema]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.string :as str]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} parsed-chunks
  "`{:chunks [...] :failed [line anomaly]}`: the lines that parsed, and the
   1-based number and parser anomaly of the first complete line that did
   not. A last line with no newline yet is not counted: the harness may
   still be writing it."
  [parse-line text]
  (let [text (str text)
        lines (str/split-lines text)
        open (when-not (str/ends-with? text "\n") (dec (count lines)))
        parsed (mapv parse-line lines)]
    {:chunks (remove #(or (nil? %) (anomaly/anomaly? %)) parsed)
     :failed (first (keep-indexed #(when (and (anomaly/anomaly? %2) (not= %1 open)) [(inc %1) %2]) parsed))}))

(defn- ^{:stratum 0} native-id
  "The session a turn ran in: the reported one, else (a first turn cut
   before its result) the one the harness announced at start. An id that
   is not a `schema/NonBlank` string is skipped: the stream is written
   inside the environment, and the next turn's session carries the id."
  [chunks]
  (let [valid #(when (m/validate schema/NonBlank %) %)]
    (or (some #(or (valid (:session-id %)) (valid (:invocation-id %))) chunks)
        (some #(valid (:announced-session-id %)) chunks))))

(defn- ^{:stratum 0} total
  "The sum of token `counts`, nil when there are none. The stream is written
   inside the environment, so a count can be negative, fractional or large
   enough to overflow; when one is not a `nat-int?` or the sum would pass a
   long, the total is unknown (`::invalid`)."
  [counts]
  (when (seq counts)
    (reduce (fn [a b] (if (and (nat-int? a) (nat-int? b) (<= a (- Long/MAX_VALUE b))) (+ a b) ::invalid)) 0 counts)))

(defn- ^{:stratum 0} token-counts [usage fields]
  (if (some (:llm/invalid-usage-fields (meta usage) #{}) fields)
    [::invalid]
    (keep #(get usage %) fields)))

(def ^{:private true :stratum 0} billed-input-fields
  "Claude reports cache writes and reads apart from input. Codex includes its cache in input."
  [:input-tokens :cache-creation-input-tokens :cache-read-input-tokens])

(defn- ^{:stratum 0} add-message
  "Collect the supplied counts once per assistant message."
  [acc {:keys [message-id] ::keys [input output]}]
  (if (and message-id (= message-id (::message-id acc)))
    acc
    (-> (assoc acc ::message-id message-id)
        (update :input-tokens into input)
        (update :output-tokens into output))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} reported-usage
  "The final usage, else (a cancelled or crashed turn) the tokens its calls
   billed, once per message; and the reported cost. Input counts every
   billed input token, cache included. A quantity nobody
   reported is absent, and so is a token total that is unknown (`total`)
   and a cost that is not a `schema/Cost`: the stream is written inside the
   environment, where a negative or NaN cost could raise the budget a
   resumed turn is given."
  [chunks]
  (let [final (last (keep #(or (:llm/final-usage (meta %)) (:usage %)) chunks))
        counts (if final
                 {:input-tokens (token-counts final billed-input-fields) :output-tokens (token-counts final [:output-tokens])}
                 (reduce add-message {:input-tokens [] :output-tokens []}
                         (for [chunk chunks
                               :let [{:llm/keys [message-usage message-id]} (meta chunk)
                                     usage (or message-usage (:message-usage chunk))]
                               :when usage]
                           (assoc chunk :message-id (or message-id (:message-id chunk))
                                  ::input (token-counts usage billed-input-fields)
                                  ::output (token-counts usage [:output-tokens])))))
        input (total (:input-tokens counts))
        output (total (:output-tokens counts))
        cost (last (keep :cost-usd chunks))]
    (cond-> {}
      (nat-int? input) (assoc :usage/input-tokens input)
      (nat-int? output) (assoc :usage/output-tokens output)
      (m/validate schema/Cost cost) (assoc :usage/cost-usd cost))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} read-stream
  "`{:stream/native-id s-or-nil :stream/usage {...}}` from a stream file's
   text. A complete line the parser cannot read makes the usage a
   `stream-unparseable` anomaly naming it, since a malformed final frame
   would otherwise read as usage nobody reported; the session id, the same
   on every frame, still comes from the lines that parse."
  [parse-line text]
  (let [{:keys [chunks failed]} (parsed-chunks parse-line text)
        [line bad] failed]
    {:stream/native-id (native-id chunks)
     :stream/usage (if failed
                     (refusal/reason-anomaly :anomalies.agent-worker/stream-unparseable
                                             {:stream/line line :stream/parse (:anomaly/data bad)})
                     (reported-usage chunks))}))
