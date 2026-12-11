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
(ns ai.miniforge.llm.protocols.impl.llm-client.group-stops
  "The pending group stops of agent CLIs started in a session of their
   own (`subprocess/stop-group!`), so that miniforge's exit can wait for
   them. Each is enrolled as a promise when its agent is launched
   (`enroll!`), before the agent is registered, and is delivered only
   once the stop has ended (`start!`): an agent that has left the agent
   registry, or whose stop has not yet begun, is still waited for."
  (:require
   [ai.miniforge.llm.protocols.impl.llm-client.settings :as settings]
   [ai.miniforge.subprocess.interface :as subprocess]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defonce ^{:stratum 0
           :doc "The promises of the group stops not yet ended."}
  pending
  (atom #{}))

(def ^{:stratum 0} nanos-per-ms 1000000)

(def ^{:stratum 0} default-slack-ms
  "Slack used when llm/client-defaults.edn leaves
   `[:agent-process :exit-stop-slack-ms]` out: 1 s, the value that file
   ships with."
  1000)

(def ^{:stratum 0} SlackMs
  "The slack is a whole number of milliseconds, 0 or more."
  [:int {:min 0}])

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} slack-ms
  "How much longer than its two grace periods `await!` waits for the
   pending group stops: time for their ps listings. From
   llm/client-defaults.edn; a value that fails `SlackMs` throws when this
   namespace loads, so a bad setting stops startup instead of shutdown."
  (m/coerce SlackMs (get (settings/client-default [:agent-process])
                         :exit-stop-slack-ms
                         default-slack-ms)))

(defn ^{:stratum 1} enroll!
  "A new pending group stop: a promise in `pending` until `finish!`."
  []
  (let [stop (promise)]
    (swap! pending conj stop)
    stop))

(defn ^{:stratum 1} finish!
  "Deliver pending group stop `stop`, then remove it from `pending`: an
   entry leaves only once delivered. For a stop that ran, and for an agent
   whose launch failed."
  [stop]
  (deliver stop true)
  (swap! pending disj stop))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} await!
  "Wait for the pending group stops, taking in stops enrolled while it
   waits, for up to two `grace-ms` periods and `slack-ms` in all: what one
   stop takes at most, apart from a ps that hangs. A stop still pending
   then is left. Miniforge's exit calls this after stopping the registered
   agents, whose stops are enrolled from their launch, so an agent that
   exited and left the registry before the exit began is waited for even
   when its stop has not started."
  [grace-ms]
  (let [deadline-ns (+ (System/nanoTime) (* nanos-per-ms (+ (* 2 grace-ms) slack-ms)))]
    (loop []
      (let [left-ms (quot (- deadline-ns (System/nanoTime)) nanos-per-ms)]
        (when-let [stop (and (pos? left-ms) (first (remove realized? @pending)))]
          (deref stop left-ms nil)
          (recur))))))

(defn ^{:stratum 2} start!
  "Stop what is left of the group `leader` led (`subprocess/stop-group!`)
   on a plain thread, not a `future`: as the agent registry's tree stop,
   it can run while the agent pool is shut down. `stop`, enrolled at the
   agent's launch, is finished when the thread ends, however the stop
   ends; a refusal (`group-refusal`) returns at once. Returns the thread."
  ^Thread [stop leader grace-ms]
  (doto (Thread. ^Runnable (fn []
                             (try
                               (subprocess/stop-group! leader grace-ms)
                               (finally
                                 (finish! stop))))
                 "llm-agent-group-stop")
    (.start)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (await! 1000)
  :leave-this-here)
