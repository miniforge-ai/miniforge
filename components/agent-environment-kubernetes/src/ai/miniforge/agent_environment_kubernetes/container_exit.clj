;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.agent-environment-kubernetes.container-exit
  "Only current terminal statuses count. API disappearance, lastState,
   deletion timestamps and a terminal phase alone are insufficient."
  (:require [ai.miniforge.agent-environment-kubernetes.manifests :as manifests]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} groups
  [[:containers :containerStatuses]
   [:initContainers :initContainerStatuses]
   [:ephemeralContainers :ephemeralContainerStatuses]])

(def ^{:stratum 0 :private true} terminal-phases #{"Failed" "Succeeded"})

;; Successful init containers may remain ready after exit. Only current state proves exit.
(defn- ^{:stratum 0} exited? [{:keys [state name]}]
  (let [{:keys [exitCode containerID]} (:terminated state)]
    (and (string? name) (not (str/blank? name))
         (map? state) (= #{:terminated} (set (keys state)))
         (int? exitCode) (string? containerID) (not (str/blank? containerID)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} distinct-exits? [status]
  (let [all (mapcat #(get status (second %)) groups)]
    (= (count all) (count (set (map :name all)))
       (count (set (map #(get-in % [:state :terminated :containerID]) all))))))

(defn- ^{:stratum 1} accounted? [spec status [declarations observations]]
  (let [expected (get spec declarations [])
        seen (get status observations [])]
    (and (vector? expected) (vector? seen)
         (= (count expected) (count seen) (count (set (map :name seen))))
         (= (set (map :name expected)) (set (map :name seen)))
         (every? exited? seen))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} confirmed? [{:keys [spec status]}]
  (and (contains? terminal-phases (:phase status))
       (= manifests/restart-policy (:restartPolicy spec))
       (every? (partial accounted? spec status) groups)
       (distinct-exits? status)
       (boolean (some #(= manifests/container-name (:name %)) (:containers spec)))))

(comment (confirmed? {}))
