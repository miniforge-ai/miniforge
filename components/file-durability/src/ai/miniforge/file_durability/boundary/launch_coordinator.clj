;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.file-durability.boundary.launch-coordinator
  "A single process-local sender prevents a second local open through an aliased lock path."
  (:require [ai.miniforge.file-durability.boundary :as boundary]
            [ai.miniforge.file-durability.boundary.launch-ticket :as ticket]
            [slingshot.slingshot :refer [try+]])
  (:import [java.util.concurrent Semaphore]))

;------------------------------------------------------------------------------ Layer 0

(defonce ^{:stratum 0 :private true :doc "One active handoff plus one waiting turn."}
  slots (Semaphore. 2))

(defonce ^{:stratum 0 :private true} sender (agent nil))

(def ^{:stratum 0 :dynamic true :private true} *sending?* false)

(defn- ^{:stratum 0} perform! [{:keys [id] :as turn} action]
  (if (ticket/pending? turn)
    (binding [*sending?* true] (action turn))
    (boundary/launch-failure id :withdrawn)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} run-turn! [state {:keys [reply id] :as turn} action]
  (let [result (try+ (perform! turn action)
                     (catch Throwable failure
                       (deliver reply (boundary/launch-failure id :uncertain))
                       (throw failure))
                     (finally (.release ^Semaphore slots)))]
    (deliver reply result))
  state)

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} submit! [{:keys [id] :as turn} action]
  (if (or *sending?* (agent-error sender) (not (.tryAcquire ^Semaphore slots)))
    (boundary/launch-failure id :busy)
    (let [queued (try+ (send-off sender run-turn! turn action)
                       (catch Throwable failure
                         (.release ^Semaphore slots)
                         (when (instance? Error failure) (throw failure))))]
      (if queued (ticket/await! turn) (ticket/withdraw! turn)))))

(comment (agent-error sender))
