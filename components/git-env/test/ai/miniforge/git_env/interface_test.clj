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
(ns ai.miniforge.git-env.interface-test
  "The list names every variable the installed git lists, and an
   environment without them keeps every other variable."
  (:require
   [ai.miniforge.git-env.interface :as sut]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} installed-git-local-env-vars
  "The names the installed git prints for `git rev-parse --local-env-vars`,
   which reads no repository. Started with `ProcessBuilder`: other bricks'
   tests redefine `clojure.java.shell/sh`, and may share this JVM."
  []
  (let [process (.start (ProcessBuilder. ["git" "rev-parse" "--local-env-vars"]))]
    (->> (slurp (.getInputStream process))
         str/split-lines
         (remove str/blank?)
         vec)))

(deftest ^{:stratum 0} test-an-environment-without-them-keeps-every-other-variable
  (let [others {"PATH" "/usr/bin" "GIT_SSH_COMMAND" "ssh" "GIT_CONFIG_GLOBAL" "/dev/null"
                "GIT_AUTHOR_NAME" "a"}
        env    (merge others (zipmap sut/repository-env-vars (repeat "inherited")))]
    (testing "given every listed variable and four that bind no repository → the four"
      (is (= others (sut/without-repository-env env))))
    (testing "given a java.util.Map, as System/getenv gives → the same, as a map"
      (is (= others (sut/without-repository-env (java.util.HashMap. ^java.util.Map env)))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-list-names-every-variable-the-installed-git-lists
  (let [names (installed-git-local-env-vars)]
    (testing "given the installed git → it lists names, and the list holds each"
      (is (seq names))
      (is (every? (set sut/repository-env-vars) names) (pr-str names)))
    (testing "given the list → 16 distinct names"
      (is (= 16 (count (set sut/repository-env-vars)) (count sut/repository-env-vars))))))
