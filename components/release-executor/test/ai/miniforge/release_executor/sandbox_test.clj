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
(ns ai.miniforge.release-executor.sandbox-test
  "Unit tests for sandbox operations.

   Uses a mock executor to verify correct command generation
   without requiring Docker."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [clojure.string]
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.release-executor.pr-lookup :as pr-lookup]
   [ai.miniforge.release-executor.sandbox :as sandbox]
   [ai.miniforge.release-executor.shell :as shell]
   [ai.miniforge.release-executor.sandbox.commands :as commands]
   [ai.miniforge.release-executor.sandbox.git-env :as git-env]))

;------------------------------------------------------------------------------ Layer 0

;; ============================================================================
;; Mock executor
;; ============================================================================
(defn ^{:stratum 0} cmd-str
  "Normalize an exec! command (a shell string or an argv vector) into a
   plain space-joined string for substring matching in tests. A vector's
   own (str ...) form quotes each element (e.g. [\"git\" \"fetch\"]),
   which breaks a multi-word substring check like \"git fetch\" — joining
   instead reproduces the same plain text a string command would have."
  [command]
  (if (vector? command)
    (clojure.string/join " " command)
    (str command)))

(defn- ^{:stratum 0} exit-0
  "A mock executor reply for a command that succeeds and prints `stdout`."
  [stdout]
  {:exit-code 0 :stdout stdout :stderr ""})

(def ^{:stratum 0} ^:private sigint-exit-code
  "Exit status of a command stopped by SIGINT (128 + 2), which
   commands/exec! reads as interrupted."
  130)

(deftest ^{:stratum 0} write-file-roundtrip-base64-test
  (testing "write-file! base64 encoding is valid"
    (let [content "(ns foo)\n(defn bar [x]\n  (* x 2))"
          encoded (.encodeToString (java.util.Base64/getEncoder)
                                   (.getBytes content "UTF-8"))
          decoded (String. (.decode (java.util.Base64/getDecoder) encoded) "UTF-8")]
      (is (= content decoded)))))

(defn- ^{:stratum 0} push-recording-executor
  "Executor whose origin is `origin-url`, whose first `git push` fails and
   later ones succeed. Records each [command opts] in `calls`."
  [origin-url calls]
  (let [pushes (atom 0)]
    (reify
      dag/TaskExecutor
      (execute! [_ _env-id command opts]
        (swap! calls conj [(str command) opts])
        (dag/ok (cond
                  (clojure.string/includes? (str command) "get-url")
                  {:exit-code 0 :stdout origin-url :stderr ""}
                  (and (clojure.string/includes? (str command) "git push")
                       (= 1 (swap! pushes inc)))
                  {:exit-code 1 :stdout "" :stderr "auth failed"}
                  :else {:exit-code 0 :stdout "" :stderr ""}))))))

(deftest ^{:stratum 0} exec-executor-error-includes-output-test
  (testing "exec! includes :output even when the executor itself errors (not just a nonzero exit)"
    (let [failing-exec (reify
                          dag/TaskExecutor
                          (executor-type [_] :mock)
                          (available? [_] (dag/ok {:available? true}))
                          (acquire-environment! [_ _ _] (dag/ok {}))
                          (execute! [_ _env-id _command _opts]
                            (dag/err :executor-unavailable "container is gone"))
                          (copy-to! [_ _ _ _] (dag/ok {}))
                          (copy-from! [_ _ _ _] (dag/ok {}))
                          (release-environment! [_ _] (dag/ok {}))
                          (environment-status [_ _] (dag/ok {:status :running})))
          result (sandbox/exec! failing-exec "env-1" "git status")]
      (is (not (:success? result)))
      (is (contains? result :output)
          "executor-level failures must still carry an :output key, matching the docstring's contract")
      (is (= "" (:output result))))))

;; ============================================================================
;; safe container path validation tests
;; ============================================================================
(defn- ^{:stratum 0} assert-rejected-path
  [result expected-type expected-message-pattern]
  (is (false? (:success? result)))
  (is (re-find expected-message-pattern (:error result)))
  (is (= expected-type (:type result))))

;; ============================================================================
;; detect-default-branch tests
;; ============================================================================
(deftest ^{:stratum 0} detect-default-branch-falls-back-when-output-is-blank-test
  (testing "detect-default-branch falls back to main when exec! returns a blank
            :output (e.g. the executor-error branch, which always includes
            :output \"\") rather than producing an empty branch name"
    (let [failing-exec (reify
                          dag/TaskExecutor
                          (executor-type [_] :mock)
                          (available? [_] (dag/ok {:available? true}))
                          (acquire-environment! [_ _ _] (dag/ok {}))
                          (execute! [_ _env-id _command _opts]
                            (dag/err :executor-unavailable "container is gone"))
                          (copy-to! [_ _ _ _] (dag/ok {}))
                          (copy-from! [_ _ _ _] (dag/ok {}))
                          (release-environment! [_ _] (dag/ok {}))
                          (environment-status [_ _] (dag/ok {:status :running})))]
      (is (= "main" (sandbox/detect-default-branch failing-exec "env-1"))))))

(deftest ^{:stratum 0} push-probe-asks-one-checkout-test
  (testing "the probe's destination checks and its ls-remote all run in the
            checkout the caller's opts select"
    (let [seen (atom [])
          exec (reify
                 dag/TaskExecutor
                 (executor-type [_] :mock)
                 (available? [_] (dag/ok {:available? true}))
                 (acquire-environment! [_ _ _] (dag/ok {}))
                 (execute! [_ _env-id _command opts]
                   (swap! seen conj (:workdir opts))
                   (dag/ok {:exit-code 0 :stdout "git@github.com:org/repo.git" :stderr ""}))
                 (copy-to! [_ _ _ _] (dag/ok {}))
                 (copy-from! [_ _ _ _] (dag/ok {}))
                 (release-environment! [_ _] (dag/ok {}))
                 (environment-status [_ _] (dag/ok {:status :running})))]
      (sandbox/remote-branch-sha! exec "env-1" "feat/test" {:workdir "/repo"})
      (is (= ["/repo" "/repo" "/repo"] @seen)))))

;; ============================================================================
;; remote-branch-sha! tests
;; ============================================================================
(def ^{:stratum 0} ^:private origin-url-response
  "What the get-url checks of `remote-branch-sha!` read: one origin URL."
  {:exit-code 0 :stdout "https://github.com/o/r.git" :stderr ""})

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} create-pr-lookups-run-where-gh-runs-test
  (testing "given exec-opts with a :workdir and a token → the git lookups run
            in that directory without the token; gh gets both"
    (let [calls (atom [])
          opts  {:workdir "/wt" :env {"GH_TOKEN" "tok"}}
          _     (sandbox/create-pr! (push-recording-executor "git@github.com:o/r.git" calls) "env-1"
                                    {:title "PR" :body "" :base-branch "main"} opts)
          opts-of (fn [needle] (some (fn [[cmd o]] (when (clojure.string/includes? cmd needle) o)) @calls))]
      (doseq [needle ["--show-current" "get-url"]]
        (is (= "/wt" (:workdir (opts-of needle))) needle)
        (is (nil? (:env (opts-of needle))) needle))
      (is (= opts (select-keys (opts-of "gh pr create") [:workdir :env]))))))

(deftest ^{:stratum 1} push-branch-token-retry-test
  (testing "a failed push is retried once with the token in that push's
            environment; origin is never rewritten and no command line
            carries the token"
    (let [calls (atom [])
          r (sandbox/push-branch! (push-recording-executor "git@github.com:org/repo.git" calls)
                                  "env-1" "feat/test" {:env {"GH_TOKEN" "tok123"} :workdir "/repo"})
          [retry-cmd retry-opts] (last @calls)
          env (:env retry-opts)]
      (is (:success? r))
      (is (clojure.string/includes? retry-cmd "git push -u origin feat/test"))
      (is (not-any? (fn [[cmd _]] (re-find #"set-url|tok123" cmd)) @calls))
      (is (= "/repo" (:workdir retry-opts)))
      (is (= "3" (get env "GIT_CONFIG_COUNT")))
      (is (= ["http.https://github.com/.extraHeader"
              (str "Authorization: Basic "
                   (.encodeToString (java.util.Base64/getEncoder) (.getBytes "x-access-token:tok123")))]
             [(get env "GIT_CONFIG_KEY_1") (get env "GIT_CONFIG_VALUE_1")]))
      (is (= ["url.https://github.com/.insteadOf" "git@github.com:"]
             [(get env "GIT_CONFIG_KEY_2") (get env "GIT_CONFIG_VALUE_2")])))))

(deftest ^{:stratum 1} credentialed-commands-run-with-hooks-off-test
  (let [hooks-off  {"GIT_CONFIG_COUNT" "1" "GIT_CONFIG_KEY_0" "core.hooksPath" "GIT_CONFIG_VALUE_0" "/dev/null"}
        env-of     (fn [calls needle] (keep (fn [[cmd o]] (when (clojure.string/includes? cmd needle) (:env o))) @calls))]
    (testing "both pushes of push-branch! asking for git credentials run with
              hooks off; the retry's entry comes after the token's"
      (let [calls (atom [])]
        (sandbox/push-branch! (push-recording-executor "git@github.com:o/r.git" calls) "env-1" "feat/x"
                              {:env {"GH_TOKEN" "tok"} :git-credentials? true})
        (let [[first-push retry] (env-of calls "git push")]
          (is (= (assoc hooks-off "GH_TOKEN" "tok") first-push))
          (is (= ["4" "core.hooksPath" "/dev/null"]
                 [(get retry "GIT_CONFIG_COUNT") (get retry "GIT_CONFIG_KEY_3") (get retry "GIT_CONFIG_VALUE_3")])))))
    (testing "a credentialed fetch and ls-remote, with no token, run with hooks off"
      (let [calls (atom [])
            exec  (push-recording-executor "https://github.com/o/r.git" calls)]
        (sandbox/fetch-branch! exec "env-1" "parent/branch")
        (sandbox/remote-branch-sha! exec "env-1" "feat/x" {})
        (is (= [hooks-off] (env-of calls "git fetch")))
        (is (= [hooks-off] (env-of calls "ls-remote")))))
    (testing "a command that asks for no credential gets no hooks entry"
      (let [calls (atom [])]
        (sandbox/push-branch! (push-recording-executor "https://evil.example/x.git" calls) "env-1" "feat/x"
                              {:env {"GH_TOKEN" "tok"}})
        (is (= [{"GH_TOKEN" "tok"}] (env-of calls "git push")))))
    (testing "hook-free-env numbers its entry after the ones the env holds"
      (is (= {"GIT_CONFIG_COUNT" "3" "GIT_CONFIG_KEY_0" "a" "GIT_CONFIG_VALUE_0" "1"
              "GIT_CONFIG_KEY_1" "b" "GIT_CONFIG_VALUE_1" "2"
              "GIT_CONFIG_KEY_2" "core.hooksPath" "GIT_CONFIG_VALUE_2" "/dev/null"}
             (git-env/hook-free-env {"GIT_CONFIG_COUNT" "2" "GIT_CONFIG_KEY_0" "a" "GIT_CONFIG_VALUE_0" "1"
                                     "GIT_CONFIG_KEY_1" "b" "GIT_CONFIG_VALUE_1" "2"}))))))

(deftest ^{:stratum 1} push-branch-token-retry-is-github-only-test
  (testing "an origin on another host, which untrusted code may have set, gets
            no retry, so the token is never sent there"
    (let [calls (atom [])
          r (sandbox/push-branch! (push-recording-executor "https://evil.example/x.git" calls)
                                  "env-1" "feat/test" {:env {"GH_TOKEN" "tok123"}})]
      (is (not (:success? r)))
      (is (= 1 (count (filter (fn [[cmd _]] (clojure.string/includes? cmd "git push")) @calls)))))))

(deftest ^{:stratum 1} push-branch-token-retry-reads-github-host-like-git-test
  (testing "github.com in another case or with its default port is still
            github.com, so those origins get the retry"
    (doseq [origin ["https://GITHUB.COM/org/repo.git" "https://github.com:443/org/repo.git"]]
      (let [calls (atom [])]
        (is (:success? (sandbox/push-branch! (push-recording-executor origin calls)
                                             "env-1" "feat/test" {:env {"GH_TOKEN" "tok123"}}))
            origin)))
    (is (nil? (commands/token-auth-env "https://github.com:8443/org/repo.git" "tok")))))

(defn ^{:stratum 1} create-mock-executor
  "Create a mock executor that records commands and returns configurable results.

   Options:
   - :responses - map of command-substring -> {:exit-code :stdout :stderr}
   - :default-response - default response for unmatched commands

   Returns [executor commands-atom] where commands-atom captures all executed commands."
  [& {:keys [responses default-response]
      :or {responses {}
           default-response {:exit-code 0 :stdout "" :stderr ""}}}]
  (let [commands (atom [])]
    [(reify
       dag/TaskExecutor
       (executor-type [_] :mock)
       (available? [_] (dag/ok {:available? true}))
       (acquire-environment! [_ _ _] (dag/ok {:environment-id "mock-env"}))
       (execute! [_ _env-id command _opts]
         (swap! commands conj command)
         (let [response (or (some (fn [[substr resp]]
                                    (when (clojure.string/includes? (cmd-str command) substr)
                                      resp))
                                  responses)
                            default-response)]
           (dag/ok response)))
       (copy-to! [_ _ _ _] (dag/ok {}))
       (copy-from! [_ _ _ _] (dag/ok {}))
       (release-environment! [_ _] (dag/ok {:released? true}))
       (environment-status [_ _] (dag/ok {:status :running})))
     commands]))

(deftest ^{:stratum 1} fetches-ask-for-git-credentials-test
  (testing "fetch-branch! and create-branch!'s fetch ask the executor for
            git credentials, since origin in the capsule holds none"
    (let [fetch-opts (atom [])
          exec (reify
                 dag/TaskExecutor
                 (execute! [_ _env-id command opts]
                   (when (clojure.string/includes? (cmd-str command) "git fetch")
                     (swap! fetch-opts conj opts))
                   (dag/ok {:exit-code 0 :stdout "refs/remotes/origin/main\n" :stderr ""})))]
      (sandbox/fetch-branch! exec "env-1" "parent/branch")
      (sandbox/create-branch! exec "env-1" "feat/x")
      (is (= 2 (count @fetch-opts)))
      (is (every? :git-credentials? @fetch-opts)))))

(deftest ^{:stratum 1} timed-out-push-is-not-retried-over-https-test
  (testing "a push stopped at its deadline may have reached origin: it comes
            back as timed out, with no HTTPS token retry behind it"
    (let [cmds (atom [])
          exec (reify dag/TaskExecutor
                 (executor-type [_] :mock)
                 (available? [_] (dag/ok {:available? true}))
                 (acquire-environment! [_ _ _] (dag/ok {:environment-id "e"}))
                 (execute! [_ _ command _]
                   (swap! cmds conj (cmd-str command))
                   (dag/ok (if (clojure.string/starts-with? (cmd-str command) "git push")
                             {:exit-code 124 :stdout "" :stderr "timed out"}
                             {:exit-code 0 :stdout "git@github.com:o/r.git" :stderr ""})))
                 (copy-to! [_ _ _ _] (dag/ok {}))
                 (copy-from! [_ _ _ _] (dag/ok {}))
                 (release-environment! [_ _] (dag/ok {:released? true}))
                 (environment-status [_ _] (dag/ok {:status :running})))
          r    (sandbox/push-branch! exec "e" "feature/x" {:env {"GH_TOKEN" "t"}})]
      (is (not (:success? r)))
      (is (:timed-out? r))
      (is (not-any? #(clojure.string/includes? % "set-url") @cmds)))))

(deftest ^{:stratum 1} push-probe-ls-remote-asks-for-git-credentials-test
  (testing "remote-branch-sha!'s ls-remote asks the executor for git
            credentials; its local get-url checks do not"
    (let [calls (atom [])
          exec (reify
                 dag/TaskExecutor
                 (execute! [_ _env-id command opts]
                   (swap! calls conj [(cmd-str command) (:git-credentials? opts)])
                   (dag/ok {:exit-code 0 :stdout "https://github.com/o/r.git" :stderr ""})))]
      (sandbox/remote-branch-sha! exec "env-1" "feat/x" {:workdir "/repo"})
      (is (= [["git remote get-url origin" nil]
              ["git remote get-url --push --all origin" nil]
              ["git ls-remote origin refs/heads/feat/x" true]]
             @calls)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} remote-branch-sha-reads-the-exact-ref-test
  (testing "a decoy ref listed before the branch: the branch's own sha"
    (let [[exec _] (create-mock-executor
                    :responses {"ls-remote" {:exit-code 0 :stderr ""
                                             :stdout (str "decoy\trefs/heads/a/refs/heads/main\n"
                                                          "real\trefs/heads/main\n")}}
                    :default-response origin-url-response)
          r (sandbox/remote-branch-sha! exec "env-1" "main" {})]
      (is (:success? r))
      (is (= "real" (:sha r)))))
  (testing "only a decoy ref: the branch does not exist"
    (let [[exec _] (create-mock-executor
                    :responses {"ls-remote" {:exit-code 0 :stderr ""
                                             :stdout "decoy\trefs/heads/a/refs/heads/main\n"}}
                    :default-response origin-url-response)
          r (sandbox/remote-branch-sha! exec "env-1" "main" {})]
      (is (:success? r))
      (is (nil? (:sha r))))))

;; ============================================================================
;; check-gh-auth! tests
;; ============================================================================
(deftest ^{:stratum 2} check-gh-auth-success-test
  (testing "check-gh-auth! returns authenticated when gh auth status succeeds"
    (let [[exec _cmds] (create-mock-executor
                        :responses {"gh auth status" {:exit-code 0 :stdout "Logged in" :stderr ""}})
          result (sandbox/check-gh-auth! exec "env-1")]
      (is (:available? result))
      (is (:authenticated? result)))))

(deftest ^{:stratum 2} check-gh-auth-failure-test
  (testing "check-gh-auth! returns unauthenticated when gh auth status fails"
    (let [[exec _cmds] (create-mock-executor
                        :responses {"gh auth status" {:exit-code 1 :stdout "" :stderr "not logged in"}})
          result (sandbox/check-gh-auth! exec "env-1")]
      (is (:available? result))
      (is (not (:authenticated? result))))))

(deftest ^{:stratum 2} check-gh-auth-with-token-opts-test
  (testing "check-gh-auth! accepts opts for GH_TOKEN injection"
    (let [[exec _cmds] (create-mock-executor
                        :responses {"gh auth status" {:exit-code 0 :stdout "Logged in" :stderr ""}})
          result (sandbox/check-gh-auth! exec "env-1" {:env {"GH_TOKEN" "test-token"}})]
      (is (:available? result))
      (is (:authenticated? result)))))

(deftest ^{:stratum 2} check-gh-auth-two-arity-backward-compatible-test
  (testing "check-gh-auth! works with 2-arg call (no opts)"
    (let [[exec _cmds] (create-mock-executor
                        :responses {"gh auth status" {:exit-code 0 :stdout "Logged in" :stderr ""}})
          result (sandbox/check-gh-auth! exec "env-1")]
      (is (:authenticated? result)))))

;; ============================================================================
;; create-branch! tests
;; ============================================================================
(deftest ^{:stratum 2} create-branch-success-test
  (testing "create-branch! issues fetch and checkout commands"
    (let [[exec cmds] (create-mock-executor
                       :responses {"git symbolic-ref" {:exit-code 0 :stdout "refs/remotes/origin/main\n" :stderr ""}
                                   "git fetch" {:exit-code 0 :stdout "" :stderr ""}
                                   "git checkout" {:exit-code 0 :stdout "" :stderr ""}})
          result (sandbox/create-branch! exec "env-1" "feat/my-branch")]
      (is (:success? result))
      (is (= "feat/my-branch" (:branch result)))
      (is (= "main" (:base-branch result)))
      ;; Verify commands were issued — fetch is now an argv vector (not a
      ;; shell string), so match via cmd-str rather than assuming a string
      (is (some #(clojure.string/includes? (cmd-str %) "git fetch origin main") @cmds))
      (is (some #(clojure.string/includes? (cmd-str %) "git checkout -b feat/my-branch") @cmds)))))

(deftest ^{:stratum 2} create-branch-fetch-failure-test
  (testing "create-branch! fails when fetch fails"
    (let [[exec _cmds] (create-mock-executor
                        :responses {"git symbolic-ref" {:exit-code 0 :stdout "refs/remotes/origin/main\n" :stderr ""}
                                    "git fetch" {:exit-code 1 :stdout "" :stderr "fatal: fetch failed"}})
          result (sandbox/create-branch! exec "env-1" "feat/branch")]
      (is (not (:success? result)))
      (is (clojure.string/includes? (:error result) "fetch")))))

(deftest ^{:stratum 2} create-branch-rejects-unsafe-default-branch-test
  (testing "create-branch! validates the detected default branch before fetching —
            an unsafe default-branch (e.g. an option-injection name) aborts before
            any fetch/checkout is attempted"
    (let [[exec cmds] (create-mock-executor
                       :responses {"git symbolic-ref" {:exit-code 0 :stdout "-x\n" :stderr ""}})
          result (sandbox/create-branch! exec "env-1" "feat/branch")]
      (is (not (:success? result)))
      (is (empty? (filter #(clojure.string/includes? (cmd-str %) "fetch") @cmds))
          "no fetch is attempted once the default branch itself fails validation"))))

(deftest ^{:stratum 2} create-branch-uses-head-not-origin-base-test
  (testing "create-branch! checks out off HEAD so phase-boundary commits
            already on the task branch carry forward into the release branch"
    (let [[exec cmds] (create-mock-executor
                       :responses {"git symbolic-ref" {:exit-code 0 :stdout "refs/remotes/origin/main\n" :stderr ""}
                                   "git fetch" {:exit-code 0 :stdout "" :stderr ""}
                                   "git checkout" {:exit-code 0 :stdout "" :stderr ""}})
          result (sandbox/create-branch! exec "env-1" "release/x")]
      (is (:success? result))
      (is (= "main" (:base-branch result)))
      (let [checkout (some #(when (clojure.string/includes? (str %) "git checkout -b release/x") %)
                           @cmds)]
        (is (some? checkout)
            "checkout command must be issued for the new branch")
        (is (not (clojure.string/includes? (str checkout) "origin/main"))
            "checkout must not reset to origin/<base>; HEAD is the source of truth
             so prior phase-boundary commits stay on the new branch")))))

(deftest ^{:stratum 2} commits-ahead-of-base-parses-count-test
  (testing "commits-ahead-of-base returns the parsed integer count"
    (let [[exec _] (create-mock-executor
                    :responses {"git rev-list" {:exit-code 0 :stdout "3\n" :stderr ""}})]
      (is (= 3 (sandbox/commits-ahead-of-base exec "env-1" "main")))))
  (testing "commits-ahead-of-base returns nil on git failure"
    (let [[exec _] (create-mock-executor
                    :responses {"git rev-list" {:exit-code 128 :stdout "" :stderr "fatal"}})]
      (is (nil? (sandbox/commits-ahead-of-base exec "env-1" "main")))))
  (testing "commits-ahead-of-base returns nil on unparseable output (treat as unknown, not zero)"
    (let [[exec _] (create-mock-executor
                    :responses {"git rev-list" {:exit-code 0 :stdout "" :stderr ""}})]
      (is (nil? (sandbox/commits-ahead-of-base exec "env-1" "main"))))))

;; ============================================================================
;; write-file! tests
;; ============================================================================
(deftest ^{:stratum 2} write-file-generates-base64-command-test
  (testing "write-file! encodes content as base64 and creates parent dirs"
    (let [[exec cmds] (create-mock-executor)
          result (sandbox/write-file! exec "env-1" "src/foo.clj" "(ns foo)")]
      (is (:success? result))
      (let [cmd (first @cmds)]
        ;; Should contain mkdir -p for parent dir
        (is (clojure.string/includes? cmd "mkdir -p"))
        ;; Should contain base64 decode
        (is (clojure.string/includes? cmd "base64 -d"))))))

;; ============================================================================
;; delete-file! tests
;; ============================================================================
(deftest ^{:stratum 2} delete-file-command-test
  (testing "delete-file! issues rm -f command"
    (let [[exec cmds] (create-mock-executor)]
      (sandbox/delete-file! exec "env-1" "src/old.clj")
      (is (= 1 (count @cmds)))
      (is (clojure.string/includes? (first @cmds) "rm -f")))))

;; ============================================================================
;; stage-files! tests
;; ============================================================================
(deftest ^{:stratum 2} stage-all-files-test
  (testing "stage-files! with :all issues git add ."
    (let [[exec cmds] (create-mock-executor)]
      (sandbox/stage-files! exec "env-1" :all)
      (is (= "git add ." (first @cmds))))))

(deftest ^{:stratum 2} stage-specific-files-test
  (testing "stage-files! with specific paths issues git add with paths"
    (let [[exec cmds] (create-mock-executor)]
      (sandbox/stage-files! exec "env-1" ["src/a.clj" "src/b.clj"])
      (let [cmd (first @cmds)]
        (is (clojure.string/includes? cmd "git add"))
        (is (clojure.string/includes? cmd "src/a.clj"))
        (is (clojure.string/includes? cmd "src/b.clj"))))))

(deftest ^{:stratum 2} stage-files-rejects-unsafe-path-test
  (testing "stage-files! rejects a path containing a shell metacharacter instead of
            interpolating it unescaped into the git add command"
    (let [[exec cmds] (create-mock-executor)
          result (sandbox/stage-files! exec "env-1" ["src/a.clj" "src/evil'; rm -rf /'.clj"])]
      (is (false? (:success? result)))
      (is (empty? @cmds) "no command is shelled out once an unsafe path is found"))))

(deftest ^{:stratum 2} stage-files-empty-paths-is-a-no-op-test
  (testing "stage-files! with an empty or nil file-paths short-circuits to a no-op
            success without shelling out — not relying on git's own bare `git add`
            no-args behavior"
    (let [[exec cmds] (create-mock-executor)]
      (is (:success? (sandbox/stage-files! exec "env-1" [])))
      (is (:success? (sandbox/stage-files! exec "env-1" nil)))
      (is (empty? @cmds) "no exec! call is made for an empty/nil file-paths"))))

;; ============================================================================
;; commit-changes! tests
;; ============================================================================
(deftest ^{:stratum 2} commit-changes-success-test
  (testing "commit-changes! commits and returns sha"
    (let [[exec cmds] (create-mock-executor
                       :responses {"git commit" {:exit-code 0 :stdout "1 file changed" :stderr ""}
                                   "git rev-parse" {:exit-code 0 :stdout "abc1234\n" :stderr ""}})
          result (sandbox/commit-changes! exec "env-1" "feat: add feature")]
      (is (:success? result))
      (is (= "abc1234" (:commit-sha result)))
      (is (some #(clojure.string/includes? % "git commit") @cmds)))))

(deftest ^{:stratum 2} commit-changes-escapes-quotes-test
  (testing "commit-changes! escapes single quotes in commit message"
    (let [[exec cmds] (create-mock-executor
                       :responses {"git commit" {:exit-code 0 :stdout "" :stderr ""}
                                   "git rev-parse" {:exit-code 0 :stdout "def5678\n" :stderr ""}})]
      (sandbox/commit-changes! exec "env-1" "fix: it's working")
      (let [cmd (first @cmds)]
        ;; Should contain escaped single quote
        (is (clojure.string/includes? cmd "it'\\''s working"))))))

(deftest ^{:stratum 2} commit-changes-rev-parse-failure-test
  (testing "commit-changes! surfaces a rev-parse failure instead of reporting a
            phantom success with a missing sha"
    (let [[exec _cmds] (create-mock-executor
                        :responses {"git commit" {:exit-code 0 :stdout "1 file changed" :stderr ""}
                                    "git rev-parse" {:exit-code 1 :stdout "" :stderr "fatal: bad revision 'HEAD'"}})
          result (sandbox/commit-changes! exec "env-1" "feat: add feature")]
      (is (not (:success? result)))
      (is (nil? (:commit-sha result)))
      (is (clojure.string/includes? (:error result) "bad revision")))))

;; ============================================================================
;; push-branch! tests
;; ============================================================================
(deftest ^{:stratum 2} push-branch-command-test
  (testing "push-branch! issues git push -u origin"
    (let [[exec cmds] (create-mock-executor)
          result (sandbox/push-branch! exec "env-1" "feat/branch")]
      (is (:success? result))
      (is (clojure.string/includes? (first @cmds) "git push -u origin feat/branch")))))

;; ============================================================================
;; create-pr! tests
;; ============================================================================
(deftest ^{:stratum 2} create-pr-success-test
  (testing "create-pr! calls gh pr create and parses PR URL"
    (let [[exec cmds] (create-mock-executor
                       :responses {"gh pr create" {:exit-code 0
                                                   :stdout "https://github.com/org/repo/pull/42\n"
                                                   :stderr ""}})
          result (sandbox/create-pr! exec "env-1"
                                     {:title "Add feature"
                                      :body "Description here"
                                      :base-branch "main"})]
      (is (:success? result))
      (is (= 42 (:pr-number result)))
      (is (= "https://github.com/org/repo/pull/42" (:pr-url result)))
      (let [cmd (some #(when (clojure.string/includes? (cmd-str %) "gh pr create") %) @cmds)]
        (is (some? cmd))
        (is (clojure.string/includes? cmd "--title"))
        (is (clojure.string/includes? cmd "--base main"))))))

(deftest ^{:stratum 2} create-pr-names-checked-out-branch-test
  (let [gh-cmds (fn [cmds] (filter #(clojure.string/includes? (cmd-str %) "gh pr create") cmds))
        open    (fn [branch-reply]
                  (let [[exec cmds] (create-mock-executor
                                     :responses {(cmd-str pr-lookup/branch-argv)   branch-reply
                                                 (cmd-str pr-lookup/push-url-argv) (exit-0 "git@github.com:o/r.git\n")
                                                 "gh pr create" (exit-0 "https://github.com/org/repo/pull/42\n")})]
                    [(sandbox/create-pr! exec "env-1" {:title "PR" :body "" :base-branch "main"})
                     @cmds]))]
    (testing "on a branch → gh is given it as --head, named as origin's"
      (let [[result cmds] (open (exit-0 "release/x\n"))]
        (is (:success? result))
        (is (clojure.string/ends-with? (first (gh-cmds cmds)) " --head o:release/x"))))
    (testing "detached HEAD (no branch printed) → no --head; gh's own detection decides"
      (let [[result cmds] (open (exit-0 ""))]
        (is (:success? result))
        (is (not (clojure.string/includes? (first (gh-cmds cmds)) "--head")))))
    (testing "a branch name unsafe in a shell command → failure, gh not run"
      (let [[result cmds] (open (exit-0 "a$(id)\n"))]
        (is (not (:success? result)))
        (is (empty? (gh-cmds cmds)))))
    (testing "an interrupted or timed-out lookup → that failure, gh not run"
      (let [[interrupted cmds-1] (open {:exit-code sigint-exit-code :stdout "" :stderr ""})
            [timed-out cmds-2]   (open {:exit-code shell/timeout-exit-code :stdout "" :stderr ""})]
        (is (:interrupted? interrupted))
        (is (:timed-out? timed-out))
        (is (empty? (gh-cmds (concat cmds-1 cmds-2))))))))

(deftest ^{:stratum 2} create-pr-failure-test
  (testing "create-pr! returns failure when gh pr create fails"
    (let [[exec _cmds] (create-mock-executor
                        :responses {"gh pr create" {:exit-code 1
                                                    :stdout ""
                                                    :stderr "not authenticated"}})
          result (sandbox/create-pr! exec "env-1"
                                     {:title "PR" :body "" :base-branch "main"})]
      (is (not (:success? result)))
      (is (some? (:error result))))))

(deftest ^{:stratum 2} create-pr-unconfirmed-is-failure-test
  (testing "gh pr create exits 0 but prints no PR URL → FAILURE, not a phantom
            success (the original 'doc but no PR' symptom)"
    (let [[exec _cmds] (create-mock-executor
                        :responses {"gh pr create" {:exit-code 0
                                                    :stdout ""
                                                    :stderr ""}})
          result (sandbox/create-pr! exec "env-1"
                                     {:title "PR" :body "" :base-branch "main"})]
      (is (not (:success? result)) "unconfirmed PR must not report success")
      (is (nil? (:pr-number result)))
      (is (some? (:error result))))))

(deftest ^{:stratum 2} create-pr-reuses-existing-pr-test
  (testing "a branch that already has an open PR reuses it (no duplicate)"
    (let [[exec cmds] (create-mock-executor
                       :responses {"gh pr create"
                                   {:exit-code 1 :stdout ""
                                    :stderr "a pull request for branch \"feat/x\" already exists"}
                                   "gh pr view"
                                   {:exit-code 0
                                    :stdout "https://github.com/org/repo/pull/7\n" :stderr ""}})
          result (sandbox/create-pr! exec "env-1"
                                     {:title "PR" :body "" :base-branch "main"})]
      (is (:success? result) "existing PR is reused as success")
      (is (= 7 (:pr-number result)))
      (is (= "https://github.com/org/repo/pull/7" (:pr-url result)))
      (is (some #(clojure.string/includes? % "gh pr view") @cmds)
          "resolves the existing PR via gh pr view"))))

(deftest ^{:stratum 2} create-pr-already-exists-but-unresolvable-fails-test
  (testing "PR already exists but gh pr view can't resolve it → failure (no phantom)"
    (let [[exec _cmds] (create-mock-executor
                        :responses {"gh pr create"
                                    {:exit-code 1 :stdout ""
                                     :stderr "a pull request already exists"}
                                    "gh pr view"
                                    {:exit-code 1 :stdout "" :stderr "no pull requests found"}})
          result (sandbox/create-pr! exec "env-1"
                                     {:title "PR" :body "" :base-branch "main"})]
      (is (not (:success? result)))
      (is (nil? (:pr-number result)))
      (is (clojure.string/includes? (:error result) "no pull requests found")
          "error surfaces the gh pr view resolution failure, not the create error"))))

;; ============================================================================
;; write-and-stage-files! tests
;; ============================================================================
(deftest ^{:stratum 2} write-and-stage-files-success-test
  (testing "write-and-stage-files! processes all code artifacts"
    (let [[exec cmds] (create-mock-executor)
          code-artifacts [{:code/files [{:action :create :path "src/a.clj" :content "(ns a)"}
                                        {:action :modify :path "src/b.clj" :content "(ns b)"}
                                        {:action :delete :path "src/old.clj"}]}]
          result (sandbox/write-and-stage-files! exec "env-1" code-artifacts)]
      (is (:success? result))
      (is (= 1 (get-in result [:metrics :files-written])))
      (is (= 1 (get-in result [:metrics :files-modified])))
      (is (= 1 (get-in result [:metrics :files-deleted])))
      (is (= 3 (get-in result [:metrics :total-operations])))
      ;; Should have: write, write, delete, stage = 4 commands
      (is (= 4 (count @cmds)))
      ;; Last command should be path-specific git add
      (is (= "git add 'src/a.clj' 'src/b.clj' 'src/old.clj'" (last @cmds))))))

(deftest ^{:stratum 2} write-and-stage-files-failure-test
  (testing "write-and-stage-files! reports errors from failed operations"
    (let [[exec _cmds] (create-mock-executor
                        :default-response {:exit-code 1 :stdout "" :stderr "permission denied"})
          code-artifacts [{:code/files [{:action :create :path "src/a.clj" :content "(ns a)"}]}]
          result (sandbox/write-and-stage-files! exec "env-1" code-artifacts)]
      (is (not (:success? result)))
      (is (seq (:errors result))))))

;; ============================================================================
;; push-branch! HTTPS fallback tests
;; ============================================================================
(deftest ^{:stratum 2} push-branch-success-test
  (testing "push-branch! succeeds on first try without fallback"
    (let [[exec cmds] (create-mock-executor
                       :responses {"git push" {:exit-code 0 :stdout "" :stderr ""}})]
      (sandbox/push-branch! exec "env-1" "feat/test" {:env {"GH_TOKEN" "tok123"}})
      (is (= 1 (count @cmds)))
      (is (clojure.string/includes? (first @cmds) "git push")))))

(deftest ^{:stratum 2} push-branch-no-token-no-fallback-test
  (testing "push-branch! returns failure without fallback when no GH_TOKEN"
    (let [[exec _cmds] (create-mock-executor
                        :default-response {:exit-code 1 :stdout "" :stderr "signing failed"})
          result (sandbox/push-branch! exec "env-1" "feat/test")]
      (is (= {:success? false
              :error "signing failed"
              :output ""}
             result)))))

(deftest ^{:stratum 2} write-file-rejects-path-traversal-test
  (testing "write-file! returns failure on path containing .. segment"
    (let [[exec _cmds] (create-mock-executor)]
      (assert-rejected-path
       (sandbox/write-file! exec "env-1" "../etc/passwd" "evil")
       :path-traversal
       #"Path traversal rejected"))))

(deftest ^{:stratum 2} write-file-rejects-embedded-traversal-test
  (testing "write-file! returns failure on path with embedded .. segment"
    (let [[exec _cmds] (create-mock-executor)]
      (assert-rejected-path
       (sandbox/write-file! exec "env-1" "src/../../etc/passwd" "evil")
       :path-traversal
       #"Path traversal rejected"))))

(deftest ^{:stratum 2} write-file-rejects-single-quote-injection-test
  (testing "write-file! returns failure on path containing single-quote (shell injection)"
    (let [[exec _cmds] (create-mock-executor)]
      (assert-rejected-path
       (sandbox/write-file! exec "env-1" "src/a'.clj" "evil")
       :shell-injection
       #"Shell injection rejected"))))

(deftest ^{:stratum 2} write-file-rejects-dollar-injection-test
  (testing "write-file! returns failure on path containing $ (shell injection)"
    (let [[exec _cmds] (create-mock-executor)]
      (assert-rejected-path
       (sandbox/write-file! exec "env-1" "src/$HOME/x.clj" "evil")
       :shell-injection
       #"Shell injection rejected"))))

(deftest ^{:stratum 2} write-file-rejects-semicolon-injection-test
  (testing "write-file! returns failure on path containing ; (shell injection)"
    (let [[exec _cmds] (create-mock-executor)]
      (assert-rejected-path
       (sandbox/write-file! exec "env-1" "src/a;rm -rf /;b.clj" "evil")
       :shell-injection
       #"Shell injection rejected"))))

(deftest ^{:stratum 2} delete-file-rejects-path-traversal-test
  (testing "delete-file! returns failure on path containing .. segment"
    (let [[exec _cmds] (create-mock-executor)]
      (assert-rejected-path
       (sandbox/delete-file! exec "env-1" "../etc/shadow")
       :path-traversal
       #"Path traversal rejected"))))

(deftest ^{:stratum 2} delete-file-rejects-single-quote-injection-test
  (testing "delete-file! returns failure on path containing single-quote (shell injection)"
    (let [[exec _cmds] (create-mock-executor)]
      (assert-rejected-path
       (sandbox/delete-file! exec "env-1" "src/a' || rm -rf /;b.clj")
       :shell-injection
       #"Shell injection rejected"))))

(deftest ^{:stratum 2} write-file-accepts-normal-paths-test
  (testing "write-file! accepts well-formed relative source paths"
    (let [[exec _cmds] (create-mock-executor)]
      (is (:success? (sandbox/write-file! exec "env-1" "src/foo/bar.clj" "(ns foo.bar)"))))))

(deftest ^{:stratum 2} write-file-accepts-deep-paths-test
  (testing "write-file! accepts deep nested paths without traversal"
    (let [[exec _cmds] (create-mock-executor)]
      (is (:success? (sandbox/write-file! exec "env-1"
                                          "components/my-comp/src/ai/company/my_comp/core.clj"
                                          "(ns ai.company.my-comp.core)"))))))

(deftest ^{:stratum 2} write-file-rejects-absolute-path-test
  (testing "write-file! returns failure on absolute path (cannot escape container workspace)"
    (let [[exec _cmds] (create-mock-executor)]
      (assert-rejected-path
       (sandbox/write-file! exec "env-1" "/etc/passwd" "evil")
       :path-traversal
       #"Path traversal rejected"))))
