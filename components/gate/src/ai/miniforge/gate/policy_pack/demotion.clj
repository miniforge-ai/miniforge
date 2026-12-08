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
  "Moves LLM-judge findings that should not block to a non-blocking :warn
   copy of their entry, whose message says why and names their sites.
   `policy-pack.scope` demotes findings outside the change; `demote-minor`
   demotes findings the judge graded :minor (see `semantic-analyzer`), so
   the judge never blocks on one. A minor finding is still recorded as a
   warning, where other policies and the loops that read gate results see
   it."
  (:require
   [ai.miniforge.gate.messages :as msg]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} demote
  "ENTRY, a judge violation entry, as entries: its findings DEMOTED? holds
   for move to a copy whose enforcement is :warn and whose message is
   MESSAGE-KEY over the entry's message and their sites; the rest stay in
   ENTRY, dropped when none do. ENTRY comes last, as
   `checks/classify-rules` keeps a rule's last entry as its evidence."
  [{:keys [violation] :as entry} demoted? message-key]
  (let [{moved true kept false} (group-by (comp boolean demoted?) (:violations violation))
        sites                   (str/join ", " (map #(str (:file %) ":" (:line %)) moved))]
    (if (empty? moved)
      [entry]
      (cond-> [(-> entry
                   (assoc-in [:rule :rule/enforcement :action] :warn)
                   (assoc :violation (assoc violation
                                            :violations (vec moved)
                                            :message (msg/t message-key {:message (:message violation)
                                                                         :sites   sites}))))]
        (seq kept) (conj (assoc-in entry [:violation :violations] (vec kept)))))))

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

(defn ^{:stratum 1} demote-minor
  "VIOLATIONS, compiled-rule entries, with each judge finding graded :minor
   demoted (see `demote`). A finding graded :critical or :major, or not
   graded, keeps its rule's enforcement."
  [violations]
  (vec (mapcat #(if (acting-judge-entry? %) (demote % graded-minor? :policy-pack/graded-minor) [%])
               violations)))
