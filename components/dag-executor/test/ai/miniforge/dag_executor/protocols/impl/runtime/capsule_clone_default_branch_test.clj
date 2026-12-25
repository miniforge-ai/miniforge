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
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} the-clone-names-a-branch-only-when-one-is-given-test
  (is (= ["git" "clone" "--branch" "feature" "--" "https://h/r.git" "/work"]
         (capsule-git/clone-command "feature" "https://h/r.git" "/work")))
  (is (= ["git" "clone" "--" "https://h/r.git" "/work"]
         (capsule-git/clone-command nil "https://h/r.git" "/work"))
      "no --branch: the remote's HEAD decides"))

(deftest ^{:stratum 0} the-base-branch-is-the-one-named-else-the-one-cloned-test
  (testing "a named branch is the base, and the clone is not asked"
    (is (= (result/ok "feature") (capsule-git/cloned-base-branch "feature" nil "https://h/r.git"))))
  (testing "with none named, the branch the clone checked out"
    (is (= (result/ok "develop")
           (capsule-git/cloned-base-branch nil (result/ok {:stdout "develop\n"}) "https://h/r.git"))))
  (testing "a detached clone, or a symbolic-ref that printed nothing: an
            error naming the repository, not \"main\""
    (doseq [symref [(result/err :container-command-failed "fatal: ref HEAD is not a symbolic ref")
                    (result/ok {:stdout "\n"})]]
      (let [r (capsule-git/cloned-base-branch nil symref "https://h/r.git")]
        (is (= :capsule-default-branch-unresolved (get-in r [:error :code])))
        (is (= (messages/t :oci/default-branch-unresolved {:repo "h/r.git"})
               (get-in r [:error :message])))
        (is (= {:repo "h/r.git"} (get-in r [:error :data])))))))

(deftest ^{:stratum 0} the-error-names-the-repository-by-host-and-path-test
  (testing "no userinfo, query or fragment reaches the error"
    (doseq [[url shown] [["https://h/o/r.git" "h/o/r.git"]
                         ["ssh://user:pass-4242@h/o/r.git" "h/o/r.git"]
                         ["https://h/o/r.git?access_token=tok-4242#frag" "h/o/r.git"]
                         ["git@h:o/r.git" "h:o/r.git"]
                         ["/tmp/work/origin" "/tmp/work/origin"]]]
      (let [r (capsule-git/cloned-base-branch nil (result/ok {:stdout ""}) url)]
        (is (= (messages/t :oci/default-branch-unresolved {:repo shown}) (get-in r [:error :message])) url)
        (is (= {:repo shown} (get-in r [:error :data])) url)
        (is (not (re-find #"4242|tok-|pass" (pr-str r))) url)))))

(comment
  (clojure.test/run-tests 'ai.miniforge.dag-executor.protocols.impl.runtime.capsule-clone-default-branch-test))
