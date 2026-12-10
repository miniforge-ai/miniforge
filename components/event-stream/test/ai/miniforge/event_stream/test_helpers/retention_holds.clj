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
(ns ai.miniforge.event-stream.test-helpers.retention-holds
  "Keeps cleanup tests clear of retention holds other components register."
  (:require [ai.miniforge.event-stream.interface :as es]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} without-registered-holds
  "clojure.test fixture: runs `f` with no retention hold but the default,
   then restores the registered ones. An owner registers its hold when its
   namespace loads, and the workflow checkpoint store's keeps an archive
   whose events it cannot read, so without this a cleanup test's result
   depends on which namespaces the JVM loaded before it."
  [f]
  (let [registered (dissoc (methods es/retention-hold) :default)]
    (doseq [hold (keys registered)]
      (remove-method es/retention-hold hold))
    (try (f)
         (finally
           (doseq [[hold method] registered]
             (.addMethod ^clojure.lang.MultiFn es/retention-hold hold method))))))
