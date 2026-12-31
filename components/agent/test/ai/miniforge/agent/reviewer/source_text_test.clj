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
(ns ai.miniforge.agent.reviewer.source-text-test
  (:require
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.agent.reviewer.source-text :as text]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private config-key ":config/key")

(deftest ^{:stratum 0} quoted-in-test
  (testing "the parts a quote keeps appear in order"
    (is (text/quoted-in? "(f a b c))" "(f a … c"))
    (is (not (text/quoted-in? "(f c b a)" "(f a ... c"))))
  (testing "a part does not start or end inside a longer symbol"
    (is (not (text/quoted-in? "(run-checks ctx)" "(run)")))
    (is (not (text/quoted-in? "(prerun ctx)" "run ctx")))
    (is (text/quoted-in? "(core/run! ctx)" "run! ctx")))
  (testing "a quote of nothing but an elision holds nothing"
    (is (not (text/quoted-in? "(f a)" "...")))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} uses-test
  (testing "a keyword is used only whole"
    (is (text/uses? "(get m :config/key)" config-key))
    (is (not (text/uses? "(get m :config/key-id)" config-key)))
    (is (not (text/uses? "(get m ::config/key)" config-key))))
  (testing "a name after an alias is used; one inside a longer name is not"
    (is (text/uses? "(core/run! ctx)" "run!"))
    (is (not (text/uses? "(run!-all ctx)" "run!")))))

(deftest ^{:stratum 1} bare-name-test
  (is (= "run!" (text/bare-name "core/run!")))
  (is (= config-key (text/bare-name config-key))))
