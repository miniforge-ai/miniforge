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
(ns ai.miniforge.phase.file-context-config-test
  "load-files-in-scope's limits come from config/phase/file-context.edn,
   with a fallback only for a missing key. The tests that load the
   namespace again are in projects/miniforge/test."
  (:require
   [ai.miniforge.config.interface :as config]
   [ai.miniforge.phase.file-context :as file-context]
   [ai.miniforge.phase.file-context-config :as sut]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing]])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} shipped
  "The limits the shipped file-context.edn sets."
  []
  (sut/configured-limits (config/load-config-resource sut/config-path)))

(defn- ^{:stratum 0} worktree-of
  "A temp directory holding `n` files, f0.txt and on, of `lines` lines each."
  [n lines]
  (let [root (.toFile (Files/createTempDirectory "file-context-config-test"
                                                  (make-array FileAttribute 0)))]
    (dotimes [i n]
      (spit (io/file root (str "f" i ".txt"))
            (apply str (repeat lines "line\n"))))
    (str root)))

(deftest ^{:stratum 0} test-a-missing-key-falls-back-and-a-bad-value-throws
  (testing "given no keys → the fallback"
    (is (= sut/default-limits (sut/configured-limits {}))))
  (testing "given one key → that key, and the fallback for the other"
    (is (= {:max-files 9 :max-lines-per-file (:max-lines-per-file sut/default-limits)}
           (sut/configured-limits {:file-context/max-files 9}))))
  (testing "given a limit that is not a positive whole number → refused"
    (doseq [k [:file-context/max-files :file-context/max-lines-per-file]
            bad [0 -1 1.5 "25" nil]]
      (is (thrown? Exception (sut/configured-limits {k bad})) (pr-str k bad)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-configured-limits-are-used
  (testing "given both limits → those limits"
    (is (= {:max-files 3 :max-lines-per-file 7}
           (sut/configured-limits {:file-context/max-files 3
                                   :file-context/max-lines-per-file 7}))))
  (testing "given the shipped file → limits holds its values"
    (is (= (shipped) sut/limits)))
  (testing "given limits of 2 files and 3 lines → load-files-in-scope keeps to them"
    (with-redefs [sut/limits {:max-files 2 :max-lines-per-file 3}]
      (let [loaded (file-context/load-files-in-scope
                    (worktree-of 4 10) ["f0.txt" "f1.txt" "f2.txt" "f3.txt"])]
        (is (= [["f0.txt" 3 true] ["f1.txt" 3 true]]
               (mapv (juxt :path :lines :truncated?) loaded))))))
  (testing "given a caller's limits → they win over the configured ones"
    (let [loaded (file-context/load-files-in-scope
                  (worktree-of 3 4) ["f0.txt" "f1.txt" "f2.txt"]
                  {:max-files 1 :max-lines-per-file 2})]
      (is (= [["f0.txt" 2 true]] (mapv (juxt :path :lines :truncated?) loaded))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
