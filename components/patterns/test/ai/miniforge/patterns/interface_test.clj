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
(ns ai.miniforge.patterns.interface-test
  (:require [clojure.edn :as edn]
            [clojure.test :refer [deftest is testing]]
            [ai.miniforge.patterns.interface :as patterns]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} map-quoting-a-fence
  "A map whose string quotes a fenced code sample."
  {:note "Bind the match once:\n```clojure\n(when-let [m (re-find p s)] m)\n```"})

(deftest ^{:stratum 0} md-heading-file-path-test
  (testing "matches file paths in markdown headings"
    (is (= "src/core.clj"
           (second (re-find patterns/md-heading-file-path "### src/core.clj"))))
    (is (= "path/to/file.js"
           (second (re-find patterns/md-heading-file-path "## `path/to/file.js`"))))))

(deftest ^{:stratum 0} md-delimited-file-path-test
  (testing "matches file paths in backticks or bold"
    (is (= "src/core.clj"
           (second (re-find patterns/md-delimited-file-path "`src/core.clj`"))))
    (is (= "path/to/file.js"
           (second (re-find patterns/md-delimited-file-path "**path/to/file.js**"))))))

(deftest ^{:stratum 0} md-label-file-path-test
  (testing "matches File: or Path: labels"
    (is (= "src/core.clj"
           (second (re-find patterns/md-label-file-path "File: src/core.clj"))))
    (is (= "path/to/file.js"
           (second (re-find patterns/md-label-file-path "Path: `path/to/file.js`"))))))

(deftest ^{:stratum 0} rate-limit-test
  (testing "detects rate-limit messages"
    (is (re-find patterns/rate-limit "Error 429: Too many requests"))
    (is (re-find patterns/rate-limit "You've hit your limit"))
    (is (re-find patterns/rate-limit "You've hit your weekly limit · resets Dec 13, 3pm (UTC)"))
    (is (re-find patterns/rate-limit "quota exceeded for this model"))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} fenced-map-quoting-a-fence
  "`map-quoting-a-fence` in a ```clojure block, its string's newlines raw as
   an LLM writes them, so the quoted fence starts a line."
  (str "```clojure\n{:note \"" (:note map-quoting-a-fence) "\"}\n```"))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-fenced-form-keeps-a-quoted-fence-inside-the-form
  (testing "given a fenced map whose string quotes a fenced sample → group 1 reads back as the whole map"
    (is (= map-quoting-a-fence
           (edn/read-string (second (re-find patterns/edn-fenced-form
                                             fenced-map-quoting-a-fence)))))))
