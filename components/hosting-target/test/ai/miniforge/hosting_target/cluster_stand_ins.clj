;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.cluster-stand-ins
  "Stand-ins for a cluster's suites, which need a cluster to run."
  (:require
   [ai.miniforge.agent-environment-kubernetes.interface :as kubernetes]
   [ai.miniforge.agent-environment.interface :as environment]
   [ai.miniforge.hosting-target.cluster-checks :as cluster-checks]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} server "https://127.0.0.1:6443")

(defn ^{:stratum 0} passing
  "Every check of `suite`, passed. The detail holds what no report may."
  [suite]
  (mapv #(hash-map :check/id % :check/outcome :check/passed :check/detail {:role "do-not-report"})
        (get cluster-checks/suites suite)))

(defn ^{:stratum 0} call-with
  "What `f` returns when kubectl is `kubectl` and each suite answers as
   `suites` says: a function of its options, or all passed."
  [kubectl {:keys [contract refusal egress]
            :or {contract (fn [_] (passing :cluster-contract))
                 refusal (fn [_] (passing :cluster-refusal))
                 egress (fn [_] (passing :cluster-egress))}} f]
  (with-redefs [kubernetes/kubectl-run kubectl
                kubernetes/run-refusal-checks (fn [_settings _runner opts] (refusal opts))
                environment/run-conformance contract
                environment/run-egress-conformance egress]
    (f)))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} cluster
  "A cluster with two isolation levels."
  {:cluster/server server
   :cluster/settings {:kubernetes/kubeconfig "/synthetic/provider.kubeconfig"
                      :kubernetes/context "fixture"
                      :kubernetes/runtimes {:isolation/shared-kernel {:runtime/class nil :runtime/node-selector {}}
                                            :isolation/dedicated-kernel {:runtime/class "sandbox" :runtime/node-selector {}}}}})

(defn ^{:stratum 1} answers
  "A kubectl runner that names `server`, the cluster's unless given, as the
   server its kubeconfig has, and answers anything else with success."
  ([] (answers server))
  ([server]
   (fn [_settings _args _stdin] {:kubectl/exit 0 :kubectl/out server :kubectl/err ""})))
