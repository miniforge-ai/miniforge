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
(ns ai.miniforge.gate.policy-pack.scope
  "Scopes LLM-judge findings to the change: a finding on a line the change
   edits keeps its rule's enforcement; one elsewhere in a touched file
   predates the change and becomes a non-blocking warning. How far the
   change reaches is the governance setting [:policy-judge :finding-scope]:
   :edited-lines, the default, is the lines the change wrote and any form
   it only deleted lines from (`written-lines/written-lines`); :edited-forms
   is every top-level form the change edits (`edited-forms/edited-lines`).

   Each finding names its file under `:file` and its line under `:line`, as
   `semantic-analyzer` reports them, and is first moved to the nearby line
   its quote is on (see `placement`). A finding the gate cannot place blocks
   as before: one with no positive line or a line past the file's last, or
   in a file whose edits cannot be found because there is no checkout, no
   base resolves, git fails, or the content or its base cannot be read."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.gate.edited-forms :as edited-forms]
   [ai.miniforge.gate.git-change :as git-change]
   [ai.miniforge.gate.messages :as msg]
   [ai.miniforge.gate.policy-pack.artifact :as artifact]
   [ai.miniforge.gate.policy-pack.demotion :as demotion]
   [ai.miniforge.gate.policy-pack.placement :as placement]
   [ai.miniforge.gate.written-lines :as written-lines]
   [ai.miniforge.response.interface :as response]
   [babashka.fs :as fs]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private scratch-prefix
  "Name prefix of the temp directory holding the base and changed versions
   the gate diffs, so one left behind is recognisable as its own."
  "mf-policy-pack-")

(def ^{:stratum 0} ^:private finding-scopes
  "Each value [:policy-judge :finding-scope] may take: the lines of a
   changed file it counts as edited, and the message a finding outside them
   is demoted with."
  {:edited-lines {:edited-fn written-lines/written-lines :message :policy-pack/outside-written-lines}
   :edited-forms {:edited-fn edited-forms/edited-lines :message :policy-pack/outside-change}})

(defn- ^{:stratum 0} judge-entry?
  "True for a violation entry from the LLM judge, whose per-site findings
   sit under `[:violation :violations]`."
  [entry]
  (= :semantic (get-in entry [:violation :type])))

(defn- ^{:stratum 0} outside-change?
  "True when judge FINDING has a line of its file that the file's edited
   lines in SCOPE leave out. A finding in a file SCOPE does not cover, or on
   no line of the file (none, 0, or past the last), cannot be placed and is
   not outside."
  [scope finding]
  (let [{:keys [edited line-count]} (get scope (:file finding))
        line (:line finding)]
    (boolean (and edited (pos-int? line) (<= line line-count)
                  (not (contains? edited line))))))

(defn- ^{:stratum 0} placed
  "Judge FINDING moved to the line its quote is on (see
   `placement/placed-line`); as cited when SCOPE does not cover its file."
  [scope finding]
  (if-let [line-texts (get-in scope [(:file finding) :line-texts])]
    (assoc finding :line (placement/placed-line line-texts finding))
    finding))

(defn- ^{:stratum 0} file-scope
  "{:edited lines :line-count n :line-texts texts} for changed FILE ({:path
   :content}): the lines the change edits by EDITED-FN (see `finding-scopes`),
   diffed against BASE under DIR as NAME, how many lines the file has,
   trailing blank lines included, and the text of each line. Nil when the
   edits cannot be placed."
  [ctx base dir name edited-fn {:keys [path content]}]
  (when (and (string? path) (string? content))
    (when-let [diff (git-change/version-diff ctx base path content dir name)]
      (let [lines      (edited-fn path content
                                  (git-change/base-text ctx base path)
                                  (set (map first (git-change/added-lines diff))))
            line-texts (vec (str/split-lines content))]
        (when-not (anomaly/anomaly? lines)
          {:line-texts line-texts
           :edited     lines
           :line-count (+ (count (re-seq #"\n" content))
                          (if (or (= "" content) (str/ends-with? content "\n")) 0 1))})))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} finding-scope
  "The `finding-scopes` entry GOVERNANCE, the :policy-judge governance
   config, names under :finding-scope. Throws an :anomalies/incorrect
   anomaly naming the value when it names none, so a mistyped setting fails
   the gate instead of scoping findings some other way."
  [governance]
  (let [value (:finding-scope governance)]
    (or (get finding-scopes value)
        (response/throw-anomaly! :anomalies/incorrect
                                 (msg/t :policy-pack/unknown-finding-scope {:value (pr-str value)})
                                 {:policy-judge/finding-scope value}))))

(defn- ^{:stratum 1} change-scope
  "{path file-scope} (see `file-scope`) for each of ARTIFACT's changed
   files whose edits by EDITED-FN can be placed against the task base. A
   file left out is judged whole: so is every file when there is no
   checkout or no base resolves."
  [artifact ctx edited-fn]
  (let [base (when (git-change/checkout? ctx)
               (git-change/resolve-base ctx (git-change/base-candidates artifact ctx)))]
    (if-not base
      {}
      (let [dir (git-change/scratch-dir scratch-prefix)]
        (try
          (into {}
                (keep-indexed (fn [i file]
                                (when-let [placed (file-scope ctx base dir (str i) edited-fn file)]
                                  [(:path file) placed])))
                (artifact/artifact-changed-files artifact))
          (finally (fs/delete-tree dir)))))))

(defn- ^{:stratum 1} scope-entry
  "Judge violation ENTRY split by SCOPE, each finding first placed on the
   line it quotes (`placed`): findings outside the change are demoted to a
   :warn copy whose message, MESSAGE-KEY, says so (`demotion/demote`)."
  [scope message-key {:keys [violation] :as entry}]
  (demotion/demote (assoc-in entry [:violation :violations]
                             (mapv (partial placed scope) (:violations violation)))
                   (partial outside-change? scope)
                   message-key))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} scope-violations
  "VIOLATIONS, compiled-rule entries for ARTIFACT, with each judge finding
   outside the change's edited lines moved to a non-blocking :warn entry.
   Reads the finding scope setting and diffs the change only when the judge
   found something; throws when the setting names no scope (`finding-scope`)."
  [artifact ctx violations]
  (if (some judge-entry? violations)
    (let [{:keys [edited-fn message]} (finding-scope (config/load-governance-config :policy-judge))
          scope (change-scope artifact ctx edited-fn)]
      (vec (mapcat #(if (judge-entry? %) (scope-entry scope message %) [%]) violations)))
    violations))
