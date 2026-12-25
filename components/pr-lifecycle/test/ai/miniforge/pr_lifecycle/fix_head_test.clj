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
(ns ai.miniforge.pr-lifecycle.fix-head-test
  "What a fix commit's push reads, listed with no git: `push-objects`."
  (:require
   [ai.miniforge.pr-lifecycle.fix-head :as fix-head]
   [ai.miniforge.pr-lifecycle.git-object :refer [blob-type-name commit-type-name tree-type-name]]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} push-objects-lists-each-object-once-test
  (testing "both commits, then each entry's fix and base objects, once each, with no base for an added file"
    (is (= [[commit-type-name "f"] [commit-type-name "b"]
            [tree-type-name "t2"] [tree-type-name "t1"] [blob-type-name "x2"] [blob-type-name "x1"]
            [blob-type-name "n"]]
           (fix-head/push-objects "f" "b"
                                  [{:type tree-type-name :path "" :oid "t2" :base "t1"}
                                   {:type blob-type-name :path "x" :oid "x2" :base "x1"}
                                   {:type blob-type-name :path "y" :oid "x2" :base "x1"}
                                   {:type blob-type-name :path "n" :oid "n" :base nil}])))))
