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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli-git-version-test
  "The git floors a capsule checks, for per-command credentials and for the
   merge of a DAG task's parents, against `git --version` output."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.git-credentials :as git-credentials]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.git-version :as git-version]
   [ai.miniforge.dag-executor.result :as result]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} version
  "The exec result of `git --version` for git `v`."
  [v]
  (result/ok {:exit-code 0 :stdout (str "git version " v "\n") :stderr ""}))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-each-use-has-its-floor
  (testing "given git just below each floor → below it; given git at the floor → not"
    (doseq [[use below at] [[:credentials "2.30.9" "2.31.0"] [:merge "2.32.7" "2.33.0"]]]
      (is (git-version/below? (version below) (use git-version/floors)) below)
      (is (not (git-version/below? (version at) (use git-version/floors))) at)))
  (testing "given output that is not a git version, or none → not below"
    (doseq [out ["" "not a version\n" nil]]
      (is (false? (git-version/below? (result/ok {:exit-code 0 :stdout out}) [2 33])) (pr-str out)))))

(deftest ^{:stratum 1} test-credentials-check-the-credential-floor
  (testing "given git 2.31.0 → the version result, unchanged; given 2.30.9 →
            :git-too-old naming that version"
    (is (= (version "2.31.0") (git-credentials/credential-git-check (version "2.31.0"))))
    (let [r (git-credentials/credential-git-check (version "2.30.9"))]
      (is (= :git-too-old (get-in r [:error :code])))
      (is (re-find #"git version 2\.30\.9" (get-in r [:error :message]))))))
