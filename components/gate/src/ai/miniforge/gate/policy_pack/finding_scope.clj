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
(ns ai.miniforge.gate.policy-pack.finding-scope
  "How far a change reaches when the policy gate decides whether a judge
   finding blocks: the governance setting
   [:policy-judge :policy-judge/finding-scope] names one of `scopes`."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.gate.edited-forms :as edited-forms]
   [ai.miniforge.gate.messages :as msg]
   [ai.miniforge.gate.written-lines :as written-lines]
   [ai.miniforge.schema.interface :as schema]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} forms-edited
  "`edited-forms/edited-lines` as an :edited-fn. It ignores CUTS: a form
   the change cut lines from is edited, so it counts whole already."
  [path content base added _cuts]
  (edited-forms/edited-lines path content base added))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private scopes
  "Each value the setting may take: the lines of a changed file it counts as
   edited, by an :edited-fn taking the path, content, base content, added
   lines and cuts (see `git-change/cut-spans`), and the message a finding
   outside them is demoted with. :edited-lines is the lines the change
   wrote and any form it cut lines from; :edited-forms is every top-level
   form the change edits."
  {:edited-lines {:edited-fn written-lines/written-lines :message :policy-pack/outside-written-lines}
   :edited-forms {:edited-fn forms-edited :message :policy-pack/outside-change}})

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} configured
  "The `scopes` entry GOVERNANCE, the :policy-judge governance config,
   names: {:edited-fn f :message key}. An :invalid-input anomaly naming the
   value when it names none, so a mistyped setting fails the gate instead of
   scoping findings some other way."
  [governance]
  (let [value   (:policy-judge/finding-scope governance)
        setting [:map [:policy-judge/finding-scope (into [:enum] (keys scopes))]]]
    (if (schema/valid? setting governance)
      (get scopes value)
      (anomaly/anomaly :invalid-input
                       (msg/t :policy-pack/unknown-finding-scope {:value (pr-str value)})
                       {:policy-judge/finding-scope value}))))

;;------------------------------------------------------------------------------ Rich Comment
(comment
  (configured {:policy-judge/finding-scope :edited-lines})
  ;; => {:edited-fn written-lines/written-lines :message :policy-pack/outside-written-lines}

  (configured {:policy-judge/finding-scope :edited-line})
  ;; => {:anomaly/type :invalid-input :anomaly/message "Unknown policy judge finding scope :edited-line ..." ...}

  :leave-this-here)
