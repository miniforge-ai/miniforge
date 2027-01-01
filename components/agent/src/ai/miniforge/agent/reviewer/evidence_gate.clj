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
   acceptance criteria met, in a file the change touched or, for a
   criterion met before the change, a file it left alone."
  (:require [clojure.java.io :as io]
            [ai.miniforge.agent.acceptance-criteria :as criteria]
            [ai.miniforge.agent.file-artifacts :as file-artifacts]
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
   :evidence/file-not-found     :reviewer.evidence/file-not-found
   :evidence/not-edited         :reviewer.evidence/not-edited
   :evidence/unreadable         :reviewer.evidence/unreadable
   :evidence/not-a-test         :reviewer.evidence/not-a-test
   :evidence/test-not-in-file   :reviewer.evidence/test-not-in-file
   :evidence/changed-definition :reviewer.evidence/changed-definition
   :evidence/test-caller        :reviewer.evidence/test-caller
   :evidence/quote-not-in-file  :reviewer.evidence/quote-not-in-file
   :evidence/no-live-use        :reviewer.evidence/no-live-use})

(def ^{:stratum 0} ^:private max-evidence-bytes
  "The most bytes, all together, of the cited files the change left alone that
   one review reads (4 MiB): past any source file, far short of a review's heap."
  (* 4 1024 1024))

(defn ^{:stratum 0} cited-evidence
  "The evidence entries REVIEW cites; nil when `:review/criteria-evidence` is not a list."
  [review]
  (let [cited (:review/criteria-evidence review)]
    (when (sequential? cited) cited)))

(defn- ^{:stratum 0} changed-texts [artifact]
  (into {} (keep (fn [{:keys [path content]}]
                   (when (and (string? path) (string? content)) [path content])))
        (:code/files artifact)))

(defn ^{:stratum 0} blocking-issues
  "FINDINGS as blocking review issues: the implementer's repair feedback."
  [findings]
  (mapv (partial hash-map :severity :blocking :description) findings))

(defn- ^{:stratum 0} within-read-limit [limit workdir paths]
  (:kept (reduce (fn [{:keys [kept bytes] :as read} ^String path]
                   (let [total (+ bytes (.length (java.io.File. (io/file workdir) path)))]
                     (cond-> read (<= total limit) (assoc :kept (conj kept path) :bytes total))))
                 {:kept [] :bytes 0} paths)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} unchanged-texts [workdir changed review]
  (let [left-alone (->> (cited-evidence review) (keep :file) (filter string?) distinct (remove changed))]
    (into {} (map (juxt :path :content)) (file-artifacts/rehydrate-files workdir (within-read-limit max-evidence-bytes workdir left-alone)))))

(defn- ^{:stratum 1} finding-text [items {:keys [criterion problem] :as finding}]
  (let [cited (:entry finding)]
    (msg/t :reviewer.evidence/finding
           {:n         criterion
            :criterion (criteria/bullet-text (nth items (dec criterion)))
            :reason    (msg/t (reason-keys problem)
                              {:file (:file cited) :name (:name cited)})})))

(defn ^{:stratum 1} asks-evidence?
  "True when the review of ARTIFACT must cite evidence for each of INPUT's acceptance
   criteria: INPUT asks for it and has criteria, and the change touched a file with
   content. A change that touched none, as when its spec was found done, shows none met."
  [input artifact]
  (boolean (and (:task/criteria-evidence? input)
                (criteria/items (:task/acceptance-criteria input))
                (seq (changed-texts artifact)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} findings
  "One blocking issue for each acceptance criterion that REVIEW, with DECISION an approval,
   does not show met, numbered as the review prompt numbers them. A cited file is read from
   ARTIFACT when the change touched it, else from WORKDIR, its worktree. Nil when the review
   was not asked for evidence (`asks-evidence?`) or DECISION is not an approval."
  [input artifact review decision workdir]
  (let [items   (some-> (criteria/items (:task/acceptance-criteria input)) vec)
        changed (changed-texts artifact)]
    (when (and (asks-evidence? input artifact)
               (contains? llm-response/approval-decisions decision))
      (seq (map (partial finding-text items)
                (evidence/findings (count items) (cited-evidence review)
                                   changed (unchanged-texts workdir changed review)))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (findings {:task/criteria-evidence? true :task/acceptance-criteria ["It logs"]}
            {:code/files [{:path "src/a.clj" :content "(defn go [] (log/append! :x))"}]}
            {:review/criteria-evidence
             [{:criterion 1 :met? true :kind :behavior :file "src/a.clj"
               :quote "(log/append! :x)" :name "append!"}]}
            :approved nil)   ; => nil
  :leave-this-here)
