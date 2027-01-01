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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.throwables-test
  "The walk over what a throwable suppresses, which reads a failed
   acquire's outcomes and a failed start's record."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.throwables :as sut]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} suppressing
  "`t` with each of `suppressed` added to it, in order."
  [^Throwable t & suppressed]
  (doseq [s suppressed] (.addSuppressed t s))
  t)

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-walk-visits-each-suppressed-throwable-once-depth-first
  (let [[a b c d] (map #(ex-info % {}) ["a" "b" "c" "d"])]
    (suppressing a b d)
    (suppressing b c)
    (testing "given a tree two levels deep → each throwable, depth first"
      (is (= [a b c d] (sut/suppressed-tree a))))))

(deftest ^{:stratum 1} test-two-throwables-that-suppress-each-other-end-the-walk
  (let [[a b] (map #(ex-info % {}) ["a" "b"])]
    (suppressing a b)
    (suppressing b a)
    (testing "given a suppresses b and b suppresses a → each once, and the walk ends"
      ;; `take` bounds what a walk that never ends would give, so a failure prints.
      (is (= [a b] (take 3 (sut/suppressed-tree a)))))))
