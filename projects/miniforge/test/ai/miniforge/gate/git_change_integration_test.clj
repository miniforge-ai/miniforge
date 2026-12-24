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
   checked base texts, when it passes them, stand in for git's copy."
  (:require [ai.miniforge.gate.git-change :as git-change]
            [ai.miniforge.gate.git-fixtures :refer [head-of temp-git-repo]]
            [babashka.fs :as fs]
            [clojure.test :refer [deftest is]]))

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
