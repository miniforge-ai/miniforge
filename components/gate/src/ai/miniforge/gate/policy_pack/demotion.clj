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
(ns ai.miniforge.gate.policy-pack.demotion
  "Moves LLM-judge findings that should not block to a :warn copy of their
   entry, whose message says why and gives each one's site and the judge's
   rationale: findings outside the change (`policy-pack.scope`) and findings
   the judge graded :minor (`demote-minor`). Demoted findings stay in the
   gate result as warnings."
  (:require
   [ai.miniforge.gate.messages :as msg]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} site
  "FINDING as `file:line — rationale`, without a line the judge left 0 or a
   blank rationale."
  [{:keys [file line rationale]}]
  (str file
       (when (pos-int? line) (str ":" line))
       (when-not (str/blank? rationale) (str " — " rationale))))

(defn- ^{:stratum 0} warning-entry
  [{:keys [violation] :as entry} findings sites message-key]
  (let [message (msg/t message-key {:message (:message violation) :sites sites})]
    (-> entry
        (assoc-in [:rule :rule/enforcement :action] :warn)
        (update :violation assoc :violations (vec findings) :message message))))

(defn- ^{:stratum 0} acting-judge-entry?
  "True for an entry from the LLM judge that its rule still acts on: one
   already demoted to :warn is left as it is."
  [entry]
  (and (= :semantic (get-in entry [:violation :type]))
       (not= :warn (get-in entry [:rule :rule/enforcement :action]))))

(defn- ^{:stratum 0} graded-minor?
  [finding]
  (= :minor (:semantic/grade finding)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} demote
  "ENTRY, a judge violation entry, as entries: the findings DEMOTED? holds
   for move to a copy of ENTRY at :warn, its message MESSAGE-KEY over ENTRY's
   message and their sites and rationales; the rest stay in ENTRY, dropped
   when none do. ENTRY comes last, as `checks/classify-rules` keeps a rule's
   last entry as its evidence."
  [{:keys [violation] :as entry} demoted? message-key]
  (let [{moved true kept false} (group-by (comp boolean demoted?) (:violations violation))]
    (if (empty? moved)
      [entry]
      (cond-> [(warning-entry entry moved (str/join "; " (map site moved)) message-key)]
        (seq kept) (conj (assoc-in entry [:violation :violations] (vec kept)))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} demote-minor
  "VIOLATIONS, compiled-rule entries, with each judge finding graded :minor
   demoted (see `demote`). A finding graded :critical or :major, or not
   graded, keeps its rule's enforcement."
  [violations]
  (vec (mapcat #(if (acting-judge-entry? %) (demote % graded-minor? :policy-pack/graded-minor) [%])
               violations)))
