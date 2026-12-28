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
(ns ai.miniforge.gate.git-change-integration-test
  "The shared git helpers' base text, with a real repository: the caller's
   checked base texts, when it passes them, stand in for git's copy. The
   stale-references gate's base read of a path spelled with ./, which a
   stub cannot show, as git lists it, and its check of a producer whose
   name holds a carriage return."
  (:require [ai.miniforge.gate.git-change :as git-change]
            [ai.miniforge.gate.git-fixtures :refer [head-of temp-git-repo]]
            [ai.miniforge.gate.stale-references.check :as check]
            [ai.miniforge.gate.stale-references.repo :as repo]
            [babashka.fs :as fs]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} base-text-answers-from-the-caller-s-base-texts-test
  (let [dir (temp-git-repo {"a.clj" "(ns a)\n"})
        ctx {:execution/worktree-path dir}
        base (head-of dir)]
    (try
      (is (= "(ns a)\n" (git-change/base-text ctx base "a.clj")) "git's copy, with no map")
      (is (= "(ns checked)\n" (git-change/base-text (assoc ctx :execution/base-texts {"a.clj" "(ns checked)\n"}) base "a.clj"))
          "the map's text, not git's")
      (is (nil? (git-change/base-text (assoc ctx :execution/base-texts {}) base "a.clj"))
          "nil for a path the map does not hold, though git has it")
      (finally (fs/delete-tree dir)))))

(deftest ^{:stratum 0} test-a-base-read-of-a-dot-slash-path-gives-the-file
  (testing "given src/a.clj in the base, read as ./src/a.clj and as src/ → its content, and no file for src/"
    (let [dir (temp-git-repo {"src/a.clj" "(ns a)\n"})
          base (head-of dir)]
      (try
        (is (= ["(ns a)\n" "(ns a)\n" nil]
               (map #(repo/before-content {} dir base %) ["src/a.clj" "./src/a.clj" "src/"])))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 0} test-a-removed-def-in-a-producer-named-with-a-line-break-denies
  (testing "given a producer whose name holds a carriage return, and a change that removes a def an importer calls → the def is an error"
    (let [producer     "src/producer\r.clj"
          new-producer "(ns producer)\n(defn load-ledger [] {})"
          dir          (temp-git-repo {producer           "(ns producer)\n(defn read-ledger [] {})"
                                       "tasks/report.clj" "(ns report (:require [producer :as p]))\n(p/read-ledger)"})]
      (try
        (spit (str dir "/" producer) new-producer)
        (let [result (check/check-stale-references {:code/files [{:path producer :content new-producer :action :modify}]}
                                                   {:execution/worktree-path dir})]
          (is (= [false ["read-ledger"]] [(:passed? result) (mapv :token (:errors result))])))
        (finally (fs/delete-tree dir))))))
