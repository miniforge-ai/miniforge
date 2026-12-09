;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.retained-peer-integration-test
  (:require [ai.miniforge.file-durability.publication-support :as support]
            [ai.miniforge.file-durability.retained-peer-swap-fixtures :as fixture]
            [clojure.test :refer [deftest]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0 :integration true} test-hot-sibling-publication-and-lock-handoff-stay-on-retained-cwd
  (support/with-root fixture/verify!))

(deftest ^{:stratum 0 :integration true} test-prelaunch-replacement-is-refused-before-proof-execution
  (support/with-root fixture/verify-prelaunch!))

(comment (clojure.test/run-tests 'ai.miniforge.file-durability.retained-peer-integration-test))
