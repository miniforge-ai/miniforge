;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.agent.implementer.repair-history
  "A bounded, closed rendering vocabulary for historical observations."
  (:require [ai.miniforge.agent.context-budget :as budget]
            [ai.miniforge.repo-index.interface :as messages]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} max-chars 512)

(def ^{:stratum 0} max-rows 3)

(defn ^{:stratum 0} fits?
  "Admit optional history only when the complete request fits with the
   usual reserve. Never shed existing content to make room for recall."
  [system user model]
  (let [gauge (budget/assemble-within-budget
               {:effective-system system :model model :reserve budget/default-reserve-tokens
                :build-full (constantly user) :shed-count 0})]
    (boolean (and (:window gauge) (not (:over-after-shed? gauge))))))

(defn- ^{:stratum 0} reference? [reference]
  (and (string? reference) (re-matches #"std/[a-z][a-z0-9-]{0,26}(#F[1-9][0-9]{0,5})?(@[1-9][0-9]{0,6})?" reference)))

(defn- ^{:stratum 0} row-text [{:keys [position phase outcome reported unassessed rules]}]
  (str "#" position " " (name phase) " " (name outcome)
       (when (pos? reported) (str " reported=" reported))
       (when (pos? unassessed) (str " unassessed=" unassessed))
       (when (seq rules) (str " " (str/join " " rules)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} admit
  "Return the task and actual prompt for one turn, including recovery.
   Rebuild without optional evidence when the complete turn cannot fit."
  [input system model render]
  (let [full (render input)]
    (if (and (:task/repair-history input) (not (fits? system full model)))
      (let [current (dissoc input :task/repair-history)]
        [current (render current)])
      [input full])))

(defn- ^{:stratum 1} safe-row? [row]
  (and (map? row) (pos-int? (:position row))
       (#{:implement :verify :review} (:phase row))
       (#{:skipped :denied :completed :failed :retrying :unknown} (:outcome row))
       (nat-int? (:reported row)) (nat-int? (:unassessed row))
       (vector? (:rules row)) (<= (count (:rules row)) (min 2 (:reported row)))
       (every? reference? (:rules row))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} section [rows]
  (when (and (vector? rows) (<= 1 (count rows) max-rows) (every? safe-row? rows))
    (let [text (str "\n\n" (messages/t :prompt/repair-history) "\n"
                    (str/join "\n" (map row-text rows)) "\n")]
      (when (<= (count text) max-chars) text))))

(comment ::repair-history)
