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
   change wrote in predates the change."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.gate.edited-forms :as edited-forms]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} written-lines
  "The set of CONTENT's line numbers a change wrote, given BASE and the set
   of lines it ADDED, as `edited-forms/edited-lines` takes them: the ADDED
   lines, and in a form file every line of a unit `edited-lines` counts as
   edited that holds none of them, such as a form the change only deleted
   lines from. A unit the change wrote a line in counts only that line. An
   anomaly when CONTENT or BASE cannot be read."
  [path content base added]
  (let [edited (edited-forms/edited-lines path content base added)]
    (if (or (anomaly/anomaly? edited) (not (edited-forms/form-file? path)))
      edited
      (let [written (set added)
            touched (into #{}
                          (comp (filter (partial edited-forms/holds-added? written))
                                (mapcat edited-forms/span-lines))
                          (edited-forms/form-spans content (edited-forms/data-file? path)))]
        (into written (remove touched) edited)))))
