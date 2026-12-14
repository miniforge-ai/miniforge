;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.agent-environment-kubernetes.egress-test
  (:require
   [ai.miniforge.agent-environment-kubernetes.interface :as kubernetes]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} the-api-server-a-sandbox-may-not-reach-test
  (testing "given a container whose environment names the API server → its address"
    (is (= {:egress/kubernetes-api {:receiver/host "10.96.0.1" :receiver/port "443"}}
           (kubernetes/api-server (constantly {:exec/exit 0 :exec/stdout "10.96.0.1 443\n"})))))
  (testing "given one that names no address or no port, or a command that did not run → a receiver that is not known"
    (doseq [answer [{:exec/exit 0 :exec/stdout " \n"} {:exec/exit 0 :exec/stdout "10.96.0.1 \n"} {:exec/exit 0 :exec/stdout " 443\n"}
                    {:exec/exit 1 :exec/stdout "10.96.0.1 443\n"} (anomaly/anomaly :unavailable "down" {})]]
      (is (= {:egress/kubernetes-api nil} (kubernetes/api-server (constantly answer)))))))
