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
(ns ai.miniforge.agent.reviewer.source-prefixes-test
  (:require
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.agent.reviewer.source-forms :as forms]
   [ai.miniforge.agent.reviewer.source-prefixes :as prefixes]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} unquoted-test
  (testing "a syntax-quote evaluates each unquote of its own template, not those a nested syntax-quote keeps"
    (is (= '#{b e} (set (prefixes/unquoted (first (forms/read-forms "`(a ~b `(c ~d ~~e))"))))))))
