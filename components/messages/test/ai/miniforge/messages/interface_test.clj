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
(ns ai.miniforge.messages.interface-test
  (:require [clojure.test :refer [deftest is testing]]
            [ai.miniforge.messages.interface :as messages]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} create-translator-test
  (testing "create-translator returns a callable function"
    ;; Use a resource path that won't exist — should fall back to key name
    (let [t (messages/create-translator "nonexistent.edn" :test/messages)]
      (is (fn? t))
      (is (= "some-key" (t :some-key))))))

(deftest ^{:stratum 0} t-with-catalog-test
  (testing "t substitutes params into template"
    (let [catalog (delay {:greeting "Hello, {name}!"})]
      (is (= "Hello, World!" (messages/t catalog :greeting {:name "World"})))))

  (testing "t falls back to key name for missing keys"
    (let [catalog (delay {})]
      (is (= "missing-key" (messages/t catalog :missing-key))))))

(deftest ^{:stratum 0} t-substitutes-in-one-pass
  (let [catalog (delay {:merge "Mark {repo}#{number} \"{title}\"?"})]
    (testing "given a value holding another param's token → the value stays as written"
      (is (= "Mark a/b#7 \"{repo} {number}\"?"
             (messages/t catalog :merge (array-map :title "{repo} {number}" :repo "a/b" :number 7)))))
    (testing "given a token with no param → the token stays as written"
      (is (= "Mark a/b#{number} \"x\"?"
             (messages/t catalog :merge {:repo "a/b" :title "x"}))))
    (testing "given a nil param → it renders empty, as (str nil) does"
      (is (= "Mark a/b# \"x\"?"
             (messages/t catalog :merge {:repo "a/b" :number nil :title "x"}))))
    (testing "given a value with regex replacement characters → they stay literal"
      (is (= "Mark $1#\\0 \"x\"?"
             (messages/t catalog :merge {:repo "$1" :number "\\0" :title "x"}))))))

(deftest ^{:stratum 0} all-returns-full-catalog
  (testing "all returns the full deref'd catalog map"
    (let [catalog (delay {:a "alpha" :b "beta"})]
      (is (= {:a "alpha" :b "beta"} (messages/all catalog)))))

  (testing "all returns empty map for missing/nil catalog"
    (is (= {} (messages/all (delay nil))))))
