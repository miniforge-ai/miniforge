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
(ns ai.miniforge.etl.qualification.files
  "Files the ETL qualification gates work in: the workspace they read and
   the temp directories their runs write to."
  (:require
   [clojure.java.io :as io])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} workspace-root
  "The nearest directory at or above the current one holding
   workspace.edn, or \".\" when none does."
  []
  (loop [dir (.getAbsoluteFile (io/file "."))]
    (cond
      (nil? dir)                              "."
      (.exists (io/file dir "workspace.edn")) (.getPath dir)
      :else                                   (recur (.getParentFile dir)))))

(defn ^{:stratum 0} with-temp-dir
  "Call `f` with a fresh temp directory, deleted afterwards."
  [f]
  (let [dir (.toFile (Files/createTempDirectory "qualification-gate" (make-array FileAttribute 0)))]
    (try
      (f dir)
      (finally
        (doseq [f (reverse (file-seq dir))]
          (io/delete-file f true))))))

(comment
  (with-temp-dir #(.getPath %)))
