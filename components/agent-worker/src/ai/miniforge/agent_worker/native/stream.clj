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
   before its result) the one the harness announced at start."
  [chunks]
  (or (some #(or (:session-id %) (:invocation-id %)) chunks) (some :announced-session-id chunks)))

(defn- ^{:stratum 0} add-message
  "Add one assistant frame's usage, once per message (frames of one message
   repeat its id and its usage). Only reported quantities are added, so one
   nobody reported stays absent."
  [acc {:keys [message-id message-usage]}]
  (if (and message-id (= message-id (::message-id acc)))
    acc
    (cond-> (assoc acc ::message-id message-id)
      (:input-tokens message-usage) (update :input-tokens (fnil + 0) (:input-tokens message-usage))
      (:output-tokens message-usage) (update :output-tokens (fnil + 0) (:output-tokens message-usage)))))

(defn- ^{:stratum 0} with-billed-input
  "`usage` with :input-tokens counting every billed input token. Claude reports cache writes and
   reads apart from :input-tokens; Codex's :cached-input-tokens is inside its :input-tokens, so it
   is not added again. A usage that reports none of them keeps :input-tokens absent."
  [usage]
  (let [counts (filter number? (map #(get usage %) [:input-tokens :cache-creation-input-tokens :cache-read-input-tokens]))]
    (cond-> usage (seq counts) (assoc :input-tokens (reduce + counts)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} reported-usage
  "The final usage, else (a cancelled or crashed turn) the tokens its calls
   billed, summed per message; and the reported cost. Input counts every
   billed input token, cache included (`with-billed-input`). A quantity
   nobody reported is absent, and so is a cost that is not a `schema/Cost`:
   the stream is written inside the environment, where a negative or NaN
   cost could raise the budget a resumed turn is given."
  [chunks]
  (let [final (last (keep :usage chunks))
        frames (seq (map #(update % :message-usage with-billed-input) (filter :message-usage chunks)))
        usage (or (some-> final with-billed-input)
                  (when frames (dissoc (reduce add-message {} frames) ::message-id)))
        cost (last (keep :cost-usd chunks))]
    (cond-> {}
      (number? (:input-tokens usage)) (assoc :usage/input-tokens (:input-tokens usage))
      (number? (:output-tokens usage)) (assoc :usage/output-tokens (:output-tokens usage))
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
