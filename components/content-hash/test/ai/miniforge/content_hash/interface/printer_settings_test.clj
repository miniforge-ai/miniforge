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
(ns ai.miniforge.content-hash.interface.printer-settings-test
  "canonical-edn and content-hash do not depend on the caller's printer
   bindings."
  (:require
   [clojure.edn :as edn]
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.content-hash.interface :as ch]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} value
  "A namespaced map holding a string with a newline, a long and deep
   vector, and a symbol carrying metadata, which the walk passes through."
  {:a/x "line\nbreak"
   :a/y [1 2 3 [4 [5 [6]]]]
   :a/z (with-meta 'tagged {:source :test})})

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-printer-bindings-do-not-change-the-output
  (testing "given a caller's printer binding → the same canonical EDN and hash as without it"
    (let [plain  (ch/canonical-edn value)
          digest (ch/content-hash value)]
      ;; Namespace maps are bound both ways: clojure.main binds them true for
      ;; -m, -e and scripts, and a test runner may not, so one row differs
      ;; from the baseline either way.
      (doseq [[printer-var setting]
              [[#'*print-namespace-maps* true]
               [#'*print-namespace-maps* false]
               [#'*print-length* 1]
               [#'*print-level* 1]
               [#'*print-meta* true]
               [#'*print-dup* true]
               [#'*print-readably* false]]]
        (with-bindings {printer-var setting}
          (is (= plain (ch/canonical-edn value)) (str printer-var))
          (is (= digest (ch/content-hash value)) (str printer-var)))))))

(deftest ^{:stratum 1} test-output-reads-back
  (testing "given a namespaced map → plain EDN that reads back as the value"
    (is (= value (edn/read-string (ch/canonical-edn value))))))
