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
(ns hook-timing
  "Optional pre-commit timings on stderr. A missing finish identifies the
   last stage entered when a task exits the process or remains blocked."
  (:import [java.util.concurrent TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private starts
  "Monotonic start times by task in this Babashka invocation."
  (when (and (= "1" (System/getenv "MINIFORGE_HOOK_TIMINGS"))
             (= "pre-commit" (System/getProperty "babashka.task")))
    (atom {})))

(defn- ^{:stratum 0} report! [message]
  (binding [*out* *err*]
    (println "[pre-commit]" message)
    (flush)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} enter!
  "Report a stage before it runs, including stages that never return."
  [stage]
  (when starts
    (swap! starts assoc stage (System/nanoTime))
    (report! (str "start " stage))))

(defn ^{:stratum 1} leave!
  "Report elapsed time without changing the task result."
  [stage]
  (when starts
    (when-let [begin (get @starts stage)]
      (let [ms (.toMillis TimeUnit/NANOSECONDS (- (System/nanoTime) begin))]
        (swap! starts dissoc stage)
        (report! (str "finish " stage " " ms " ms"))))))

(comment
  (enter! (quote poly:check))
  (leave! (quote poly:check)))
