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
(ns ai.miniforge.pr-lifecycle.gh-output
  "What an error says about gh output it could not read. gh output holds a
   PR's text (comment bodies, review text, check descriptions), and error
   data reaches logs, so an error carries the output's size and where or
   what the reader found, never the output. The JSON parser's message is
   left out too: it quotes the token it stopped at."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.messages :as messages])
  (:import (java.nio.charset StandardCharsets)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} byte-count
  "The UTF-8 length of `output`; 0 for nil."
  [output]
  (alength (.getBytes (str output) StandardCharsets/UTF_8)))

(defn ^{:stratum 0} json-type
  "The JSON type name of a parsed value: object, array, string, number,
   boolean or null."
  [x]
  (cond
    (nil? x) "null"
    (map? x) "object"
    (sequential? x) "array"
    (string? x) "string"
    (number? x) "number"
    (boolean? x) "boolean"
    :else "other"))

(defn ^{:stratum 0} parse-position
  "{:line :column} where the JSON parser stopped, or {} when its message
   does not end with a position. Only the two numbers at the very end are
   read. Jackson ends the message with `line: N, column: M]`, after any
   `[Source: ...]` part, and releases before 2.16 quote the input there.
   Babashka, where pr-poller also loads, cannot call the exception's
   `getLocation`, so the message's last characters are the one source of
   the position that both runtimes share."
  [e]
  (if-let [[_ line column] (re-find #"line: (\d+), column: (\d+)\]\z" (str (ex-message e)))]
    {:line (parse-long line) :column (parse-long column)}
    {}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} facts-about
  "`facts` with the :bytes of `output`."
  [output facts]
  (assoc facts :bytes (byte-count output)))

(defn ^{:stratum 1} page-fault
  "Where `pages`, gh's `--paginate --slurp` output parsed, stops being a list
   of pages of items that satisfy `item-ok?`: {:found type} when it is not a
   list, {:page i :found type} for the first page that is not one, else
   {:page i :item j :found type} for the first item that fails, else {}."
  [pages item-ok?]
  (if-not (sequential? pages)
    {:found (json-type pages)}
    (or (first (keep-indexed (fn [i page]
                               (when-not (sequential? page) {:page i :found (json-type page)}))
                             pages))
        (first (for [[i page] (map-indexed vector pages)
                     [j item] (map-indexed vector page)
                     :when (not (item-ok? item))]
                 {:page i :item j :found (json-type item)}))
        {})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} unreadable
  "The :gh-output-unparseable error for `output`: `message`, and as data
   `facts` with the output's :bytes."
  [output message facts]
  (dag/err :gh-output-unparseable message (facts-about output facts)))

(defn ^{:stratum 2} parse-failure
  "The error, coded `code` (default :gh-output-unparseable), for `output`
   that the JSON parser refused with `e`: the catalog's message, and as data
   the output's size and the parser's line and column."
  ([output e] (parse-failure output e :gh-output-unparseable))
  ([output e code]
   (dag/err code (messages/system-t :gh-output/not-json) (facts-about output (parse-position e)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (json-type [])
  (parse-failure "{\"a\": tok}" (ex-info "Unrecognized token 'tok' ... line: 1, column: 10]" {}))
  (page-fault [[{:id 1}] {:id 2}] map?)
  :leave-this-here)
