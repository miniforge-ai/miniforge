;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-scope.interface-test
  (:require
   [ai.miniforge.registry-scope.interface :as sut]
   [ai.miniforge.registry-scope.interface.protocol :as protocol]
   [clojure.test :refer [deftest is]]
   [malli.core :as m])
  (:import
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} a-credential-names-its-runs-prefix-test
  (let [scope {:scope/tenant-id #uuid "00000000-0000-0000-0000-00000000000a"
               :scope/run-id #uuid "00000000-0000-0000-0000-00000000000b"
               :scope/expires-at (.plusSeconds (Instant/now) 60)}
        registry (sut/memory-registry)
        credential (protocol/issue! registry scope)]
    (is (m/validate sut/Scope scope))
    (is (m/validate sut/Credential credential))
    (is (= (sut/run-prefix (:registry/host (protocol/probe registry)) scope)
           "registry.invalid/00000000-0000-0000-0000-00000000000a/00000000-0000-0000-0000-00000000000b/"
           (:credential/prefix credential)))))
