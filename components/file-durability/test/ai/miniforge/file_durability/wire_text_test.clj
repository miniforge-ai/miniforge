;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.wire-text-test
  (:require [ai.miniforge.file-durability.anchored-probe-test-fixtures :as fixture]
            [ai.miniforge.file-durability.wire-text :as wire]
            [clojure.edn :as edn]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-wire-encoding-is-independent-of-all-ambient-printer-settings
  (let [value (fixture/request)
        encoded (wire/encode value)]
    (binding [*print-length* 0 *print-level* 0 *print-dup* true
              *print-readably* false *print-meta* true *print-namespace-maps* true]
      (is (= encoded (wire/encode value)))
      (is (= value (edn/read-string (wire/encode value)))))))

(comment (clojure.test/run-tests 'ai.miniforge.file-durability.wire-text-test))
