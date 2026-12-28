;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.agent-environment.egress-socket-test
  (:require
   [ai.miniforge.agent-environment.conformance.egress :as egress]
   [clojure.test :refer [deftest is]])
  (:import [java.net ServerSocket]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} the-suite-asks-the-receiver-itself-test
  (let [port (with-open [server (ServerSocket. 0)]
               (let [port (.getLocalPort server)]
                 (is (true? (egress/answers? {:receiver/host "127.0.0.1" :receiver/port port})))
                 port))]
    (is (false? (egress/answers? {:receiver/host "127.0.0.1" :receiver/port port})))))
