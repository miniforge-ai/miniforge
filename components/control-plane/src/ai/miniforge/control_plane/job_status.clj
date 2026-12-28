;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.control-plane.job-status
  "Require terminal controller evidence consistent with the observed task Pods.")

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} outcomes #{"Complete" "Failed"})

(defn- ^{:stratum 0} condition? [entry]
  (and (string? (get entry "type"))
       (contains? #{"True" "False"} (get entry "status"))))

(defn- ^{:stratum 0} inactive? [status]
  (let [pending (get status "uncountedTerminatedPods" {})]
    (and (every? #(= 0 (get status % 0)) ["active" "ready" "terminating"])
         (map? pending)
         (every? #(= [] (get pending % [])) ["failed" "succeeded"]))))

(defn- ^{:stratum 0} consistent? [status pods]
  (let [counts (frequencies (map #(get-in % ["status" "phase"]) pods))]
    (and (every? #{"Succeeded" "Failed"} (keys counts))
         (= (get counts "Succeeded" 0) (get status "succeeded" 0))
         (= (get counts "Failed" 0) (get status "failed" 0)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} terminal? [conditions succeeded]
  (when (and (vector? conditions) (every? condition? conditions))
    (let [types (map #(get % "type") conditions)
          positive (filter #(= "True" (get % "status")) conditions)
          active (set (map #(get % "type") positive))]
      (and (= (count types) (count (set types)))
           (= 1 (count (filter outcomes active)))
           (or (not (contains? active "Complete")) (and (int? succeeded) (pos? succeeded)))
           (not (contains? active "Suspended"))
           (not (every? active ["FailureTarget" "Complete"]))
           (not (every? active ["SuccessCriteriaMet" "Failed"]))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} settled? [job pods]
  (let [status (get job "status")]
    (and (seq pods)
         (terminal? (get status "conditions") (get status "succeeded"))
         (inactive? status)
         (consistent? status pods))))

(comment ::a-shutdown-request-is-not-a-terminal-condition)
