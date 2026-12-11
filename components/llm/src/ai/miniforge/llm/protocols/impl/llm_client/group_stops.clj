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
  "The group stops of agent CLIs that have exited (`subprocess/stop-group!`),
   each on a thread of its own, kept while they run so that miniforge's
   exit can wait for them: an agent that exited just before that exit has
   left the agent registry, but its group may still be being stopped."
  (:require
   [ai.miniforge.subprocess.interface :as subprocess]))

;------------------------------------------------------------------------------ Layer 0

(defonce ^{:stratum 0
           :doc "The group stop threads still running."}
  running
  (atom #{}))

(def ^{:stratum 0} nanos-per-ms 1000000)

(def ^{:stratum 0} slack-ms
  "How much longer than its two grace periods `await!` waits for the group
   stops still running: time for their two ps listings."
  1000)

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} start!
  "Stop what is left of the group `leader` led (`subprocess/stop-group!`)
   on a plain thread, not a `future`: as the agent registry's tree stop,
   it can run while the agent pool is shut down. The thread is in
   `running` until it ends, removed in `finally`. Returns the thread."
  ^Thread [leader grace-ms]
  (let [t (Thread. ^Runnable (fn []
                               (try
                                 (subprocess/stop-group! leader grace-ms)
                                 (finally
                                   (swap! running disj (Thread/currentThread)))))
                   "llm-agent-group-stop")]
    (swap! running conj t)
    (.start t)
    t))

(defn ^{:stratum 1} await!
  "Wait for the group stops in `running`, one at a time, taking in stops
   that start while it waits, for up to two `grace-ms` periods and
   `slack-ms` in all: what one stop takes at most, apart from a ps that
   hangs. A stop still running then is left. Miniforge's exit calls this
   after stopping the registered agents. A group stop that starts after
   the wait ends, for an agent that exit stop ended, is not waited for;
   the exit stop has already ended that agent's listed descendants."
  [grace-ms]
  (let [deadline-ns (+ (System/nanoTime) (* nanos-per-ms (+ (* 2 grace-ms) slack-ms)))]
    (loop []
      (let [left-ms (quot (- deadline-ns (System/nanoTime)) nanos-per-ms)]
        (when-let [^Thread t (and (pos? left-ms) (first @running))]
          (.join t left-ms)
          (when-not (.isAlive t)
            (swap! running disj t))
          (recur))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (await! 1000)
  :leave-this-here)
