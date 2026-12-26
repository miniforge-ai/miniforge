;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.cluster-contract-integration-test
  "The suite names the provider contract's checks. That contract's own
   suite runs here on the provider kept in memory, which takes longer than
   a component's test may."
  (:require
   [ai.miniforge.agent-environment.interface :as environment]
   [ai.miniforge.hosting-target.cluster-checks :as cluster-checks]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} the-contract-suite-reports-the-checks-named-for-it-test
  (testing "given the provider kept in memory, whose every check runs → the suite reports each check named, and no other"
    (let [results (environment/run-conformance {:make-provider environment/fake-provider
                                                :make-partial-provider environment/fake-provider})]
      (is (= (:cluster-contract cluster-checks/suites) (map :check/id results))))))
