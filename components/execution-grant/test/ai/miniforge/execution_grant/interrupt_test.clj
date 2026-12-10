;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester
;; Line: Founder, Miniforge.ai (project)
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;;
;; Licensed under the Apache License, Version 2.0 (the "License");
;; you may not use this file except in compliance with the License.
;; You may obtain a copy of the License at
;;
;;     http://www.apache.org/licenses/LICENSE-2.0
;;
;; Unless required by applicable law or agreed to in writing, software
;; distributed under the License is distributed on an "AS IS" BASIS,
;; WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
;; See the License for the specific language governing permissions and
;; limitations under the License.
(ns ai.miniforge.execution-grant.interrupt-test
  "Cancellation must propagate through the local authority store rather
   than be reported as an ordinary write or read failure."
  (:require [ai.miniforge.execution-grant.store-publication :as publication]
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

(defn- ^{:stratum 0} outcome-and-flag
  "Run `f`, then read the interrupt flag before any assertion can touch it."
  [f]
  (let [outcome (try (f) :returned (catch InterruptedException _ :interrupted))]
    [outcome (Thread/interrupted)]))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} publication-preserves-interrupt-test
  (let [target (tmp-file "g.grant.edn")]
    (with-redefs [durability/write-new-text! interrupted!]
      (is (= [:interrupted true]
             (outcome-and-flag #(publication/publish-with-exception-handling! target "{}" {} on-error on-error)))))))

(deftest ^{:stratum 1} read-preserves-interrupt-test
  (let [target (tmp-file "g.grant.edn")]
    (spit target "{}")
    (with-redefs [slurp interrupted!]
      (is (= [:interrupted true]
             (outcome-and-flag #(reader/read-record target :grant/id (random-uuid) :any on-error)))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.execution-grant.interrupt-test))
