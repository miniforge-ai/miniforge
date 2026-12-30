;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase.repair-observation
  "The historical facts available at a single recorded phase boundary."
  (:require [ai.miniforge.phase.phase-result :as result]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} phases #{:implement :verify :review})

(def ^{:stratum 0} outcomes #{:skipped :denied :completed :failed :retrying :unknown})

(def ^{:stratum 0} sample-size 2)

(defn- ^{:stratum 0} outcome [phase]
  (cond
    (seq (:phase/gate-failures phase)) :denied
    (or (= :failed (:status phase)) (= :failed (:phase/status phase))) :failed
    (= :retrying (:status phase)) :retrying
    (or (result/skipped? phase) (:skipped-reason phase) (= :already-implemented (:status phase))) :skipped
    (= :completed (:status phase)) :completed
    :else :unknown))

(defn- ^{:stratum 0} digest? [value]
  (and (string? value) (re-matches #"[a-f0-9]{64}" value)))

(defn- ^{:stratum 0} rule? [value]
  (and (string? value) (re-matches #"std/[a-z][a-z0-9-]{0,26}(#F[1-9][0-9]{0,5})?(@[1-9][0-9]{0,6})?" value)))

(defn- ^{:stratum 0} site-label [error hit files]
  (let [code (:code error)
        file (get files (or (:file hit) (get-in error [:location :path])))
        line (:line hit)]
    (if (and (keyword? code) (= "std" (namespace code)) (re-matches #"[a-z][a-z0-9-]{0,26}" (name code)))
      (str "std/" (name code) (when file (str "#F" file)) (when (pos-int? line) (str "@" line)))
      :other)))

(defn- ^{:stratum 0} sites
  "A semantic error may group several files under one rule, including
   both judged and unjudged hits. Never infer a verdict from the message."
  [error]
  (let [matches (get-in error [:location :matches])]
    (if (and (sequential? matches) (seq matches)) matches [error])))

(defn- ^{:stratum 0} unavailable [error hit]
  (let [unfinished (or (:check/unfinished error) (:check/unfinished hit))
        failed (or (:semantic/judge-failure error) (:semantic/judge-failure hit))]
    (cond
      (and unfinished failed) :both
      unfinished :unfinished
      failed :judge-failed)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} summarize [failures paths]
  (let [files (zipmap paths (rest (range)))
        reports (for [failure failures
                      error (:errors failure)
                      hit (sites error)]
                  (or (unavailable error hit) (site-label error hit files)))
        counts (frequencies (filter #{:unfinished :judge-failed :both} reports))
        both (get counts :both 0)
        assessed (remove counts reports)]
    {:unassessed (reduce + 0 (vals counts))
     :unfinished (+ both (get counts :unfinished 0))
     :judge-failed (+ both (get counts :judge-failed 0))
     :reported (count assessed)
     :rules (vec (take sample-size (filter rule? assessed)))}))

(defn ^{:stratum 1} valid?
  "Closed EDN shape on replay. Unknown fields invalidate the entire view."
  [row]
  (and (map? row)
       (let [{:keys [position attempt phase outcome started-ms digest reported unassessed
                     unfinished judge-failed rules]} row]
         (and (= (set (keys row)) #{:position :attempt :phase :outcome :started-ms
                                    :digest :reported :unassessed :unfinished :judge-failed :rules})
              (pos-int? position) (uuid? attempt) (phases phase) (outcomes outcome)
              (or (nil? started-ms) (nat-int? started-ms))
              (or (nil? digest) (digest? digest))
              (nat-int? reported) (nat-int? unassessed)
              (nat-int? unfinished) (nat-int? judge-failed)
              (<= (max unfinished judge-failed) unassessed (+' unfinished judge-failed))
              (vector? rules) (<= (count rules) (min sample-size reported)) (every? rule? rules)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} observation [attempt position phase result paths]
  (let [digest (or (get-in result [:artifact :artifact/digest])
                   (get-in result [:result :output :artifact/digest]))
        started (:started-at result)]
    (merge {:attempt attempt :position position :phase phase
            :started-ms (when (nat-int? started) started)
            :digest (when (digest? digest) digest)
            :outcome (outcome result)}
           (summarize (:phase/gate-failures result) paths))))

(comment ::repair-observation)
