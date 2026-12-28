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
  "How far a change reaches inside the forms it edits when the policy gate
   decides whether a judge finding blocks: the governance setting
   [:policy-judge :policy-judge/finding-scope] names one of `scopes`."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.gate.messages :as msg]
   [ai.miniforge.schema.interface :as schema]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private scopes
  "Each value the setting may take, and whether a finding inside an edited
   form whose quoted code sits only on lines the change leaves alone is a
   warning (see `scope/pre-existing?`). :edited-lines makes it one, since
   the base already had that code; under :edited-forms every finding inside
   a form the change edits blocks."
  {:edited-lines {:demote-pre-existing? true}
   :edited-forms {:demote-pre-existing? false}})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} configured
  "The `scopes` entry GOVERNANCE, the :policy-judge governance config,
   names: {:demote-pre-existing? bool}. An :invalid-input anomaly naming the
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
  ;; => {:demote-pre-existing? true}

  (configured {:policy-judge/finding-scope :edited-line})
  ;; => {:anomaly/type :invalid-input :anomaly/message "Unknown policy judge finding scope :edited-line ..." ...}

  :leave-this-here)
