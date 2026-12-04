;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.probe-runtime-test
  (:require [ai.miniforge.file-durability.boundary.probe-runtime :as runtime]
            [clojure.test :refer [are deftest]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-only-supported-host-runtime-kinds-can-launch-fixed-proofs
  (are [babashka? native-image? expected]
       (= expected (runtime/select-kind babashka? native-image?))
    true true :babashka
    true false :babashka
    false true :unsupported
    false false :jvm))

(comment (clojure.test/run-tests 'ai.miniforge.file-durability.probe-runtime-test))
