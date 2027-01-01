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
(ns ai.miniforge.agent.reviewer.evidence-gate
  "The evidence gate on the review of a spec's whole change: an approval
   stands only when the evidence it cites shows each of the spec's
   acceptance criteria met in the files the change touched."
  (:require [ai.miniforge.agent.acceptance-criteria :as criteria]
            [ai.miniforge.agent.messages :as msg]
            [ai.miniforge.agent.reviewer.criteria-evidence :as evidence]
            [ai.miniforge.agent.reviewer.llm-response :as llm-response]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private reason-keys
  "The catalog key explaining each problem the evidence checker reports."
  {:criterion/no-evidence       :reviewer.evidence/no-evidence
   :criterion/unmet             :reviewer.evidence/unmet
   :evidence/unknown-kind       :reviewer.evidence/unknown-kind
   :evidence/incomplete         :reviewer.evidence/incomplete
   :evidence/file-not-in-change :reviewer.evidence/file-not-in-change
   :evidence/unreadable         :reviewer.evidence/unreadable
   :evidence/not-a-test         :reviewer.evidence/not-a-test
   :evidence/test-not-in-file   :reviewer.evidence/test-not-in-file
   :evidence/test-caller        :reviewer.evidence/test-caller
   :evidence/quote-not-in-file  :reviewer.evidence/quote-not-in-file
   :evidence/no-live-use        :reviewer.evidence/no-live-use})

(defn ^{:stratum 0} cited-evidence
  "The evidence entries REVIEW cites for the acceptance criteria; nil when
   its `:review/criteria-evidence` is not a list."
  [review]
  (let [cited (:review/criteria-evidence review)]
    (when (sequential? cited) cited)))

(defn- ^{:stratum 0} changed-texts [artifact]
  (into {} (keep (fn [{:keys [path content]}]
                   (when (and (string? path) (string? content)) [path content])))
        (:code/files artifact)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} finding-text [items {:keys [criterion problem] :as finding}]
  (let [cited (:entry finding)]
    (msg/t :reviewer.evidence/finding
           {:n         criterion
            :criterion (criteria/bullet-text (nth items (dec criterion)))
            :reason    (msg/t (reason-keys problem)
                              {:file (:file cited) :name (:name cited)})})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} findings
  "One blocking issue for each acceptance criterion that REVIEW, with
   DECISION an approval, does not show met by the files ARTIFACT changed,
   numbered as the review prompt numbers them. Nil when INPUT asks for no
   evidence or has no criteria, when the decision is not an approval, or
   when the change touched no file, as when its spec was found already
   done: nothing in a change can show such a criterion met."
  [input artifact review decision]
  (let [items   (some-> (criteria/items (:task/acceptance-criteria input)) vec)
        changed (changed-texts artifact)]
    (when (and (:task/criteria-evidence? input) items (seq changed)
               (contains? llm-response/approval-decisions decision))
      (seq (map (partial finding-text items)
                (evidence/findings (count items) (cited-evidence review) changed))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (findings {:task/criteria-evidence? true :task/acceptance-criteria ["It logs"]}
            {:code/files [{:path "src/a.clj" :content "(defn go [] (log/append! :x))"}]}
            {:review/criteria-evidence
             [{:criterion 1 :met? true :kind :behavior :file "src/a.clj"
               :quote "(log/append! :x)" :name "append!"}]}
            :approved)   ; => nil
  :leave-this-here)
