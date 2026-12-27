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
(ns ai.miniforge.llm.usage-ledger
  "A run's LLM usage, counted at the client. A client created with a
   ledger adds every call it completes: its tokens, its cost, and whether
   either is unknown. The agent roles report only their own calls; a run
   also spends tokens on helper calls (the implement curator's report,
   the rules judge), and the ledger is the one place that sees them all."
  (:require
   [slingshot.slingshot :refer [throw+ try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} empty-totals
  "A ledger before any call."
  {:calls 0 :tokens 0 :cost-usd 0.0})

(defn ^{:stratum 0} record
  "Fold one LLM `response` into the ledger `totals`.

   - A response marked `:not-started?` (a capsule call refused before its
     CLI started) is no call: it spent nothing, and the totals are
     unchanged.
   - Every other response counts as a call.
   - `:tokens` and `:cost-usd` add when they are numbers.
   - A response whose usage is unknown makes the totals' tokens a lower
     bound (`:tokens-unavailable?`), and its cost too (`:cost-unavailable?`)
     unless the backend reported the call's cost. Usage is unknown when
     the response is marked `:usage-unavailable?` (the call ran but
     reported no complete usage), or when it failed (`:success false`)
     without a `:usage` that has both counts: an error, a timeout or a
     cut call can spend tokens it never reports.
   - Tokens with no cost (an unpriced model) make the cost a lower bound:
     `:cost-unavailable?`. Cache counts are spending too: a Claude call
     that only read its cache reports 0 input and output tokens.
   - A response already marked `:cost-unavailable?` keeps the mark, even
     with a numeric `:cost-usd`: an empty-stream retry where only one
     invocation reported its cost carries that sum as a lower bound."
  [totals response]
  (let [tokens (:tokens response)
        cost (:cost-usd response)
        spent? (or (and (number? tokens) (pos? tokens))
                   (some #(and (number? %) (pos? %)) (vals (:usage response))))
        {:keys [input-tokens output-tokens]} (:usage response)
        unknown? (or (true? (:usage-unavailable? response))
                     (and (false? (:success response))
                          (not (and (number? input-tokens) (number? output-tokens)))))]
    (if (true? (:not-started? response))
      totals
      (cond-> (update totals :calls inc)
        (number? tokens) (update :tokens + tokens)
        (number? cost) (update :cost-usd + cost)
        unknown? (assoc :tokens-unavailable? true)
        (and unknown? (not (number? cost)))
        (assoc :cost-unavailable? true)
        (and spent? (not (number? cost))) (assoc :cost-unavailable? true)
        (true? (:cost-unavailable? response)) (assoc :cost-unavailable? true)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} create-ledger
  "A new, empty ledger: an atom of `empty-totals`."
  []
  (atom empty-totals))

(defn ^{:stratum 1} record!
  "Add `response` to `ledger` when there is one; return `response`."
  [ledger response]
  (when ledger
    (swap! ledger record response))
  response)

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} record-call!
  "Make one LLM call and add its usage to `ledger`; return the response.

   `call` takes one argument, `record-own!`. A streaming call calls it
   with each backend invocation's response (two when an empty stream is
   retried without streaming), or with what an invocation that threw had
   reported, as soon as that outcome is known, so a later throw (the
   caller's final callback) loses nothing. A call that recorded anything
   itself is not added again, whether it returns or throws.

   Otherwise its response is added, and a call that throws (an interrupt
   from the stall watchdog or a run stop, a stream read failure) is added
   as a call whose usage is unknown, then rethrown: its CLI may have run
   for minutes, and the throw leaves no usage report."
  [ledger call]
  (let [self-recorded? (volatile! false)
        record-own! (fn [response]
                      (vreset! self-recorded? true)
                      (record! ledger response))]
    (try+
      (let [response (call record-own!)]
        (if @self-recorded? response (record! ledger response)))
      (catch Object _
        (when-not @self-recorded?
          (record! ledger {:usage-unavailable? true}))
        (throw+)))))
