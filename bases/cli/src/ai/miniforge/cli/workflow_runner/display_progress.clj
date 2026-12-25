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
(ns ai.miniforge.cli.workflow-runner.display-progress
  "Live progress printing driven by an event-stream subscription."
  (:require
   [ai.miniforge.cli.workflow-runner.display-event-line :as event-line]
   [ai.miniforge.event-stream.interface :as es]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} start-progress!
  "Subscribe to lifecycle events and print a concise progress line on
   stdout for each, unless `quiet?`, which a run sets for --quiet and for
   --json. A security warning (`format-warning-line`) prints on stderr in
   every mode: quiet hides progress, not a warning, and stderr keeps it out
   of --json's stdout. Returns a cleanup function."
  [event-stream quiet?]
  (if (nil? event-stream)
    (fn [] nil)
    (let [sub-id (keyword (str "progress-" (random-uuid)))
          last-line (atom nil)]
      (es/subscribe! event-stream sub-id
                     (fn [event]
                       (if-let [warning (event-line/format-warning-line event)]
                         (binding [*out* *err*]
                           (println warning)
                           (flush))
                         (when-let [line (when-not quiet? (event-line/format-event-line event))]
                           ;; Deduplicate back-to-back duplicates from layered emitters.
                           (when-not (= line @last-line)
                             (reset! last-line line)
                             (println line)
                             (flush))))))
      (fn []
        (es/unsubscribe! event-stream sub-id)))))
