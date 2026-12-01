;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.execution-grant.interrupt-test
  "Cancellation must propagate through the local authority store rather
   than be reported as an ordinary write or read failure."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.execution-grant.store-publication :as publication]
            [ai.miniforge.execution-grant.store-read :as reader]
            [ai.miniforge.file-durability.interface :as durability]
            [clojure.java.io :as io]
            [clojure.test :refer [deftest is]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} on-error (constantly :error))

(defn- ^{:stratum 0} tmp-file [name]
  (io/file (.getCanonicalPath (.toFile (Files/createTempDirectory "grant-interrupt" (into-array FileAttribute [])))) name))

(defn- ^{:stratum 0} interrupted! [& _] (throw (InterruptedException. "cancelled")))

;------------------------------------------------------------------------------ Layer 1

(deftest publication-preserves-interrupt-test
  (let [target (tmp-file "g.grant.edn")]
    (with-redefs [durability/write-new-text! interrupted!]
      (is (thrown? InterruptedException
                   (publication/publish-with-exception-handling! target "{}" {} on-error on-error)))
      (is (true? (Thread/interrupted)) "interrupt flag is restored for callers"))))

(deftest publication-preserves-interrupt-from-durability-test
  (let [target (tmp-file "g.grant.edn")
        interrupted-anomaly (fn [& _]
                              (.interrupt (Thread/currentThread))
                              (anomaly/anomaly :fault "interrupted" {}))]
    (with-redefs [durability/write-new-text! interrupted-anomaly]
      (is (thrown? InterruptedException
                   (publication/publish-with-exception-handling! target "{}" {} on-error on-error)))
      (is (true? (Thread/interrupted))))))

(deftest read-preserves-interrupt-test
  (let [target (tmp-file "g.grant.edn")]
    (spit target "{}")
    (with-redefs [slurp interrupted!]
      (is (thrown? InterruptedException (reader/read-record target (random-uuid) :any on-error)))
      (is (true? (Thread/interrupted)) "interrupt flag is restored for callers"))))

(comment
  (clojure.test/run-tests 'ai.miniforge.execution-grant.interrupt-test))
