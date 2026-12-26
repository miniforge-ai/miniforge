;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.criteria
  "The cluster qualification gate has one row per fixture check. A missing,
   duplicated or unknown check cannot silently qualify a target."
  (:require [ai.miniforge.hosting-target.messages :as msg]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} suites
  {:cluster-refusal [:check/foreign-namespaces-refused :check/foreign-bindings-refused
                     :check/foreign-pods-refused :check/host-access-refused
                     :check/privileges-refused :check/probes-and-hooks-refused
                     :check/runtime-class-refused :check/placement-refused
                     :check/other-verbs-refused :check/named-grants-refused
                     :check/other-principals-refused]
   :cluster-egress [:check/egress-confined :check/receipts-valid-and-unqualified
                    :check/cleanup-confirmed]})

(def ^{:private true :stratum 0} outcomes
  {:check/passed :status/pass :check/failed :status/fail :check/unrun :status/unrun})

(defn- ^{:stratum 0} criterion-id [suite check]
  (keyword (name suite) (name check)))

(defn- ^{:stratum 0} combined-status [statuses]
  (cond
    (some #{:status/fail} statuses) :status/fail
    (and (seq statuses) (every? #{:status/pass} statuses)) :status/pass
    :else :status/unrun))

(defn- ^{:stratum 0} row [id status observed reason]
  (cond-> {:criterion/id id :criterion/status status :criterion/observed observed}
    reason (assoc :criterion/reason (msg/t reason))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} outcome-for [results check]
  (let [matches (filter #(= check (:check/id %)) results)]
    (case (count matches)
      0 :status/unrun
      1 (get outcomes (:check/outcome (first matches)) :status/fail)
      :status/fail)))

(defn- ^{:stratum 1} valid-results?
  [expected results]
  (and (vector? results)
       (seq results)
       (apply distinct? (map :check/id results))
       (every? #(and (contains? (set expected) (:check/id %))
                     (contains? outcomes (:check/outcome %))) results)))

(defn ^{:stratum 1} gate []
  (let [ids (cons :target/configured
                  (for [[suite checks] suites, check (cons :fixture-results checks)]
                    (criterion-id suite check)))]
    {:gate/id :hosting-target/cluster-confinement-egress
     :gate/title (msg/t :gate/title)
     :gate/issue 2734
     :gate/criteria (mapv #(hash-map :criterion/id % :criterion/description (msg/t %)) ids)}))

(defn ^{:stratum 1} configured
  [valid? observed]
  (row :target/configured (if valid? :status/pass :status/fail) observed
       (when-not valid? :reason/configuration)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} suite-rows
  "Convert results by scope to qualification rows. Only check outcomes are
   copied into the report; raw receiver addresses, role names, and command
   output are not evidence fields."
  [suite scopes scoped-results observed]
  (let [expected (get suites suite)
        expected-results (into {} (map #(vector % (get scoped-results %))) scopes)
        usable (update-vals expected-results #(valid-results? expected %))
        valid? (and (seq usable)
                    (= (set scopes) (set (keys scoped-results)))
                    (every? true? (vals usable))
                    (every? #(= (count expected) (count %)) (vals expected-results)))
        inventory (row (criterion-id suite :fixture-results)
                       (if valid? :status/pass :status/fail)
                       (assoc observed :check/usable-by-scope usable)
                       (when-not valid? :reason/fixture))]
    (into [inventory]
          (for [check expected
                :let [by-scope (into {} (map (fn [[scope results]]
                                              [scope (if (get usable scope) (outcome-for results check) :status/unrun)]))
                                     expected-results)
                      status (combined-status (vals by-scope))
                      reason ({:status/fail :reason/check-failed :status/unrun :reason/check-unrun} status)]]
            (row (criterion-id suite check) status (assoc observed :check/status-by-scope by-scope) reason)))))

(comment
  (gate))
