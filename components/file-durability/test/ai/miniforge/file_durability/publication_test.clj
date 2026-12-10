;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.publication-test
  (:require [ai.miniforge.file-durability.core :as core]
            [ai.miniforge.file-durability.interface :as durability]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private unused-file
  "A typed boundary placeholder; malformed callbacks must never reach filesystem ports."
  (java.io.File. "unused"))

(defn- ^{:stratum 0} reject-io! [& _] (throw (AssertionError.)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-invalid-publication-callbacks-are-rejected-before-io
  (with-redefs [core/publish-bytes! reject-io!]
    (doseq [callback [nil {} :not-a-function]]
      (is (= :invalid-input (:anomaly/type (durability/publish-bytes! unused-file (byte-array 0) callback)))))))

(comment (clojure.test/run-tests 'ai.miniforge.file-durability.publication-test))
