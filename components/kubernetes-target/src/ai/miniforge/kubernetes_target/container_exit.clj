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

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} distinct-exits? [status]
  (let [all (mapcat #(get status (second %)) groups)]
    (= (count all) (count (names all))
       (count (set (map #(get-in % ["state" "terminated" "containerID"]) all))))))

(defn- ^{:stratum 1} accounted? [spec status [declarations observations]]
  (let [expected (get spec declarations [])
        seen (get status observations [])]
    (and (vector? expected) (vector? seen)
         (= (count expected) (count seen) (count (names seen)))
         (= (names expected) (names seen))
         (every? exited? seen))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} confirmed? [pod required-name]
  (let [spec (get pod "spec")
        status (get pod "status")]
    (and (contains? terminal-phases (get status "phase"))
         (= "Never" (get spec "restartPolicy"))
         (every? (partial accounted? spec status) groups)
         (distinct-exits? status)
         (boolean (some #(= required-name (get % "name")) (get spec "containers"))))))

(comment ::not-proof-of-ownership-or-job-quiescence)
