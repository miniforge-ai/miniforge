;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.local-target-integration-test
  "The target file this repository ships, run as `bb qualify` runs it. A
   project test, not a component test: its key files are synced to disk,
   which takes longer than a component test may."
  (:require
   [ai.miniforge.hosting-target.needs :as needs]
   [ai.miniforge.hosting-target.runs :as runs]
   [babashka.fs :as fs]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} local-target
  "The target file this repository ships, from projects/qualification,
   where `bb test:integration` runs this test."
  "../../resources/qualification/hosting-targets/local.edn")

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} the-local-target-is-not-qualified-yet-test
  (fs/with-temp-dir [directory {}]
    (let [{:keys [exit report rows] :as result} (runs/run local-target directory)]
      (is (= [1 :verdict/incomplete :hosting-target/local] [exit (:report/verdict report) (:report/gate-id report)]))
      (is (= ["bb" "qualify" local-target] (:report/command report)))
      (is (= "The key that signs runtime authority" (get-in rows [:key-custody/key-export-refused :criterion/description])))
      (is (= (set (for [need needs/needs check (:need/checks need)] (needs/criterion-id need check)))
             (set (keys rows))))
      (is (= {:status/pass #{"sign-verify-roundtrip" "false-signatures-refused" "other-key-refused"}
              :status/unrun #{"key-export-refused" "signing-as-other-refused"}}
             (runs/statuses result "key-custody")))
      (is (= {:adapter/name 'ai.miniforge.hosting-target.local/key-custody :adapter/owner :owner/miniforge}
             (dissoc (get-in rows [:key-custody/sign-verify-roundtrip :criterion/observed]) :check/detail)))
      (testing "a need without an adapter, or without a fixture, says so"
        (is (= ["The target names no adapter for this need" "The suite has no checks for this need yet"]
               (map #(get-in rows [% :criterion/reason]) [:audit-sink/append-read-roundtrip :cluster/conformance])))))))
