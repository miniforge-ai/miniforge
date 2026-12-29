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
(ns ai.miniforge.etl.report
  "What `etl run` says about a run, and the statuses the command exits
   with."
  {:miniforge/runtime :jvm-only}
  (:require
   [ai.miniforge.etl.messages :as msg]
   [ai.miniforge.pipeline-runner.interface :as pr-run]
   [ai.miniforge.schema.interface :as schema]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} successful-exit-code
  "POSIX status returned after a command completes successfully."
  0)

(def ^{:stratum 0} failed-exit-code
  "POSIX status returned when a command cannot complete."
  1)

(def ^{:stratum 0} usage-exit-code
  "POSIX status reserved for help/usage text output."
  2)

(def ^{:stratum 0} partial-exit-code
  "POSIX status of a run that published while it left records out."
  3)

(defn- ^{:stratum 0} partial-run? [result]
  (= :partial (get-in result [:pipeline-run :pipeline-run/status])))

(defn- ^{:stratum 0} sendable?
  "Whether some record may be sent again. One whose delivery is :unknown may
   not, unless its stage says so, so a person has to look at the sink."
  [outcomes]
  (boolean (some #{:failed :not-attempted} (mapcat (comp vals :record/deliveries) outcomes))))

(defn- ^{:stratum 0} resume-hint
  "The line that says how to go on with a run that is not over. A run that
   goes on from the earlier run `recovers` is told to name it again: its
   plan was admitted under that run's key, and is found under it."
  [recovers]
  (if recovers
    (msg/t :run/resume-recovering-hint {:run recovers})
    (msg/t :run/resume-hint)))

(defn- ^{:stratum 0} delivery-line [[stage-name deliveries]]
  (msg/t :run/deliveries
         (merge {:stage stage-name :delivered 0 :failed 0 :unknown 0 :not-attempted 0}
                deliveries)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} record-lines
  "How many records the run had, and what each publish stage did with them."
  [outcomes]
  (let [{:records/keys [total by-verdict by-delivery]} (pr-run/record-counts outcomes)]
    (into [(msg/t :run/records {:total total :rejected (get by-verdict :rejected 0)})]
          (map delivery-line)
          (sort-by key by-delivery))))

(defn ^{:stratum 1} exit-code
  "The status `etl run` exits with for `result`. A partial run has its own,
   so a script can tell it from a complete one."
  [result]
  (cond
    (schema/failed? result) failed-exit-code
    (partial-run? result)   partial-exit-code
    :else                   successful-exit-code))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run-lines
  "The lines that tell a person how the run of `result` ended: also how
   many stages a resumed run found ended, and, for a run that is not over,
   how to go on with it in the place of how to recover it."
  [{:keys [pipeline-run error] :run/keys [resumed-stages unfinished?] :as result}]
  (let [{:pipeline-run/keys [id status stage-runs record-outcomes recovers]} pipeline-run
        path    (:outcomes/path result)
        recover (and path (not unfinished?) (sendable? record-outcomes))
        heading (if (partial-run? result) :run/partial :run/complete)]
    (cond-> (if (schema/succeeded? result)
              [(msg/t heading)
               (msg/t :run/run-id {:value id})
               (msg/t :run/status {:value status})
               (msg/t :run/stages {:value (count stage-runs)})]
              [(msg/t :run/failed)])
      resumed-stages        (conj (msg/t :run/resumed {:value resumed-stages}))
      error                 (conj (msg/t :run/error {:value error}))
      (seq record-outcomes) (into (record-lines record-outcomes))
      path                  (conj (msg/t :run/outcomes {:path path}))
      recover               (conj (msg/t :run/recover-hint {:run id}))
      unfinished?           (conj (resume-hint recovers)))))

(comment
  (run-lines (schema/failure :pipeline-run "no such file")))
