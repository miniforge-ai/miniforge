;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.cluster-fixture
  "The cluster's fixture (hosting-target contract, need 1): its suites as
   one result per check. The contract and egress suites run at each
   isolation level the settings offer."
  (:require
   [ai.miniforge.hosting-target.cluster :as cluster]
   [ai.miniforge.hosting-target.cluster-checks :as cluster-checks]
   [ai.miniforge.hosting-target.config :as config]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} runs
  "Each suite's runs: the suite, what it ran on and what it found."
  [settings runner cluster]
  (concat
   (for [level (keys (:kubernetes/runtimes settings))]
     {:run/suite :cluster-contract :run/scope level
      :run/results (cluster/contract-results settings runner level)})
   [{:run/suite :cluster-refusal :run/scope :cluster/all
     :run/results (cluster/refusal-results settings runner cluster)}]
   (for [[scope results] (cluster/egress-results settings runner cluster)]
     {:run/suite :cluster-egress :run/scope scope :run/results results})))

(defn- ^{:stratum 0} outcome
  "What one run found of `check`. Each check failed in a run that has no
   answer to read: `:run/trouble` is then what it has."
  [check {:run/keys [suite scope results]}]
  (merge {:run/suite suite :run/scope scope}
         (if (cluster-checks/usable? (get cluster-checks/suites suite) results)
           {:check/outcome (get (first (filter #(= check (:check/id %)) results)) :check/outcome :check/unrun)}
           {:check/outcome :check/failed
            :run/trouble (some #(get results %) [:fixture/exception :anomaly/subtype :anomaly/type])})))

(defn- ^{:stratum 0} failed-for
  "Every check failed, for `reason`."
  [reason]
  (mapv #(hash-map :check/id % :check/outcome :check/failed :check/detail {:cluster/unusable reason})
        cluster-checks/checks))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} combined
  "The result of `check` over the runs of the suites that have it: passed
   when it passed in each, and failed when it failed in one. Its detail
   names the runs, and none of the addresses or roles the suites saw."
  [found check]
  (let [seen (for [run found
                     :when (some #{check} (get cluster-checks/suites (:run/suite run)))]
                 (outcome check run))
        outcomes (into #{} (map :check/outcome) seen)]
    {:check/id check
     :check/outcome (cond
                      (outcomes :check/failed) :check/failed
                      (= #{:check/passed} outcomes) :check/passed
                      :else :check/unrun)
     :check/detail {:check/runs (vec seen)}}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} run
  "Check the cluster that `cluster`, a `config/Cluster`, names, as the
   provider's account. Calls go to the server it names and no other."
  [{:cluster-fixture/keys [cluster]}]
  (let [settings (cluster/settings config/Cluster cluster)
        runner (when settings (cluster/pinned-runner settings (:cluster/server cluster)))]
    (cond
      (nil? settings) (failed-for :settings-invalid)
      (nil? runner) (failed-for :server-unconfirmed)
      :else (mapv (partial combined (runs settings runner cluster)) cluster-checks/checks))))

;------------------------------------------------------------------------------ Rich Comment
(comment (run {:cluster-fixture/cluster {}}))
