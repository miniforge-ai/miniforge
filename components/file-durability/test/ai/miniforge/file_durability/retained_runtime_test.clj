;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.retained-runtime-test
  (:require [ai.miniforge.file-durability.boundary.retained-runtime :as runtime]
            [clojure.test :refer [are deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-cleared-native-environment-allows-only-the-host-utf8-locale
  (are [host expected] (= expected (get (runtime/environment host) "LC_ALL"))
    "Linux" "C.UTF-8"
    "Mac OS X" "en_US.UTF-8")
  (is (= #{"LC_ALL"} (set (keys (runtime/environment "Linux")))))
  (is (= #{"LC_ALL"} (set (keys (runtime/environment "Mac OS X")))))
  (is (empty? (runtime/environment "unsupported"))))

(comment (clojure.test/run-tests 'ai.miniforge.file-durability.retained-runtime-test))
