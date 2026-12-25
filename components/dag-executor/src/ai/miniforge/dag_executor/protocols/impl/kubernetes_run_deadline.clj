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
(ns ai.miniforge.dag-executor.protocols.impl.kubernetes-run-deadline
  "A Kubernetes capsule bounded by its run's deadline (N11 §2.2):
   env-config's :deadline-ms, the epoch millisecond the run must end by.
   The Job's activeDeadlineSeconds gets no more than the time left when
   it is built, and the Job's creation, the wait for its pod and the
   pod's observation each no more than the time left when they start.
   nil means no deadline, and nothing changes."
  (:require [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
            [ai.miniforge.dag-executor.result :as result]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private request-keys
  "The executor settings that bound one acquisition step, in milliseconds."
  [:kubernetes/creation-request-timeout-ms
   :kubernetes/pod-observation-request-timeout-ms
   :kubernetes/pod-ready-timeout-ms])

(defn ^{:stratum 0} now-ms
  "The clock the bounds read: the epoch millisecond now."
  []
  (System/currentTimeMillis))

(defn ^{:stratum 0} ms-left
  "The milliseconds left at NOW-MS before ENV-CONFIG's :deadline-ms; nil
   without one."
  [env-config now-ms]
  (some-> (get env-config :deadline-ms) (- now-ms)))

(defn ^{:stratum 0} passed-result
  "The result of an acquisition refused because ENV-CONFIG's :deadline-ms
   had passed: the standard :timeout code, and no Job is created."
  [env-config]
  (result/err :timeout (messages/t :kubernetes/deadline-passed)
              {:surface :acquire-environment! :deadline-ms (get env-config :deadline-ms)}))

(defn ^{:stratum 0} bounded-resources
  "RESOURCES with :resources/timeout-seconds, the Job's
   activeDeadlineSeconds, for a run LEFT-MS before its deadline: the time
   left, rounded up to whole seconds, or the task's own timeout when it
   set one (EXPLICIT?) and that is sooner. So Kubernetes ends the Job by
   the run's deadline, and a task without a timeout of its own lives as
   long as its run. Without LEFT-MS, RESOURCES are unchanged: the task's
   timeout, else the packaged 3600 (N11 §5.3)."
  [resources explicit? left-ms]
  (if left-ms
    (let [left-seconds (long (Math/ceil (/ left-ms 1000.0)))]
      (assoc resources :resources/timeout-seconds
             (cond-> left-seconds
               explicit? (min (:resources/timeout-seconds resources)))))
    resources))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} bounded-config
  "CONFIG with the Job's creation request, the pod observation request
   and the wait for the pod each cut to LEFT-MS, and at least 1 ms, since
   a timeout of 0 can read as no bound; a sooner setting is kept, and
   CONFIG is unchanged without LEFT-MS."
  [config left-ms]
  (if left-ms
    (let [cap (max 1 left-ms)]
      (reduce #(update %1 %2 min cap) config request-keys))
    config))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} step-config
  "CONFIG for an acquisition step that starts now, bounded by the time
   left before ENV-CONFIG's :deadline-ms (`bounded-config`), so a later
   step gets only what the earlier ones left."
  [config env-config]
  (bounded-config config (ms-left env-config (now-ms))))

(comment
  (bounded-resources {:resources/timeout-seconds 3600} false 90500))
