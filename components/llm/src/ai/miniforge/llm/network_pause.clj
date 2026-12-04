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
(ns ai.miniforge.llm.network-pause
  "Probe statuses that say nothing about whether the provider is reachable.
   Each pauses network-drop detection instead of counting toward a drop,
   and is logged once when it starts and once when it ends."
  (:require [ai.miniforge.llm.messages :as msg]
            [ai.miniforge.llm.network-health :as nh]
            [ai.miniforge.logging.interface :as log]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} log-proxy-auth-required!
  [logger probe-url]
  (let [proxy (or (nh/probe-proxy-host probe-url (System/getenv))
                  (msg/t :network-monitor.system/unknown-proxy))
        data {:proxy proxy
              :probe-url probe-url}
        message (msg/t :network-monitor.system/proxy-auth-required data)]
    (log/warn logger :system :llm/network-probe-proxy-auth-required
              {:message message
               :data data})))

(defn- ^{:stratum 0} log-probe-untrusted!
  [logger probe-url]
  (let [data {:probe-url probe-url}
        message (msg/t :network-monitor.system/probe-untrusted data)]
    (log/warn logger :system :llm/network-probe-untrusted
              {:message message
               :data data})))

(defn- ^{:stratum 0} log-pause-ended!
  "The entry names the status that ended the pause and does not claim the
   probe got through: it may be :unreachable, in the same probe that
   declares a drop. When `replaced?` (that status begins another pause),
   it says detection stays paused instead of resumed."
  [logger probe-url status replaced? {:keys [ended-event resumed-message replaced-message]}]
  (let [data {:probe-url probe-url
              :status status}
        message-key (if replaced? replaced-message resumed-message)
        message (msg/t message-key data)]
    (log/info logger :system ended-event
              {:message message
               :data data})))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} ^:private pauses
  "Each status that pauses detection, with how its start is logged (the
   context differs per pause) and the event that logs its end (alike for
   every pause), with one message for detection resuming and one for
   another pause taking over."
  {:proxy-auth-required
   {:log-started! log-proxy-auth-required!
    :ended-event :llm/network-probe-proxy-auth-cleared
    :resumed-message :network-monitor.system/proxy-auth-cleared
    :replaced-message :network-monitor.system/proxy-auth-replaced}

   :probe-untrusted
   {:log-started! log-probe-untrusted!
    :ended-event :llm/network-probe-untrusted-cleared
    :resumed-message :network-monitor.system/probe-untrusted-cleared
    :replaced-message :network-monitor.system/probe-untrusted-replaced}})

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} pause-status
  "`status` when it pauses network-drop detection, else nil."
  [status]
  (when (contains? pauses status)
    status))

(defn ^{:stratum 2} log-pause-change!
  "Log the end of the pause in effect (`paused`, nil for none) and the
   start of the one `status` begins, if any. Call only when the two
   differ, so a pause is logged once each way however many probes it
   lasts. When one pause replaces another, the end of the first is logged
   first and says detection stays paused."
  [logger probe-url paused status]
  (some->> (get pauses paused)
           (log-pause-ended! logger probe-url status (contains? pauses status)))
  (when-let [log-started! (get-in pauses [status :log-started!])]
    (log-started! logger probe-url)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (pause-status :probe-untrusted)
  ;; => :probe-untrusted
  (pause-status :unreachable)
  ;; => nil
  :leave-this-here)
