;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.qualification
  "API surface class 1: owner-run qualification of cluster confinement and
   TCP egress, configured by EDN and recorded by the qualification gate."
  (:require [ai.miniforge.hosting-target.cluster :as cluster]
            [ai.miniforge.hosting-target.criteria :as criteria]
            [ai.miniforge.hosting-target.messages :as msg]
            [ai.miniforge.qualification.interface :as qualification]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str])
  (:import [java.io PushbackReader]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} observed
  [config]
  (assoc (select-keys config [:target/name :target/origin])
         :adapter/id :adapter/kubernetes :adapter/origin :adapter/miniforge))

(defn- ^{:stratum 0} read-config
  [path]
  (try
    (with-open [reader (PushbackReader. (io/reader path))]
      (let [value (edn/read {:eof ::eof} reader)]
        (when (and (not= ::eof value) (= ::eof (edn/read {:eof ::eof} reader)))
          {:config value})))
    (catch Exception _ nil)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} scenario
  "Build the qualification scenario for an explicitly named target. A
   configuration or endpoint failure leaves fixture rows unrun."
  [config]
  (let [settings (cluster/settings config)
        runner (when settings (cluster/pinned-runner settings (:cluster/server config)))
        about (if settings (observed config) {:adapter/id :adapter/kubernetes})
        configured (criteria/configured (some? runner) about)
        results (cond-> [configured]
                  runner (into (criteria/suite-rows :cluster-refusal [:cluster/all]
                                                    {:cluster/all (cluster/refusal-results settings runner config)} about))
                  runner (into (criteria/suite-rows :cluster-egress (keys (:kubernetes/runtimes settings))
                                                    (cluster/egress-results settings runner config) about)))]
    {:scenario/fixtures criteria/suites
     :scenario/config (if settings (assoc config :cluster/settings settings) {:target/invalid-configuration? true})
     :scenario/results results}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} -main
  "Run from projects/agent-environments with a target EDN file and the report
   output directory. The gate fingerprints the repository root."
  [& args]
  (let [[path out] args
        valid-args? (and (= 2 (count args)) (not-any? str/blank? args))
        input (when valid-args? (read-config path))
        command (into ["clojure" "-M:integration" "-m" "ai.miniforge.hosting-target.qualification"] args)
        result (when input
                 (qualification/run-gate! (criteria/gate) #(scenario (:config input))
                                          {:root "../.." :out-dir out :command command}))]
    (cond
      (not valid-args?) (println (msg/t :cli/usage))
      (nil? input) (println (msg/t :cli/invalid-input))
      :else (run! println (qualification/summary-lines result)))
    (shutdown-agents)
    (System/exit (if result (qualification/exit-code result) 2))))

(comment
  (scenario {}))
