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

(defn- ^{:stratum 1} outcome-and-flag
  "Run `f`, then read the interrupt flag before any assertion can touch it."
  [f]
  (let [outcome (try (f) :returned (catch InterruptedException _ :interrupted))]
    [outcome (Thread/interrupted)]))

(deftest publication-preserves-interrupt-test
  (let [target (tmp-file "g.grant.edn")]
    (with-redefs [durability/write-new-text! interrupted!]
      (is (= [:interrupted true]
             (outcome-and-flag #(publication/publish-with-exception-handling! target "{}" {} on-error on-error)))))))

(deftest publication-preserves-interrupt-from-durability-test
  (let [target (tmp-file "g.grant.edn")
        interrupted-anomaly (fn [& _]
                              (.interrupt (Thread/currentThread))
                              (anomaly/anomaly :fault "interrupted" {}))]
    (with-redefs [durability/write-new-text! interrupted-anomaly]
      (is (= [:interrupted true]
             (outcome-and-flag #(publication/publish-with-exception-handling! target "{}" {} on-error on-error)))))))

(deftest read-preserves-interrupt-test
  (let [target (tmp-file "g.grant.edn")]
    (spit target "{}")
    (with-redefs [slurp interrupted!]
      (is (= [:interrupted true]
             (outcome-and-flag #(reader/read-record target (random-uuid) :any on-error)))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.execution-grant.interrupt-test))
