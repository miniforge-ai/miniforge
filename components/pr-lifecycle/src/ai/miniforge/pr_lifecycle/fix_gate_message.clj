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
(ns ai.miniforge.pr-lifecycle.fix-gate-message
  "The text of a failed fix gate's error, as the fix loop reports it."
  (:require
   [ai.miniforge.gate.interface :as gate]
   [ai.miniforge.redaction.interface :as redaction]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} error-text
  "The text of one failed fix gate's error, redacted. A :secrets-detected
   error is written from its :locations (`gate/secrets-detected-message`)
   with each file name redacted and each commit id as found: a short id
   of digits alone can have a card number's shape, which redaction would
   replace. Any other error's message is redacted whole: the syntax gate
   repeats what the reader could not read."
  [{:keys [type locations message]}]
  (if (and (= :secrets-detected type) (seq locations))
    (gate/secrets-detected-message (mapv #(cond-> % (:file %) (update :file redaction/redact)) locations))
    (some-> message redaction/redact)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (error-text {:type :secrets-detected :locations [{:file "a.txt" :line 1 :commit "123456789015abcdef"}]})
  :leave-this-here)
