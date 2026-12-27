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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.capsule-clone-default-branch-test
  "A capsule's clone with no branch named: the remote's default, not a
   fixed \"main\"."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.capsule-git :as capsule-git]
   [ai.miniforge.dag-executor.result :as result]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private repo-url "https://h/r.git")

(deftest ^{:stratum 0} test-the-lookup-reads-the-exact-checked-out-branch
  (testing "given the lookup's args → for-each-ref over refs/heads/, printing only HEAD's branch, without heads/"
    (is (= ["for-each-ref" "--format=%(if)%(HEAD)%(then)%(refname:lstrip=2)%(end)" "refs/heads/"]
           capsule-git/checked-out-branch-command))))

(defn- ^{:stratum 0} unresolved?
  "True when R is the error for a clone with no base branch, which names no
   address and carries no data."
  [r]
  (= {:code :capsule-default-branch-unresolved :message (messages/t :oci/default-branch-unresolved)}
     (:error r)))

(defn- ^{:stratum 0} not-utf8?
  "True when R is the error for a clone whose default branch name is not
   valid UTF-8, which names no address and carries no data."
  [r]
  (= {:code :capsule-default-branch-not-utf8 :message (messages/t :oci/default-branch-not-utf8)}
     (:error r)))

(deftest ^{:stratum 0} test-a-failed-branch-lookup-is-returned-as-it-is
  (testing "given a lookup that failed, such as a stopped container → its error, not a request to name a branch"
    (let [failed (result/err :container-command-failed "container c1 is not running")]
      (is (= failed (capsule-git/cloned-base-branch nil failed))))))

(deftest ^{:stratum 0} test-the-not-utf-8-refusal-gives-a-way-out-for-each-cause
  (testing "given the refusal's text → it names U+FFFD, and both ways out:
            name the branch, or rename it on the remote"
    (let [text (messages/t :oci/default-branch-not-utf8)]
      (is (str/includes? text "U+FFFD"))
      (is (str/includes? text "name that branch in the run"))
      (is (str/includes? text "rename the branch on the remote")))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-clone-names-a-branch-only-when-one-is-given
  (testing "given a branch → the clone checks it out"
    (is (= ["git" "clone" "--branch" "feature" "--" repo-url "/work"]
           (capsule-git/clone-command "feature" repo-url "/work"))))
  (testing "given no branch → no --branch, so the remote's HEAD decides"
    (is (= ["git" "clone" "--" repo-url "/work"]
           (capsule-git/clone-command nil repo-url "/work")))))

(deftest ^{:stratum 1} test-the-base-branch-is-the-one-named-else-the-one-cloned
  (testing "given a named branch → it is the base, and the clone is not asked"
    (is (= (result/ok "feature") (capsule-git/cloned-base-branch "feature" nil))))
  (testing "given no name and a lookup that prints one branch → that branch"
    (is (= (result/ok "develop")
           (capsule-git/cloned-base-branch nil (result/ok {:stdout "\n\ndevelop\n\n"})))))
  (testing "given no name and a branch ending in U+2003, which git allows →
            that exact name, not one trimmed to another branch's"
    (is (= (result/ok "release\u2003")
           (capsule-git/cloned-base-branch nil (result/ok {:stdout "\nrelease\u2003\n\n"})))))
  (testing "given no name and a lookup that prints no branch → an error naming no address, not \"main\""
    (is (unresolved? (capsule-git/cloned-base-branch nil (result/ok {:stdout "\n\n"}))))))

(deftest ^{:stratum 1} test-a-default-branch-name-that-is-not-utf-8-is-refused
  (testing "given no name and a lookup printing `caf\\xe9` as a UTF-8 decode
            gives it, with U+FFFD for the byte → the not-UTF-8 error, naming
            no address and no part of the name"
    (let [r (capsule-git/cloned-base-branch nil (result/ok {:stdout (str "caf" capsule-git/decode-replacement "\n")}))]
      (is (not-utf8? r) (pr-str r))
      (is (not (re-find #"caf" (pr-str r))))))
  (testing "given a named branch holding U+FFFD → it is the base, since it is not looked up"
    (is (= (result/ok (str "caf" capsule-git/decode-replacement))
           (capsule-git/cloned-base-branch (str "caf" capsule-git/decode-replacement) nil)))))

(comment
  (clojure.test/run-tests 'ai.miniforge.dag-executor.protocols.impl.runtime.capsule-clone-default-branch-test))
