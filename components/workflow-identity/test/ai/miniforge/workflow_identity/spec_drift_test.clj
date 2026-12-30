;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.workflow-identity.spec-drift-test
  (:require [ai.miniforge.workflow-identity.generation-test :as state]
            [ai.miniforge.workflow-identity.interface.generations :as generations]
            [ai.miniforge.workflow-identity.registration-test :as ledger]
            [clojure.test :refer [deftest is use-fixtures]]))

(use-fixtures :each ledger/isolated)

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} drift-can-only-describe-the-selected-authenticated-generation
  (let [{:keys [id owner controller disk files publish! draft]} (state/fixture)
        first-head (generations/commit! controller owner :checkpoint/absent draft files publish!)
        stored @disk
        changed (assoc-in stored [:files "spec"] (byte-array 0))
        inspect #(generations/spec-drift controller id (constantly %))
        expected {:selection first-head :workflow/status :paused :expected-hash (:workflow/spec-hash draft)
                  :actual-hash "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"}]
    (is (some? first-head))
    (is (nil? (inspect stored)))
    (is (= expected (inspect changed)))
    (is (nil? (generations/load-current controller id (constantly changed))))
    (is (zero? (alength ^bytes (get-in changed [:files "spec"]))))
    (doseq [bad [(update changed :files dissoc "spec")
                 (assoc-in changed [:files "snapshot"] (byte-array 2))
                 (assoc-in changed [:manifest :workflow/spec-hash] (:actual-hash expected))
                 (assoc-in changed [:manifest :workflow/spec-path] "snapshot")
                 (assoc-in changed [:manifest :workflow/status] :running)]]
      (is (nil? (inspect bad))))
    (let [offline (assoc controller :qualified-target? (constantly false))]
      (is (nil? (generations/spec-drift offline id (constantly changed)))))
    (is (some? (generations/commit! controller owner first-head draft files publish!)))
    (is (nil? (inspect changed)))))

(comment ::drift)
