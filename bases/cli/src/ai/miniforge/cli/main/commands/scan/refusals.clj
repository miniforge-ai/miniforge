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
(ns ai.miniforge.cli.main.commands.scan.refusals
  "Reporting the rules a scan refused. A refused rule was not run, so a
   scan that refused any is incomplete: its findings say nothing about
   that rule. The scan command and pr-review print the same line per rule,
   and the same line per file not scanned because it is, or sits under, a
   symbolic link.

   Layer 0: the line for one refusal or skipped file, one refusal per
            distinct rule
   Layer 1: printing the refusals and the skipped files
   Layer 2: the scan command's incomplete-scan report"
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.cli.main.display :as display]
   [ai.miniforge.cli.messages :as messages]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} refusal-line
  "The line for one refusal: the rule's name and the refusal's message, which
   gives the reason. A `--pack` rule read without the schema may have no id;
   its refusal carries a nil `:rule/id`. A standards directory that did not
   compile refused all its rules, and its message names the directory, so
   that message is the line."
  [{:anomaly/keys [data message]}]
  (if (contains? data :standards-dir)
    message
    (messages/t :scan/rule-refused
                {:rule   (name (or (get data :rule/id) :unknown))
                 :reason message})))

(defn- ^{:stratum 0} skipped-line
  "The line for one file the scan did not read, `{:path p :reason r}`."
  [{:keys [path reason]}]
  (messages/t :scan/file-skipped {:path path :reason (name reason)}))

(defn ^{:stratum 0} distinct-refusals
  "One refusal per distinct `:anomaly/data`, ordered by rule id. Without
   `--pack`, the policy scan and the semantic pass compile the same
   standards, so both refuse the same file."
  [refused]
  (->> refused
       (group-by :anomaly/data)
       vals
       (map first)
       (sort-by #(str (get-in % [:anomaly/data :rule/id])))
       vec))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} print-skipped!
  "Print one line per file in `skipped`, each `{:path p :reason r}`."
  [skipped]
  (doseq [file skipped]
    (display/print-info (skipped-line file))))

(defn ^{:stratum 1} print-refusals!
  "Print one error line per refusal in `refused`."
  [refused]
  (doseq [refusal refused]
    (display/print-error (refusal-line refusal))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} report-incomplete-scan!
  "When `refused` holds a refusal, print each distinct one, then a line
   saying the scan is incomplete, and return an `:invalid-input` anomaly
   (subtype `:anomalies.scan/rules-refused`) carrying them. Nil otherwise."
  [refused]
  (when (seq refused)
    (let [refused (distinct-refusals refused)
          message (messages/t :scan/incomplete {:count (count refused)})]
      (print-refusals! refused)
      (display/print-error message)
      (anomaly/sub-anomaly :invalid-input :anomalies.scan/rules-refused
                           message {:rules-refused refused}))))
