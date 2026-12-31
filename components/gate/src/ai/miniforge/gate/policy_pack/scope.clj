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
   edits (see `edited-forms`), or quoting code on one, keeps its rule's
   enforcement; one elsewhere in
   a touched file predates the change and becomes a non-blocking warning.
   So does one inside an edited form whose quoted code is, everywhere the
   file holds it, on lines the change leaves alone: the base had it there
   already, and the change did not make it worse (`pre-existing?` has the
   conditions); the governance setting
   [:policy-judge :policy-judge/finding-scope] controls this (see
   `finding-scope`): under :edited-lines (the default) both outside-change
   and pre-existing findings are demoted; under :edited-forms only
   outside-change findings are; under :changed-files no finding is demoted
   for its place in a changed file. A form whose only change is its stratum
   label, as a lint autofix rewrites it, is not edited, wherever the change
   moved it: its code is the base's.

   Each finding names its file under `:file` and its line under `:line`, as
   `semantic-analyzer` reports them, and is first moved to the nearby line
   its quote is on (see `placed`). A finding the gate cannot place blocks
   as before: one with no positive line, one on a line past the file's last
   unless its whole quote is the base's (`pre-existing?`), or one in a file
   whose edits cannot be found because there is no checkout, no base
   resolves, git fails, or the content or its base cannot be read."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.gate.edited-forms :as edited-forms]
   [ai.miniforge.gate.git-change :as git-change]
   [ai.miniforge.gate.policy-pack.artifact :as artifact]
   [ai.miniforge.gate.policy-pack.demotion :as demotion]
   [ai.miniforge.gate.policy-pack.placement :as placement]
   [babashka.fs :as fs]
   [clojure.set :as set]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private scratch-prefix
  "Name prefix of the temp directory holding the base and changed versions
   the gate diffs, so one left behind is recognisable as its own."
  "mf-policy-pack-")

(defn- ^{:stratum 0} judge-entry?
  "True for a violation entry from the LLM judge, whose per-site findings
   sit under `[:violation :violations]`."
  [entry]
  (= :semantic (get-in entry [:violation :type])))

(defn- ^{:stratum 0} outside-change?
  "True when judge FINDING has a line of its file that the file's edited
   lines in SCOPE leave out, and no place the file holds its quote
   (`placement/quote-spans`) is on one of them: a finding that quotes the
   change is about it, wherever it is cited. A quote the file holds only
   with an end inside a longer token counts as quoting the change where it
   is on an edited line that is also one of the file's PARTIAL-LINES, a key
   of its scope. A finding in a file SCOPE does not cover, or on no line of
   the file (none, 0, or past the last), cannot be placed and is not
   outside."
  [scope partial-lines finding]
  (let [{:keys [edited line-count line-texts] :as file-lines} (get scope (:file finding))
        line  (:line finding)
        whole (some-> line-texts (placement/quote-spans finding))
        [spans changed] (if (seq whole)
                          [whole edited]
                          [(some-> line-texts (placement/quote-spans finding {:inside-tokens? true}))
                           (set/intersection edited (get file-lines partial-lines))])]
    (boolean (and edited (pos-int? line) (<= line line-count)
                  (not (contains? edited line))
                  (not-any? (partial placement/span-covers? changed) spans)))))

(defn- ^{:stratum 0} pre-existing?
  "True when judge FINDING has a positive line, the file holds the code it
   quotes, and its line and every place the file holds that code
   (`placement/quote-spans`) are on lines its diff in SCOPE leaves alone
   (`git-change/touched-lines`). The places of a quote the judge cut
   short or left code out of take in the code it left out
   (`placement/quote-spans`), so a change there keeps the finding. A line
   past the file's last says nothing of where the finding is, so there the
   quote alone places it and must be whole (`placement/abridged?`). False
   for a finding with no line or line 0, with no quote, or with a quote the
   file does not hold, and for a file SCOPE does not cover."
  [scope {:keys [line] :as finding}]
  (let [{:keys [line-texts touched line-count]} (get scope (:file finding))
        spans (when (and line-texts touched) (placement/quote-spans line-texts finding))]
    (boolean (and (seq spans)
                  (pos-int? line)
                  (or (<= line line-count) (not (placement/abridged? finding)))
                  (not (contains? touched line))
                  (not-any? (partial placement/span-covers? touched) spans)))))

