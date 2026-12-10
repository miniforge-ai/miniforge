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
(ns catalog-test-runner
  "Credential-free regression runner launched in the frozen product checkout."
  (:require [clojure.edn :as edn]
            [clojure.test :as test]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} -main [manifest output]
  (let [{:keys [namespaces paths]} (edn/read-string (slurp manifest))]
    (doseq [namespace namespaces] (when (find-ns namespace) (remove-ns namespace)))
    (doseq [path paths] (load-file path))
    (let [counts (apply test/run-tests namespaces)]
      (spit output (pr-str counts))
      (System/exit (if (zero? (+ (:fail counts) (:error counts))) 0 1)))))
