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
(ns ai.miniforge.compliance-scanner.report
  "EDN delta report and markdown work-spec writers. Both write into the
   scanned repo, whose tree is untrusted, so each write goes through no
   symbolic link (`symlink/create-in-repo!`).

   Layer 0: Path helpers, the guarded write
   Layer 1: Report writers"
  (:require [ai.miniforge.compliance-scanner.symlink :as symlink]
            [clojure.pprint                          :as pprint]))

;------------------------------------------------------------------------------ Layer 0

;; Path helpers
(def ^{:stratum 0} ^:private report-path
  "The EDN compliance report's path under the repo root."
  ".miniforge/compliance-report.edn")

(defn- ^{:stratum 0} work-spec-path
  "The dated markdown work spec's path under the repo root."
  []
  (let [date-str (.format
                  (java.time.format.DateTimeFormatter/ofPattern "yyyy-MM-dd")
                  (java.time.LocalDate/now))]
    (str "docs/compliance/" date-str "-compliance-delta.md")))

(defn- ^{:stratum 0} write-in-repo!
  "Write `text` to `rel-path` under `repo-path`. Returns the path written,
   `repo-path` joined with `rel-path`, or the anomaly of
   `symlink/create-in-repo!` when nothing was written."
  [repo-path rel-path text]
  (or (symlink/create-in-repo! repo-path rel-path text)
      (str repo-path "/" rel-path)))

;------------------------------------------------------------------------------ Layer 1

;; Report writers
(defn ^{:stratum 1} write-report!
  "Write EDN delta report to .miniforge/compliance-report.edn.

   Arguments:
   - delta-report - DeltaReport map
   - repo-path    - string path to repo root

   Returns the path written, or the anomaly of `symlink/create-in-repo!`
   when nothing was written, such as for a path through a symbolic link."
  [delta-report repo-path]
  (write-in-repo! repo-path report-path (with-out-str (pprint/pprint delta-report))))

(defn ^{:stratum 1} write-work-spec!
  "Write markdown work spec to docs/compliance/YYYY-MM-DD-compliance-delta.md.

   Arguments:
   - work-spec - markdown string
   - repo-path - string path to repo root

   Returns the path written, or the anomaly of `symlink/create-in-repo!`
   when nothing was written, such as for a path through a symbolic link."
  [work-spec repo-path]
  (write-in-repo! repo-path (work-spec-path) work-spec))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (write-report!
   {:repo-path      "/tmp/my-repo"
    :standards-path "/tmp/my-repo/.standards"
    :scan-timestamp "2026-04-04T00:00:00Z"
    :summary        {:total-violations 3 :auto-fixable 2
                     :needs-review 1 :files-affected 2 :rules-violated 1}
    :violations     []}
   "/tmp/my-repo")

  (write-work-spec! "# Compliance\n\nNo issues." "/tmp/my-repo")

  :leave-this-here)
