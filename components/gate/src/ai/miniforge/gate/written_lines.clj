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
   [ai.miniforge.gate.edited-forms :as edited-forms]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} holds-cut?
  "True when UNIT spans the whole [start end] CUT."
  [unit [start end]]
  (<= (:start unit) start end (:end unit)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} written-whole?
  "True when a change wrote every line of UNIT: it holds one of CUTS, or it
   holds no WRITTEN line and EDITED holds all of its lines."
  [written edited cuts unit]
  (or (boolean (some (partial holds-cut? unit) cuts))
      (and (not (edited-forms/holds-added? written unit))
           (every? edited (edited-forms/span-lines unit)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} written-lines
  "The set of CONTENT's line numbers a change wrote, given BASE, the set of
   lines it ADDED, as `edited-forms/edited-lines` takes them, and the CUTS
   where it removed more lines than it wrote back (see
   `git-change/cut-spans`): the ADDED lines, and in a form file every line
   of each unit that holds a cut, or that holds no added line and that
   `edited-lines` counts whole, such as a form the change only deleted
   lines from. Any other unit the change wrote a line in counts only that
   line, so a cut counts its form whatever else the change wrote there. A
   line a unit shares with one counted whole still counts. An anomaly when
   CONTENT or BASE cannot be read."
  [path content base added cuts]
  (let [edited (edited-forms/edited-lines path content base added)]
    (if (or (anomaly/anomaly? edited) (not (edited-forms/form-file? path)))
      edited
      (let [written (set added)]
        (into written
              (comp (filter (partial written-whole? written edited cuts))
                    (mapcat edited-forms/span-lines))
              (edited-forms/form-spans content (edited-forms/data-file? path)))))))

;;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; One line rewritten inside a three-line form: that line, not the form.
  (written-lines "src/demo/core.clj" "(ns demo.core)\n(defn b\n  []\n  3)\n"
                 "(ns demo.core)\n(defn b\n  []\n  2)\n" #{4} [])
  ;; => #{4}

  :leave-this-here)
