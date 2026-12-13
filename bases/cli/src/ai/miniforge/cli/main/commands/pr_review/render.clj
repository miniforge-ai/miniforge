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
(ns ai.miniforge.cli.main.commands.pr-review.render
  "Text the pr-review command prints or posts: the comment table's layout
   and the review summary body. Split out of `commands.pr-review` (rule
   210: that namespace measured 5 layers, max 3).

   Layer 0: column widths, the summary body
   Layer 1: the table's header and row formats and separator row"
  (:require
   [ai.miniforge.cli.messages :as messages]))

;------------------------------------------------------------------------------ Layer 0

;; ── Table layout for emit-table ──────────────────────────────────────
;; Column widths (chars). Tuned for 100-col terminals: file paths get
;; the bulk, line is 6 (covers up to a million-line file), severity is
;; 12 (longest keyword name like ":warning" plus padding), rule trails
;; with no fixed width.
(def ^{:stratum 0} ^:private file-col-width      60)

(def ^{:stratum 0} ^:private line-col-width      6)

(def ^{:stratum 0} ^:private severity-col-width  12)

(defn ^{:stratum 0} review-summary-body
  "Build the markdown body for the posted PR review from the
   pr-review result's summary."
  [{:pr-review/keys [summary]}]
  (messages/t :pr/review-summary
              {:total        (:total summary)
               :auto-fixable (:auto-fixable summary)
               :needs-review (:needs-review summary)
               :files        (:files-affected summary)
               :rules        (:rules-violated summary)}))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} table-header-fmt
  (str "%-" file-col-width "s %-" line-col-width "s %-" severity-col-width "s %s%n"))

(def ^{:stratum 1} table-row-fmt
  (str "%-" file-col-width "s %-" line-col-width "d %-" severity-col-width "s %s%n"))

(defn ^{:stratum 1} separator-row
  "Build the dashed underline row used between header and body."
  []
  (let [dashes (fn [n] (apply str (repeat n "-")))]
    (str (dashes file-col-width) " "
         (dashes line-col-width) " "
         (dashes severity-col-width) " ----")))
