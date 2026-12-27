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
(ns stratum.lifecycle
  "Interrupt overdue socket operations. Retire the listener if a parser ignores cancellation."
  (:require [stratum.policy :as policy]
            [stratum.wire :as wire]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} stop! [^Thread worker]
  (let [interrupted (Thread/interrupted)
        timeout (:stratum/shutdown-ms @policy/settings)]
    (try
      (.interrupt worker)
      (.join worker (long timeout))
      (wire/check! (not (.isAlive worker)) :stratum/shutdown-timeout)
      (finally (when interrupted (.interrupt (Thread/currentThread)))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} with-worker! [task wait!]
  ;; No reply means a tool error. Never forward parser exceptions across the socket.
  (let [worker (Thread. ^Runnable (bound-fn [] (try (task) (catch Exception _ nil))))]
    (.setDaemon worker true)
    (.start worker)
    (try
      (wait! worker)
      (finally (stop! worker)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} within! [timeout-ms task]
  (with-worker! task #(.join ^Thread % (long timeout-ms))))
