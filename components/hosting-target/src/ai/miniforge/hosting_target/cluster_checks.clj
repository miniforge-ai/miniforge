;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.cluster-checks
  "The checks that qualify a cluster, by the suite that runs them, and
   whether a suite's answer can be read.")

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} suites
  "`:cluster-contract` is what the provider does on the cluster,
   `:cluster-refusal` what the cluster refuses the provider's account, and
   `:cluster-egress` where a sandbox on it can connect."
  {:cluster-contract [:check/duplicate-acquire-returns-one-environment :check/conflicting-request-refused
                      :check/forged-tenant-refused :check/grant-required :check/stale-lease-refused
                      :check/lifecycle-roundtrip :check/partial-provisioning-receipts
                      :check/receipts-valid-and-unqualified :check/cleanup-confirmed]
   :cluster-refusal [:check/foreign-namespaces-refused :check/foreign-bindings-refused
                     :check/foreign-pods-refused :check/host-access-refused
                     :check/privileges-refused :check/probes-and-hooks-refused
                     :check/runtime-class-refused :check/placement-refused
                     :check/other-verbs-refused :check/named-grants-refused
                     :check/other-principals-refused]
   :cluster-egress [:check/egress-confined :check/receipts-valid-and-unqualified
                    :check/cleanup-confirmed]})

(def ^{:private true :stratum 0} outcomes
  "Every outcome a check has."
  #{:check/passed :check/failed :check/unrun})

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} checks
  "Every check of every suite, once. Two suites share the last two of the
   contract's."
  (into [] (comp (mapcat suites) (distinct)) [:cluster-contract :cluster-refusal :cluster-egress]))

(defn ^{:stratum 1} usable?
  "Whether `results` are a suite's answer: one result at most for each of
   the `expected` checks, and nothing else."
  [expected results]
  (and (vector? results)
       (seq results)
       (apply distinct? (map :check/id results))
       (every? #(and (contains? (set expected) (:check/id %))
                     (contains? outcomes (:check/outcome %))) results)))

;------------------------------------------------------------------------------ Rich Comment
(comment (usable? [:check/host-access-refused] [{:check/id :check/host-access-refused :check/outcome :check/passed}]))
