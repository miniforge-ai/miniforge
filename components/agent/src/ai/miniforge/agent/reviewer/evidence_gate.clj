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
  "The evidence gate on the review of a spec's whole change: an approval stands
   only when its cited evidence shows each acceptance criterion met, in a file the
   change touched or, for one met before the change, a file it left alone."
  (:require [clojure.java.io :as io]
            [ai.miniforge.agent.acceptance-criteria :as criteria]
            [ai.miniforge.agent.file-artifacts :as file-artifacts]
            [ai.miniforge.agent.messages :as msg]
            [ai.miniforge.agent.reviewer.criteria-evidence :as evidence]
            [ai.miniforge.agent.reviewer.llm-response :as llm-response]
            [slingshot.slingshot :refer [try+]]))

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
  "The most bytes of left-alone cited files one review reads: past any source file, far under its heap."
  (* 4 1024 1024))

(defn- ^{:stratum 0} normal-path [path]
  (try+
    (.replace (str (.normalize (.toPath (java.io.File. ^String path)))) java.io.File/separatorChar \/)
    ;; Babashka has no InvalidPathException; it extends IllegalArgumentException.
    (catch IllegalArgumentException _ path)))

(defn- ^{:stratum 0} text-file? [{:keys [path content]}]
  (and (string? path) (string? content)))

(defn ^{:stratum 0} left-alone-root
  "The directory a cited file the change left alone is read from: the run's host worktree.
   Nil in governed mode, where the change is in the capsule's checkout and the host
   worktree holds the base, so no file the change left alone is read."
  [context]
  (when-not (= :governed (:execution/mode context))
    (or (:execution/worktree-path context) (:worktree-path context))))

(defn ^{:stratum 0} blocking-issues
  "FINDINGS as blocking review issues: the implementer's repair feedback."
  [findings]
  (mapv (partial hash-map :severity :blocking :description) findings))

(defn- ^{:stratum 0} keep-within-limit [limit workdir {:keys [kept bytes] :as read} path]
  (try+
    (let [total (+ bytes (.length (.getCanonicalFile (java.io.File. (io/file workdir) ^String path))))]
      (cond-> read (<= total limit) (assoc :kept (conj kept path) :bytes total)))
    (catch java.io.IOException _ read)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} changed-texts [artifact]
  (into {} (comp (filter text-file?) (map (juxt (comp normal-path :path) :content))) (:code/files artifact)))

(defn ^{:stratum 1} cited-evidence
  "The evidence entries REVIEW cites, each cited path in its normal form with `/` between its
   parts on every platform, the form the change's own paths are compared in, so that `./a.clj`
   and `b/../a.clj` name `a.clj`; nil when `:review/criteria-evidence` is not a list."
  [review]
  (let [cited (:review/criteria-evidence review)]
    (when (sequential? cited) (mapv #(cond-> % (string? (:file %)) (update :file normal-path)) cited))))

(defn- ^{:stratum 1} unchanged-texts [workdir changed cited]
  (let [left-alone (->> cited (keep :file) (filter string?) distinct (remove changed))
        readable   (:kept (reduce (partial keep-within-limit max-evidence-bytes workdir) {:kept [] :bytes 0} left-alone))]
    (into {} (map (juxt :path :content)) (file-artifacts/rehydrate-files workdir readable))))

(defn- ^{:stratum 1} finding-text [items {:keys [criterion problem] :as finding}]
  (let [cited (:entry finding)]
    (msg/t :reviewer.evidence/finding
           {:n         criterion
            :criterion (criteria/bullet-text (nth items (dec criterion)))
            :reason    (msg/t (reason-keys problem)
                              {:file (:file cited) :name (:name cited)})})))

(defn ^{:stratum 1} asks-evidence?
  "True when the review of ARTIFACT must cite evidence for each of INPUT's acceptance
   criteria: INPUT asks for it and has criteria, and the change touched a file with content."
  [input artifact]
  (boolean (and (:task/criteria-evidence? input)
                (criteria/items (:task/acceptance-criteria input))
                (some text-file? (:code/files artifact)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} findings
  "A blocking issue per acceptance criterion REVIEW does not show met, numbered as its prompt
   numbers them, reading a cited file from ARTIFACT if the change touched it, else from
   WORKDIR, the run's `left-alone-root`, which reads none when nil.
   Nil unless the review was asked for evidence (`asks-evidence?`) and DECISION is an approval."
  [input artifact review decision workdir]
  (let [items   (some-> (criteria/items (:task/acceptance-criteria input)) vec)
        changed (changed-texts artifact)
        cited   (cited-evidence review)]
    (when (and (asks-evidence? input artifact)
               (contains? llm-response/approval-decisions decision))
      (seq (map (partial finding-text items)
                (evidence/findings (count items) cited changed (unchanged-texts workdir changed cited)))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (findings {:task/criteria-evidence? true :task/acceptance-criteria ["It logs"]}
            {:code/files [{:path "src/a.clj" :content "(defn go [] (log/append! :x))"}]}
            {:review/criteria-evidence
             [{:criterion 1 :met? true :kind :behavior :file "src/a.clj"
               :quote "(log/append! :x)" :name "append!"}]}
            :approved nil)   ; => nil
  :leave-this-here)
