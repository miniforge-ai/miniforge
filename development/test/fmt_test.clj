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
(ns fmt-test
  "Pins `fmt/md-staged`'s dispatch. Formatting rewrites the working-tree
   file and stages it whole, so a staged Markdown file with unstaged
   changes must stop the commit before any file is formatted, and fully
   staged files are formatted and re-staged as before."
  (:require [clojure.test :refer [deftest is testing]]
            [fmt]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} dispatch
  "Run `fmt/md-staged` with STAGED as the staged files and DIRTY
   as the files with unstaged changes. Returns its calls, in order, each
   [:refused files] or [:formatted files]."
  [staged dirty]
  (let [calls (atom [])]
    (with-redefs [fmt/staged-files             (constantly staged)
                  fmt/unstaged-files           (constantly dirty)
                  fmt/refuse-partially-staged! (fn [files] (swap! calls conj [:refused (vec files)]))
                  fmt/format-and-restage!      (fn [files] (swap! calls conj [:formatted (vec files)]))]
      (with-out-str (fmt/md-staged)))
    @calls))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-fully-staged-markdown-files-are-formatted-and-restaged
  (testing "given two fully staged Markdown files and a Clojure file → both Markdown files are formatted and re-staged"
    (is (= [[:formatted ["a.md" "b.md"]]] (dispatch ["a.md" "src/x.clj" "b.md"] #{}))))
  (testing "given an unstaged change only to a file not staged → the staged file is formatted"
    (is (= [[:formatted ["a.md"]]] (dispatch ["a.md"] #{"notes.md"})))))

(deftest ^{:stratum 1} test-a-partially-staged-markdown-file-stops-the-commit-before-formatting
  (testing "given a staged file with unstaged changes → it is refused and no file is formatted"
    (is (= [[:refused ["b.md"]]] (dispatch ["a.md" "b.md"] #{"b.md"})))))

(deftest ^{:stratum 1} test-a-fixture-is-neither-formatted-nor-refused
  (testing "given a staged fixture with unstaged changes → only the other file is formatted"
    (is (= [[:formatted ["a.md"]]]
           (dispatch ["a.md" "test-resources/x.md"] #{"test-resources/x.md"})))))

(deftest ^{:stratum 1} test-no-staged-markdown-runs-nothing
  (testing "given no staged Markdown → neither formatting nor a refusal runs"
    (is (= [] (dispatch [] #{"b.md"})))))
