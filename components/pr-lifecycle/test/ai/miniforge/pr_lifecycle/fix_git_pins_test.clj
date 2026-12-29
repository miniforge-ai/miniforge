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
(ns ai.miniforge.pr-lifecycle.fix-git-pins-test
  "The clean environment a fix loop git command starts from, and the
   options and variables pinned on it."
  (:require
   [ai.miniforge.pr-lifecycle.fix-git-env :as git-env]
   [ai.miniforge.pr-lifecycle.fix-helper-rules :as rules]
   [ai.miniforge.pr-lifecycle.fix-git-pins :as sut]
   [ai.miniforge.pr-lifecycle.fix-stage :as fix-stage]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-the-clean-environment-drops-what-the-listing-does-not-show
  (testing "given each stripped variable, a repository variable, trace variables and a GIT_CONFIG_KEY_0 and VALUE_0 pair beside PATH, HOME, GIT_CONFIG_GLOBAL, https_proxy and GIT_EDITOR → only those five remain"
    (let [kept {"PATH" "/usr/bin" "HOME" "/h" "GIT_CONFIG_GLOBAL" "/h/g" "https_proxy" "http://p:3128" "GIT_EDITOR" "vi"}
          dropped ["GIT_SSL_NO_VERIFY" "GIT_EXEC_PATH" "GIT_SSH" "GIT_EXTERNAL_DIFF" "GIT_PROXY_COMMAND" "SSH_ASKPASS"
                   "GIT_DIR" "GIT_CONFIG_COUNT" "GIT_TRACE" "GIT_TRACE_CURL" "GIT_TRACE2_EVENT" "GIT_CURL_VERBOSE"
                   "GIT_CONFIG_KEY_0" "GIT_CONFIG_VALUE_0"]]
      (is (= kept (git-env/clean-env (merge (zipmap dropped (repeat "x")) kept)))))))

(deftest ^{:stratum 0} test-the-pins-allow-one-transport-and-replace-each-program
  (testing "given https, ssh at a path holding a quote, and no transport → GIT_ALLOW_PROTOCOL that transport or empty, the program and object pins in each, and the ssh command only for ssh"
    (let [[https ssh none :as envs] (map #(apply sut/pinned-env %) [["https" nil] ["ssh" "/opt/it's/ssh"] [nil nil]])]
      (is (= ["https" "ssh" ""] (map #(get % "GIT_ALLOW_PROTOCOL") envs)))
      (doseq [env envs]
        (is (= {"GIT_ASKPASS" "" "GIT_EDITOR" ":" "GIT_SEQUENCE_EDITOR" ":" "GIT_PAGER" "cat" "GIT_NO_LAZY_FETCH" "1"
                "GIT_TERMINAL_PROMPT" "0" "GIT_GRAFT_FILE" "/dev/null"}
               (dissoc env "GIT_ALLOW_PROTOCOL" "GIT_SSH_COMMAND" "GIT_SSH_VARIANT"))))
      (is (= ["'/opt/it'\\''s/ssh' -F /dev/null -o BatchMode=yes" "ssh"]
             (map (partial get ssh) ["GIT_SSH_COMMAND" "GIT_SSH_VARIANT"])))
      (is (not-any? #(contains? % "GIT_SSH_COMMAND") [https none]))))
  (testing "given the pinned options → the fix path's options, then no pager, no submodule recursion for any subcommand, push or fetch, no automatic gc or maintenance, and no signed push"
    (is (= (concat fix-stage/fix-git-args
                   ["--no-pager" "-c" "submodule.recurse=false" "-c" "push.recurseSubmodules=no"
                    "-c" "fetch.recurseSubmodules=false" "-c" "gc.auto=0" "-c" "maintenance.auto=false"
                    "-c" "push.gpgSign=false"])
           sut/pinned-args)))
  (testing "given the shipped allowlist → a key exempt for :push is a signer key, and the pinned options turn off push signing"
    (let [push-exempt (keep #(when (some #{:push} (:directions %)) (:key %)) (:fix-helpers/exempt rules/rules))]
      (is (seq push-exempt))
      (is (every? #(re-find #"^gpg" %) push-exempt))
      (is (some #{"push.gpgSign=false"} sut/pinned-args)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
