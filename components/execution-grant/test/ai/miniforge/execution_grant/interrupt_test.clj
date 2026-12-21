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
  "A cancelled thread stays cancelled across the local authority store.
   Neither path throws `InterruptedException`, and both leave the interrupt
   flag set: an interrupted publish reports a failure, and a read, whose
   stream is not interruptible, completes."
  (:require [ai.miniforge.execution-grant.store-publication :as publication]
            [ai.miniforge.execution-grant.store-read :as reader]
            [clojure.java.io :as io]
            [clojure.test :refer [deftest is]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} on-error (constantly :error))

(def ^{:stratum 0} record
  "An empty record; its encoded form reads back under a nil identity."
  {})

(defn- ^{:stratum 0} tmp-file [name]
  (io/file (.getCanonicalPath (.toFile (Files/createTempDirectory "grant-interrupt" (into-array FileAttribute [])))) name))

(defn- ^{:stratum 0} outcome-and-flag
  "Interrupt this thread, run `f`, then read the interrupt flag before any
   assertion can touch it. The read also clears the flag for later tests."
  [f]
  (.interrupt (Thread/currentThread))
  (let [outcome (try (f) (catch InterruptedException _ :interrupted))]
    [outcome (Thread/interrupted)]))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} publish! [target]
  (publication/publish-with-exception-handling! target (pr-str record) record on-error on-error))

(defn- ^{:stratum 1} read! [target]
  (reader/read-record target :grant/id nil :any on-error))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} publication-keeps-a-pending-interrupt-test
  (let [target (tmp-file "g.grant.edn")]
    (is (= [:error true] (outcome-and-flag #(publish! target)))
        "an interrupted publish reports the failure and leaves the flag set")
    (is (not (.exists target))
        "nothing is published")
    (is (= record (publish! target))
        "control: the same publish succeeds on a thread that is not interrupted")))

(deftest ^{:stratum 2} read-keeps-a-pending-interrupt-test
  (let [target (tmp-file "g.grant.edn")]
    (publish! target)
    (is (= record (read! target))
        "control: the record reads back on a thread that is not interrupted")
    (is (= [record true] (outcome-and-flag #(read! target)))
        "a pending interrupt does not stop the read and stays set")))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.execution-grant.interrupt-test))
