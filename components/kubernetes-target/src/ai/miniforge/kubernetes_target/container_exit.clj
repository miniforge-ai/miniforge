;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.kubernetes-target.container-exit
  "Only current terminal statuses count. API disappearance, lastState,
   deletion timestamps and a terminal phase alone are insufficient."
  (:require [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} groups
  [["containers" "containerStatuses"]
   ["initContainers" "initContainerStatuses"]
   ["ephemeralContainers" "ephemeralContainerStatuses"]])

(def ^{:stratum 0 :private true} terminal-phases #{"Failed" "Succeeded"})

(defn- ^{:stratum 0} names [rows]
  (into #{} (map #(get % "name")) rows))

;; Successful init containers may remain ready after exit. Only current state proves exit.
(defn- ^{:stratum 0} exited? [observation]
  (let [name (get observation "name")
        state (get observation "state")
        terminated (get state "terminated")
        id (get terminated "containerID")]
    (and (string? name) (not (str/blank? name))
         (map? state) (= #{"terminated"} (set (keys state)))
         (int? (get terminated "exitCode"))
         (string? id) (not (str/blank? id))
         (= id (get observation "containerID" id)))))

(defn- ^{:stratum 0} container-id [row]
  (get-in row ["state" "terminated" "containerID"]))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} observations [status]
  (mapcat #(get status (second %)) groups))

(defn- ^{:stratum 1} accounted? [spec status [declarations observations]]
  (let [expected (get spec declarations [])
        seen (get status observations [])]
    (and (vector? expected) (vector? seen)
         (= (count expected) (count seen) (count (names seen)))
         (= (names expected) (names seen))
         (every? exited? seen))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} confirmed-ids [pod required-name]
  (let [spec (get pod "spec")
        status (get pod "status")]
    (when (and (contains? terminal-phases (get status "phase"))
               (= "Never" (get spec "restartPolicy"))
               (every? (partial accounted? spec status) groups)
               (some #(= required-name (get % "name")) (get spec "containers")))
      (let [rows (observations status)
            ids (mapv container-id rows)]
        (when (= (count rows) (count (names rows)) (count (set ids)))
          ids)))))

(comment ::not-proof-of-ownership-or-job-quiescence)
