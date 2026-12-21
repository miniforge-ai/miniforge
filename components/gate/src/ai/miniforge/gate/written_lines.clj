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
(ns ai.miniforge.gate.written-lines
  "The lines a change wrote, the narrower reading of what it edits than
   `edited-forms/edited-lines`: a finding on another line of a form the
   change wrote in predates the change, unless the change also cut lines
   from that form."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.gate.edited-forms :as edited-forms]
   [ai.miniforge.gate.git-change :as git-change]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} surviving-unit
  "The unit of CONTENT-UNITS that BASE-UNIT became, given the HUNKS between
   them and the set of old-version lines they REMOVED: the one holding the
   most of BASE-UNIT's other lines where they now are, the first on a tie.
   Nil when none holds any, as when the change removed or rewrote all of
   BASE-UNIT."
  [hunks removed content-units base-unit]
  (let [kept (map (partial git-change/new-line hunks)
                  (remove removed (edited-forms/span-lines base-unit)))]
    (->> content-units
         (map (juxt identity #(edited-forms/lines-held % kept)))
         (filter (comp pos? second))
         (sort-by (comp - second))
         ffirst)))

(defn- ^{:stratum 0} loses-lines?
  "True when HUNK removes more lines of BASE-UNIT than it writes into UNIT,
   the unit BASE-UNIT became."
  [base-unit unit hunk]
  (> (edited-forms/lines-held base-unit (git-change/removed-lines hunk))
     (edited-forms/lines-held unit (git-change/hunk-added-lines hunk))))

(defn- ^{:stratum 0} written-whole?
  "True when a change wrote every line of UNIT: it is one of CUT, or it
   holds no WRITTEN line and EDITED holds all of its lines."
  [written edited cut unit]
  (or (contains? cut unit)
      (and (not (edited-forms/holds-added? written unit))
           (every? edited (edited-forms/span-lines unit)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} cut-units
  "The units of CONTENT-UNITS a change cut lines from: each the unit a unit
   of BASE-UNITS became, when one of HUNKS removes more lines of the base
   unit than it writes into that unit. Lines a hunk rewrites one for one
   cut nothing, and a base unit the change removed whole cuts none of its
   neighbours."
  [hunks base-units content-units]
  (let [removed (into #{} (mapcat git-change/removed-lines) hunks)]
    (set (for [base-unit base-units
               :when (pos? (edited-forms/lines-held base-unit removed))
               :let  [unit (surviving-unit hunks removed content-units base-unit)]
               :when (and unit (some (partial loses-lines? base-unit unit) hunks))]
           unit))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} written-lines
  "The set of CONTENT's line numbers a change wrote, given BASE, the set of
   lines it ADDED, as `edited-forms/edited-lines` takes them, and the HUNKS
   of its diff (see `git-change/hunks`): the ADDED lines, and in a form
   file every line of each unit the change cut lines from (see
   `cut-units`), or that holds no added line and that `edited-lines`
   counts whole, such as a form the change only deleted lines from. Any
   other unit the change wrote a line in counts only that line. A line a
   unit shares with one counted whole still counts. An anomaly when
   CONTENT or BASE cannot be read."
  [path content base added hunks]
  (let [edited (edited-forms/edited-lines path content base added)]
    (if (or (anomaly/anomaly? edited) (not (edited-forms/form-file? path)))
      edited
      (let [data?      (edited-forms/data-file? path)
            units      (edited-forms/form-spans content data?)
            base-units (if base (edited-forms/form-spans base data?) [])
            written    (set added)]
        (into written
              (comp (filter (partial written-whole? written edited (cut-units hunks base-units units)))
                    (mapcat edited-forms/span-lines))
              units)))))

;;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; One line rewritten inside a three-line form: that line, not the form.
  (written-lines "src/demo/core.clj" "(ns demo.core)\n(defn b\n  []\n  3)\n"
                 "(ns demo.core)\n(defn b\n  []\n  2)\n" #{4} [])
  ;; => #{4}

  :leave-this-here)
