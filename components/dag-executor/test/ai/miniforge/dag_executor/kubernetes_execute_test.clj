;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.dag-executor.kubernetes-execute-test
  "`execute!` on an environment whose pod this executor has not cached
   looks the pod up first, within the call's deadline. No process is
   started here."
  (:require [ai.miniforge.dag-executor.protocols.executor :as proto]
            [ai.miniforge.dag-executor.protocols.impl.kubernetes :as kubernetes]
            [ai.miniforge.dag-executor.protocols.impl.kubernetes-client :as client]
            [ai.miniforge.dag-executor.protocols.impl.kubernetes-exec :as kubernetes-exec]
            [ai.miniforge.dag-executor.result :as result]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} timeout-ms 60000)

(defn- ^{:stratum 0} refuse-exec!
  "Stand-in for `exec-in-pod`: no command may run after a failed lookup."
  [& _]
  (throw (AssertionError. "exec-in-pod after a failed lookup")))

(defn- ^{:stratum 0} lookup-giving
  "Stand-in for `client/get-pod-for-job` that answers RESULT."
  [result]
  (fn [_kubectl _namespace _job _until] result))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} execute-with-lookup
  "`execute!` of a fresh executor whose pod lookup answers LOOKUP-RESULT."
  [lookup-result]
  (with-redefs [client/get-pod-for-job      (lookup-giving lookup-result)
                kubernetes-exec/exec-in-pod refuse-exec!]
    (proto/execute! (kubernetes/create-kubernetes-executor {:namespace "capsules"})
                    "job-1" "true" {:timeout-ms timeout-ms})))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-pod-lookup-that-runs-out-of-time-is-marked-timed-out
  (testing "given a lookup that ends at the call's deadline → its :pod-timeout error, marked :timed-out? at the top level as the other executors mark a call that ran out of time; no command runs"
    (let [r (execute-with-lookup (result/err :pod-timeout "lookup deadline"))]
      (is (= :pod-timeout (get-in r [:error :code])))
      (is (true? (:timed-out? r)))))
  (testing "given a lookup that finds no pod → its error, not marked timed out"
    (let [r (execute-with-lookup (result/err :pod-not-found "no pod"))]
      (is (= :pod-not-found (get-in r [:error :code])))
      (is (not (contains? r :timed-out?))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
