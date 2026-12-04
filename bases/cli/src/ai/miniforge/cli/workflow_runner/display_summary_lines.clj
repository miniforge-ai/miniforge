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
(ns ai.miniforge.cli.workflow-runner.display-summary-lines
  "The individual lines that make up a compact workflow summary."
  (:require
   [clojure.string :as str]
   [ai.miniforge.cli.app-config :as app-config]
   [ai.miniforge.cli.messages :as messages]
   [ai.miniforge.cli.workflow-runner.display-ansi :as ansi]
   [ai.miniforge.cli.workflow-runner.display-format :as fmt]
   [ai.miniforge.cli.workflow-runner.display-result-facts :as facts]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} phase-outcome-symbol
  "Return a display symbol for a phase outcome keyword. Only a completed
   phase shows ✓. A phase the run left unfinished (`:retrying` when a
   cancel stopped it between attempts, or any status this table does not
   know) shows …, never ✓."
  [outcome]
  (case outcome
    :completed "✓"
    :failure   "✗"
    :failed    "✗"
    :error     "✗"
    :skipped   "○"
    "…"))

(defn ^{:stratum 0} failed-task-lines
  [result]
  (when-let [task-ids (facts/extract-failed-tasks result)]
    [(messages/t :workflow-runner/compact-failed-tasks
                 {:task-ids (str/join ", " task-ids)})]))

(defn ^{:stratum 0} run-metrics
  "The metrics the summary reports for `result`. A run that counted every
   LLM call in a usage ledger (`:execution/llm-usage`) reports its tokens
   and cost from the ledger, helper calls included; the phase metrics
   hold only the agent roles' own calls."
  [result]
  (let [metrics (:execution/metrics result)
        usage (:execution/llm-usage result)
        usage-keys [:tokens :cost-usd :tokens-unavailable? :cost-unavailable?]]
    (if usage
      (merge (apply dissoc metrics usage-keys) (select-keys usage usage-keys))
      metrics)))

(defn ^{:stratum 0} metrics-lines
  "The metrics line. When some spend had no known price
   (`:cost-unavailable?`), the cost reads as unavailable, or as a lower
   bound when part of the run was priced; never as a measured $0.0000.
   Tokens follow the same rule: when some LLM call reported no usage
   (`:tokens-unavailable?`), they read as unavailable, or as a lower bound
   when the rest was measured; never as a measured 0."
  [metrics]
  (when metrics
    (let [cost-usd (get metrics :cost-usd 0.0)
          token-count (get metrics :tokens 0)
          tokens (cond
                   (not (:tokens-unavailable? metrics)) token-count
                   (pos? token-count) (messages/t :workflow-runner/tokens-partial {:tokens token-count})
                   :else (messages/t :workflow-runner/tokens-unavailable))
          cost (cond
                 (not (:cost-unavailable? metrics))
                 (messages/t :workflow-runner/cost {:cost (format "%.4f" cost-usd)})

                 (pos? cost-usd)
                 (messages/t :workflow-runner/cost-partial {:cost (format "%.4f" cost-usd)})

                 :else
                 (messages/t :workflow-runner/cost-unavailable))]
      [(messages/t :workflow-runner/metrics
                   {:tokens   tokens
                    :cost     cost
                    :duration (fmt/format-duration (get metrics :duration-ms 0))})])))

(defn ^{:stratum 0} status-line
  "The summary's outcome line for a run that ended with STATUS."
  [status]
  (case status
    :completed (ansi/colorize :green  (messages/t :workflow-runner/summary-success))
    :cancelled (ansi/colorize :yellow (messages/t :workflow-runner/summary-cancelled))
    (ansi/colorize :red (messages/t :workflow-runner/summary-failure))))

(defn ^{:stratum 0} pr-lines
  [result]
  (when-let [urls (facts/extract-pr-urls result)]
    [(messages/t :workflow-runner/compact-prs-created
                 {:urls (str/join "  " urls)})]))

(defn ^{:stratum 0} error-lines
  [success? errors]
  (when (and (not success?) (seq errors))
    (into [(ansi/colorize :red (str "\n" (messages/t :workflow-runner/errors)))]
          (map #(str "  • " %) errors))))

(defn ^{:stratum 0} footer-lines
  [hr]
  [(ansi/colorize :cyan (str hr "\n"))
   (messages/t :workflow-runner/compact-events-pointer
               {:events-dir (app-config/events-dir)})
   (messages/t :workflow-runner/compact-full-hint)])

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} format-phase-line
  "Format a single phase summary line using message catalog."
  [{:keys [phase outcome duration-ms]}]
  (let [symbol (phase-outcome-symbol outcome)
        phase-str (cond
                    (nil? phase)     "?"
                    (keyword? phase) (name phase)
                    :else            (str phase))]
    (if duration-ms
      (messages/t :workflow-runner/compact-phase-line
                  {:symbol   symbol
                   :phase    phase-str
                   :duration (fmt/format-duration duration-ms)})
      (messages/t :workflow-runner/compact-phase-no-dur
                  {:symbol symbol
                   :phase  phase-str}))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} phase-lines
  [result]
  (map format-phase-line (or (facts/extract-phase-summaries result) [])))