(defn- ^{:stratum 0} placed
  "Judge FINDING moved to the line its quote is on (see
   `placement/placed-line`); as cited when SCOPE does not cover its file
   or its line is not one of the file's, so it stays unplaceable. A move
   off the lines the change edits or touches onto a line outside them is
   kept only when the whole quote, with no ellipsis (`placement/abridged?`),
   starts there: on a weaker match the finding may be about the change, so
   it keeps the line the judge cited."
  [scope {:keys [line] :as finding}]
  (let [{:keys [line-texts edited touched line-count]} (get scope (:file finding))
        moved   (if (and line-texts (pos-int? line) (<= line line-count))
                  (placement/placed-line line-texts finding)
                  line)
        leaves? (or (and (contains? edited line) (not (contains? edited moved)))
                    (and (contains? touched line) (not (contains? touched moved))))]
    (if (or (= moved line)
            (and leaves?
                 (or (placement/abridged? finding)
                     (not (contains? (set (map first (placement/quote-spans line-texts finding)))
                                     moved)))))
      finding
      (assoc finding :line moved))))

(defn- ^{:stratum 0} file-scope
  "{:edited lines :touched lines :line-count n :line-texts texts} for
   changed FILE ({:path :content}): the lines of the forms the change edits
   and the lines its diff touches (`git-change/touched-lines`), diffed
   against BASE under DIR as NAME, how many lines the file has, trailing
   blank lines included, and the text of each line. The edited forms are
   found with stratum labels removed from the heads of the top-level def
   forms of the file and its base (`edited-forms/without-stratum-labels`),
   so a form that only gained, lost or changed its label is not edited. Nil when the edits cannot be
   placed."
  [ctx base dir name {:keys [path content]}]
  (when (and (string? path) (string? content))
    (when-let [diff (git-change/version-diff ctx base path content dir name)]
      (let [lines      (edited-forms/edited-lines path (edited-forms/without-stratum-labels path content)
                                                  (edited-forms/without-stratum-labels
                                                   path (git-change/base-text ctx base path))
                                                  (set (map first (git-change/added-lines diff))))
            line-texts (vec (str/split-lines content))]
        (when-not (anomaly/anomaly? lines)
          {:line-texts line-texts
           :edited     lines
           :touched    (git-change/touched-lines diff)
           :line-count (+ (count (re-seq #"\n" content))
                          (if (or (= "" content) (str/ends-with? content "\n")) 0 1))})))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} change-scope
  "{path file-scope} (see `file-scope`) for each of ARTIFACT's changed
   files whose edits can be placed against the task base. A file left out
   is judged whole: so is every file when there is no checkout or no base
   resolves."
  [artifact ctx]
  (let [base (when (git-change/checkout? ctx)
               (git-change/resolve-base ctx (git-change/base-candidates artifact ctx)))]
    (if-not base
      {}
      (let [dir (git-change/scratch-dir scratch-prefix)]
        (try
          (into {}
                (keep-indexed (fn [i file]
                                (when-let [placed (file-scope ctx base dir (str i) file)]
                                  [(:path file) placed])))
                (artifact/artifact-changed-files artifact))
          (finally (fs/delete-tree dir)))))))

(defn- ^{:stratum 1} scope-entry
  "Judge violation ENTRY split by SCOPE, each finding first placed on the
   line it quotes (`placed`). When FINDING-SCOPE has :demote-outside? false
   (see `finding-scope/configured`, e.g. :changed-files), all placed
   findings are returned as-is and no position-based demotion runs.
   Otherwise: findings outside the change, then, when FINDING-SCOPE demotes
   them, findings the change left as the base had them (`pre-existing?`),
   are demoted to :warn copies whose messages say so (`demotion/demote`). A
   quote that ends inside a longer token is about the change on the lines
   its diff touches in the forms it edits, or, when FINDING-SCOPE keeps the
   base's findings, on any line of such a form."
  [scope finding-scope {:keys [violation] :as entry}]
  (let [placed-entry (assoc-in entry [:violation :violations]
                               (mapv (partial placed scope) (:violations violation)))]
    (if-not (:demote-outside? finding-scope)
      [placed-entry]
      (let [demote-base? (:demote-pre-existing? finding-scope)
            outside      (partial outside-change? scope (if demote-base? :touched :edited))
            pre-existing (partial pre-existing? scope)]
        (mapcat #(if (and demote-base? (demotion/acting-judge-entry? %))
                   (demotion/demote % pre-existing :policy-pack/pre-existing)
                   [%])
                (demotion/demote placed-entry outside :policy-pack/outside-change))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} scope-violations
  "VIOLATIONS, compiled-rule entries for ARTIFACT, with the judge findings
   that FINDING-SCOPE (see `finding-scope/configured`) demotes moved to
   non-blocking :warn entries: those outside the change's edited lines, and
   those the change left as the base had them. Diffs the change only when
   the judge found something."
  [artifact ctx finding-scope violations]
  (if (some judge-entry? violations)
    (let [scope (change-scope artifact ctx)]
      (vec (mapcat #(if (judge-entry? %) (scope-entry scope finding-scope %) [%]) violations)))
    violations))
