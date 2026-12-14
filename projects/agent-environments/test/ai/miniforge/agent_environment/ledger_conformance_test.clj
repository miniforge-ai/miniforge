;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.agent-environment.ledger-conformance-test
  "Integration: the durable ledgers pass the ledger conformance fixture over
   a real directory. Each check forces files to disk."
  (:require
   [ai.miniforge.ledger-store.interface :as ledger-store]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.nio.file Files]
   [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} replace-by-file!
  "Put a file where directory `dir` was, so no store can read or write it."
  [dir]
  (run! io/delete-file (reverse (file-seq dir)))
  (spit dir ""))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} durable-target
  "A target over a fresh directory that `open` opens a store on."
  [open]
  (let [dir (io/file (.toFile (Files/createTempDirectory "ledger-conformance" (into-array FileAttribute []))) "ledger")]
    {:store (open dir)
     :reopen #(open dir)
     :disconnect! #(replace-by-file! dir)}))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} each-durable-ledger-passes-every-check-test
  (doseq [[store open] {"file" ledger-store/file-ledger "journal" ledger-store/journal-ledger}]
    (testing store
      (let [results (ledger-store/run-conformance {:make-target #(durable-target open)})]
        (is (= 8 (count results)))
        (testing "the check that needs another identity is unrun, as this test has only one"
          (is (= [{:check/id :check/write-refused-to-others :check/outcome :check/unrun :check/detail {}}]
                 (remove (comp #{:check/passed} :check/outcome) results))))))))
