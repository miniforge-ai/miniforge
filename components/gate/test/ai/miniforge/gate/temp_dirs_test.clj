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
(ns ai.miniforge.gate.temp-dirs-test
  (:require [ai.miniforge.gate.git-fixtures :as git-fixtures]
            [ai.miniforge.gate.temp-dirs :as temp-dirs]
            [babashka.fs :as fs]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-fixture-paths-share-one-run-root
  (testing "given a fixture repo, outside directory and outside file → all share one parent, which is in the system temp directory"
    (let [parents (set (map fs/parent [(git-fixtures/temp-git-repo {"a.clj" "(ns a)\n"})
                                       (git-fixtures/outside-dir!)
                                       (git-fixtures/outside-file! git-fixtures/outside-text)
                                       (temp-dirs/temp-dir! "plain")]))]
      (is (= 1 (count parents)))
      (is (= (fs/canonicalize (fs/temp-dir))
             (fs/canonicalize (fs/parent (first parents))))))))

(deftest ^{:stratum 0} test-cleanup-hook-keeps-link-targets
  (testing "given a root holding a file and links to a file and a directory outside it → running the hook deletes the root and leaves both targets"
    (let [outside-file (temp-dirs/temp-file! "hook-target" ".clj")
          outside-dir  (temp-dirs/temp-dir! "hook-target-dir")
          kept         (str (fs/path outside-dir "kept.clj"))
          root         (temp-dirs/temp-dir! "hook-root")]
      (spit kept git-fixtures/outside-text)
      (spit (str (fs/path root "a.clj")) git-fixtures/old-text)
      (fs/create-sym-link (fs/path root "file-link") outside-file)
      (fs/create-sym-link (fs/path root "dir-link") outside-dir)
      (.run (temp-dirs/cleanup-hook root))
      (is (not (fs/exists? root)))
      (is (fs/exists? outside-file))
      (is (= git-fixtures/outside-text (slurp kept))))))
