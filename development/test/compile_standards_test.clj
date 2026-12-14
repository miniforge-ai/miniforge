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
(ns compile-standards-test
  "`compile-standards/-main` writes the bundled pack only when every rule
   compiled: a refused rule is missing from the pack, and the written file
   keeps no record of it."
  (:require
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing]]
   [compile-standards]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} main-writes-no-pack-when-a-rule-is-refused-test
  (let [dir   (doto (java.io.File/createTempFile "standards" "") .delete .mkdirs)
        out   (io/file dir "pack.edn")
        exits (atom [])
        run   #(with-out-str
                 (with-redefs-fn {#'compile-standards/standards-dir (str dir)
                                  #'compile-standards/output-path   (str out)
                                  #'compile-standards/exit!         (fn [code] (swap! exits conj code))}
                   compile-standards/-main))]
    (try
      (spit (io/file dir "good.mdc") "---\ndewey: \"001\"\n---\nBody")
      (testing "every rule compiles: the pack is written"
        (is (re-find #"Compiled 1 rules" (run)))
        (is (.exists out))
        (is (= [] @exits)))
      (spit out "previous pack")
      (spit (io/file dir "bad.mdc") "---\ndewey: \"001\"\nexcludeGlobs:\n  - \"vendor/{a,b\"\n---\nBody")
      (testing "a refused rule: each refusal is printed, the pack on disk is unchanged, and it exits 1"
        (let [output (run)]
          (is (re-find #"Not writing .*: 1 rule\(s\) refused" output))
          (is (re-find #":std/bad: .*bad\.mdc: frontmatter excludeGlobs has 'vendor/\{a,b'" output))
          (is (= "previous pack" (slurp out)))
          (is (= [1] @exits))))
      (finally
        (run! #(.delete ^java.io.File %) (reverse (file-seq dir)))))))
