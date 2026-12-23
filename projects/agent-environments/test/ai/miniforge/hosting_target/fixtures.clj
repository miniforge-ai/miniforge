;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.fixtures
  (:require [ai.miniforge.hosting-target.criteria :as criteria]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} config
  {:target/name "synthetic-target" :target/origin :target/owner
   :cluster/server "https://127.0.0.1:6443"
   :cluster/settings {:kubernetes/kubeconfig "/synthetic/provider.kubeconfig"
                      :kubernetes/context "fixture"
                      :kubernetes/runtimes {:isolation/shared-kernel {:runtime/class nil :runtime/node-selector {}}
                                            :isolation/dedicated-kernel {:runtime/class "sandbox" :runtime/node-selector {"pool" "sandbox"}}}}
   :cluster/allowed {"mirror" {:receiver/host "192.0.2.10" :receiver/port 443}}
   :cluster/refused {"canary" {:receiver/host "192.0.2.20" :receiver/port 443}}})

(defn ^{:stratum 0} kubeconfig-reply [server]
  {:kubectl/exit 0 :kubectl/out (str server "\nfixture-tls") :kubectl/err ""})

(defn ^{:stratum 0} results [suite]
  (mapv #(hash-map :check/id % :check/outcome :check/passed :check/detail {:synthetic-secret "do-not-report"})
        (get criteria/suites suite)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} default-refusal [& _] (results :cluster-refusal))

(defn ^{:stratum 1} default-egress [& _] (results :cluster-egress))

(defn ^{:stratum 1} endpoint-runner [& _] (kubeconfig-reply (:cluster/server config)))

(comment
  (results :cluster-refusal))
