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
(ns ai.miniforge.release-executor.git-test
  "Tests for the host-mode (no-executor) git/gh backend used when a local
   `bb dogfood` run has no DAG executor. Covers branch-name safety, the
   real-git stage/commit/branch/diff round-trip, GH_TOKEN injection, and the
   core step-validate-inputs host-mode dispatch."
  (:require
   [babashka.fs :as fs]
   [babashka.process :as process]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing use-fixtures]]
   [ai.miniforge.release-executor.core :as core]
   [ai.miniforge.release-executor.git :as git]
   [ai.miniforge.release-executor.origin-read :as origin-read]
   [ai.miniforge.release-executor.pr-lookup :as pr-lookup]
   [ai.miniforge.release-executor.push-auth :as push-auth]
   [ai.miniforge.release-executor.shell :as shell]))

;------------------------------------------------------------------------------ Layer 0

;;------------------------------------------------------------------- helpers
(defn- ^{:stratum 0} sh! [dir & args]
  (apply process/shell
         {:dir (str dir) :out :string :err :string :continue true}
         args))

(def ^{:stratum 0} ^:private no-origin
  "git's reply to `git remote get-url` in a checkout with no origin."
  {:exit 2 :out "" :err "error: No such remote 'origin'"})

(defn- ^{:stratum 0} git-out
  "git's reply when a command succeeds and prints `out`."
  [out]
  {:exit 0 :out out :err ""})

(def ^{:stratum 0} ^:private look-up?
  "True for the argv of a git call that reads which head a PR has."
  #{pr-lookup/branch-argv pr-lookup/push-url-argv})

(defn- ^{:stratum 0} gh-head-args
  "The last two arguments of the first gh call in a `create-pr-against`
   result, where create-pr! puts `--head <head>`."
  [[_result gh-argvs]]
  (take-last 2 (first gh-argvs)))

;;------------------------------------------------------ branch-name safety
(deftest ^{:stratum 0} validate-safe-branch-name-test
  (testing "git-legal names are accepted (nil result)"
    (is (nil? (git/validate-safe-branch-name "main")))
    (is (nil? (git/validate-safe-branch-name "release/task-99c14ec5")))
    (is (nil? (git/validate-safe-branch-name "feature_1.2.3"))))
  (testing "blank / option-flag / metacharacter names are rejected"
    (doseq [bad ["" "-rf" "--force" "a b" "a;rm -rf /" "$(whoami)" "a`b`"]]
      (let [r (git/validate-safe-branch-name bad)]
        (is (and (map? r) (not (:success? r)))
            (str "expected failure for branch name: " (pr-str bad)))))))

(deftest ^{:stratum 0} force-push-injects-token-test
  (testing "given an origin on github.com → force-push! passes GH_TOKEN via :extra-env"
    (let [seen (atom nil)]
      (with-redefs [shell/parent-env (constantly {})
                    shell/run-bounded (origin-read/answering "git@github.com:o/r.git"
                                                             (fn [args opts] (apply process/shell opts args)))
                    process/shell (fn [opts & args]
                                    (reset! seen opts)
                                    (if (= "remote.origin.pushurl" (last args))
                                      {:exit 1 :out "" :err ""}
                                      {:exit 0 :out "git@github.com:o/r.git\n" :err ""}))]
        (git/force-push! "/tmp/wt" "b" "push-tok"))
      (is (= "push-tok" (get-in @seen [:extra-env "GH_TOKEN"]))))))

(deftest ^{:stratum 0} check-gh-auth-timeout-test
  (testing "a timed-out `gh auth status` keeps :timed-out? and the :timeout anomaly
            instead of reading as an ordinary auth failure"
    (let [anom {:anomaly/type :timeout :anomaly/message "gh auth status timed out"}]
      (with-redefs [fs/which          (fn [& _] "/usr/bin/gh")
                    shell/run-bounded (fn [_args _opts]
                                        {:exit 124 :out "" :err "gh auth status timed out"
                                         :timed-out? true :anomaly anom})]
        (let [r (git/check-gh-auth! "tok")]
          (is (false? (:authenticated? r)))
          (is (true? (:timed-out? r)))
          (is (= anom (:anomaly r)))
          (is (= "gh auth status timed out" (:error r))
              "a deadline is not reported as missing auth")))))
  (testing "an interrupted `gh auth status` keeps :interrupted? and its own message, not missing auth"
    (with-redefs [fs/which          (fn [& _] "/usr/bin/gh")
                  shell/run-bounded (fn [& _]
                                      (.interrupt (Thread/currentThread))
                                      {:exit shell/interrupted-exit-code :out "" :err "gh auth status was interrupted"
                                       :interrupted? true})]
      (let [r (git/check-gh-auth! "tok")]
        (Thread/interrupted)
        (is (true? (:interrupted? r)))
        (is (= "gh auth status was interrupted" (:error r)))))))

(deftest ^{:stratum 0} check-gh-auth-finds-gh-without-which-test
  (testing "gh is located with fs/which; no `which` process is run (Windows has none)"
    (with-redefs [fs/which          (fn [cmd & _] (when (= "gh" cmd) "C:\\Program Files\\GitHub CLI\\gh.exe"))
                  process/shell     (fn [& args]
                                      (throw (java.io.IOException.
                                              (str "Cannot run program " (pr-str (last args))))))
                  shell/run-bounded (fn [_args _opts]
                                      {:exit 0 :out "Logged in to github.com account me (X)" :err ""})]
      (let [r (git/check-gh-auth! "tok")]
        (is (true? (:available? r)))
        (is (true? (:authenticated? r))))))
  (testing "gh that fs/which cannot find is reported missing without an auth call"
    (let [auth-called (atom false)]
      (with-redefs [fs/which          (fn [& _] nil)
                    shell/run-bounded (fn [_args _opts] (reset! auth-called true) {:exit 0 :out "" :err ""})]
        (let [r (git/check-gh-auth! "tok")]
          (is (false? (:available? r)))
          (is (false? @auth-called)))))))

(deftest ^{:stratum 0} commit-changes-rev-parse-failure-test
  (testing "commit-changes! surfaces a rev-parse failure instead of reporting a
            phantom success with a missing sha"
    (with-redefs [process/shell (fn [_opts & args]
                                  (if (= ["git" "rev-parse" "HEAD"] (vec args))
                                    {:exit 1 :out "" :err "fatal: bad revision 'HEAD'"}
                                    {:exit 0 :out "1 file changed" :err ""}))]
      (let [result (git/commit-changes! "/tmp/wt" "feat: add feature")]
        (is (not (:success? result)))
        (is (nil? (:commit-sha result)))
        (is (str/includes? (:error result) "bad revision"))))))

(deftest ^{:stratum 0} exec-bang-exception-includes-output-test
  (testing "exec! includes :output even when process/shell throws"
    (with-redefs [process/shell (fn [& _] (throw (Exception. "spawn failed")))]
      (let [result (git/exec! "/tmp/wt" ["git" "status"])]
        (is (not (:success? result)))
        (is (contains? result :output)
            "an exception path must still carry an :output key, matching the docstring's contract")
        (is (= "" (:output result)))
        (is (str/includes? (:error result) "spawn failed"))))))

;;-------------------------------------------- path traversal + base safety
(deftest ^{:stratum 0} write-file-path-traversal-test
  (let [dir (fs/create-temp-dir {:prefix "git-host-mode-wf-"})]
    (try
      (testing "write-file! writes a normal relative path"
        (is (:success? (git/write-file! dir "docs/pull-requests/p.md" "hi\n")))
        (is (= "hi\n" (slurp (str (fs/path dir "docs/pull-requests/p.md"))))))
      (testing "write-file! rejects a ../ escape and writes nothing outside root"
        (let [r (git/write-file! dir "../escape.md" "nope")]
          (is (not (:success? r)))
          (is (not (fs/exists? (fs/path (fs/parent dir) "escape.md"))))))
      (finally (fs/delete-tree dir)))))

;;-------------------------------------------- push SSH→HTTPS token fallback
(deftest ^{:stratum 0} test-a-failed-push-with-a-token-retries-once-over-https
  (doseq [[label push!] [["push-branch!" #(git/push-branch! "/tmp/wt" "b" "tok")]
                         ["force-push!" #(git/force-push! "/tmp/wt" "b" "tok")]]]
    (testing (str label ": given a failed push with a token → one retry over HTTPS,
                  with the token, and GH_REPO cleared, only in the retry's environment")
      (let [pushes (atom [])
            shells (atom [])
            read   (fn [args]
                     (swap! shells conj (vec args))
                     (if (= "remote.origin.pushurl" (last args))
                       {:exit 1 :out "" :err ""}
                       {:exit 0 :out "git@github.com:o/r.git\n" :err ""}))
            r      (with-redefs [shell/parent-env (constantly {})
                                 shell/run-bounded
                                 (origin-read/answering
                                  "git@github.com:o/r.git"
                                  (fn [args opts]
                                    (if (some #{"push"} args)
                                      (do (swap! pushes conj {:args args :opts opts})
                                          (if (= 1 (count @pushes))
                                            {:exit 1 :out "" :err "ssh: permission denied (publickey)"}
                                            {:exit 0 :out "pushed" :err ""}))
                                      (read args))))
                                 process/shell (fn [_opts & args] (read args))]
                     (push!))
            [first-push retry] @pushes
            env    (get-in retry [:opts :extra-env])
            h      "https://github.com/o/r.git"]
        (is (:success? r))
        (is (= 2 (count @pushes)))
        (is (nil? (get-in first-push [:opts :extra-env "GIT_CONFIG_COUNT"])))
        (is (= "tok" (get-in first-push [:opts :extra-env "GH_TOKEN"]))
            "origin passed the check, so the first push carries the token")
        (is (= "tok" (get env "GH_TOKEN")))
        (is (= "" (get env "GH_REPO")))
        (is (= {"GIT_CONFIG_COUNT"   "3"
                "GIT_CONFIG_KEY_0"   (str "http." h ".extraHeader")
                "GIT_CONFIG_VALUE_0" ""
                "GIT_CONFIG_KEY_1"   (str "http." h ".extraHeader")
                "GIT_CONFIG_VALUE_1" (str "Authorization: Basic "
                                          (.encodeToString (java.util.Base64/getEncoder)
                                                           (.getBytes "x-access-token:tok" "UTF-8")))
                "GIT_CONFIG_KEY_2"   (str "url." h ".pushInsteadOf")
                "GIT_CONFIG_VALUE_2" "git@github.com:o/r.git"}
               (dissoc env "GH_TOKEN" "GH_REPO")))
        (is (not-any? #(some #{"set-url"} %) @shells) "origin is read, never rewritten")
        (is (every? #(some #{"origin"} (:args %)) @pushes)
            "both pushes name origin, so pushRemote/pushDefault cannot redirect them")
        (is (every? #(some #{"refs/heads/b:refs/heads/b"} (:args %)) @pushes)
            "both pushes use the full refspec")
        (is (every? #(some #{"--recurse-submodules=no"} (:args %)) @pushes)
            "both pushes leave submodules alone")
        (is (not-any? #(str/includes? (str/join " " (:args %)) "tok") @pushes)
            "the token is never in argv")))))

(deftest ^{:stratum 0} https-url-locale-independent-test
  (testing "host lowercasing ignores the default locale (tr-TR folds I to dotless ı)"
    (let [default (java.util.Locale/getDefault)]
      (try
        (java.util.Locale/setDefault (java.util.Locale/forLanguageTag "tr-TR"))
        (is (= ["github.com" "https://github.com/o/r.git"]
               (push-auth/https-url "git@GITHUB.COM:o/r.git")))
        (finally (java.util.Locale/setDefault default))))))

(deftest ^{:stratum 0} push-https-fallback-origin-kinds-test
  (let [retry-env (fn [origin token]
                    (let [pushes (atom [])]
                      (with-redefs [shell/parent-env (constantly {})
                                    shell/run-bounded (origin-read/answering
                                                       origin
                                                       (fn [args opts]
                                                         (cond
                                                           (some #{"push"} args)
                                                           (do (swap! pushes conj opts)
                                                               {:exit 1 :out "" :err "denied"})
                                                           (= "remote.origin.pushurl" (last args))
                                                           {:exit 1 :out "" :err ""}
                                                           :else {:exit 0 :out origin :err ""})))]
                        (git/push-branch! "/tmp/wt" "b" token))
                      {:pushes (count @pushes)
                       :env    (get-in (second @pushes) [:extra-env])}))]
    (testing "an HTTPS origin gets the header at its full URL"
      (let [{:keys [pushes env]} (retry-env "https://github.com/o/r.git" "tok")]
        (is (= 2 pushes))
        (is (= "http.https://github.com/o/r.git.extraHeader" (get env "GIT_CONFIG_KEY_1")))))
    (testing "an origin with no HTTPS form (a local path) is not retried"
      (is (= 1 (:pushes (retry-env "/srv/git/r.git" "tok")))))
    (testing "no token, no retry"
      (is (= 1 (:pushes (retry-env "git@github.com:o/r.git" nil))))))
  (testing "git config already in the environment: no retry, reason given"
    (let [pushes (atom 0)
          r      (with-redefs [shell/parent-env (constantly {"GIT_CONFIG_COUNT" "1"})
                               shell/run-bounded (origin-read/answering
                                                  "git@github.com:o/r.git"
                                                  (fn [args _opts]
                                                    (if (some #{"push"} args)
                                                      (do (swap! pushes inc)
                                                          {:exit 1 :out "" :err "denied"})
                                                      {:exit 0 :out "git@github.com:o/r.git" :err ""})))]
                   (git/push-branch! "/tmp/wt" "b" "tok"))]
      (is (= 1 @pushes))
      (is (= :push/token-retry-env-config (:token-retry-skipped r))))))

;;------------------------------------------- core host-mode dispatch
(deftest ^{:stratum 0} step-validate-inputs-host-mode-test
  (testing "no executor + no environment-id + worktree present → :host-mode? true"
    (let [r (core/step-validate-inputs {:worktree-path "/tmp/wt" :create-pr? true})]
      (is (:host-mode? r))
      (is (not (core/failed? r)))))
  (testing "sandbox inputs (executor + env-id) do not set :host-mode?"
    (let [r (core/step-validate-inputs {:worktree-path "/tmp/wt"
                                        :executor :some-executor
                                        :environment-id "env-1"
                                        :create-pr? true})]
      (is (not (:host-mode? r)))
      (is (not (core/failed? r)))))
  (testing ":create-pr? true with neither executor nor worktree still fails"
    (is (core/failed? (core/step-validate-inputs {:create-pr? true}))))
  (testing "a blank :worktree-path is not host-mode (babashka :dir \"\" = cwd)"
    (let [r (core/step-validate-inputs {:worktree-path "  " :create-pr? true})]
      (is (not (:host-mode? r)))
      (is (core/failed? r))))
  ;; A java.nio.file.Path — what babashka.fs returns — used to reach
  ;; clojure.string/blank? and throw ClassCastException on the CharSequence
  ;; cast, so validation crashed instead of failing. :worktree-path is
  ;; contractually a String (workspace/core.clj accepts only string?), so a
  ;; Path is rejected the same way a missing one is.
  (testing "a non-string :worktree-path fails validation rather than throwing"
    (let [r (core/step-validate-inputs
             {:worktree-path (java.nio.file.Path/of "/tmp/wt" (into-array String []))
              :create-pr? true})]
      (is (not (:host-mode? r)))
      (is (core/failed? r))
      (is (= :missing-worktree-path (:type (:failure r)))
          "reports the typed missing-worktree-path failure"))))

(defn- ^{:stratum 0} isolate-git
  "Fixture: run every git child of a test — process/shell calls and
   shell/run-bounded children — from the test JVM's environment with all
   GIT_* variables removed (hook leaks such as GIT_DIR, GIT_CONFIG_*,
   GIT_SSH_COMMAND, tracing) and global/system git config ignored, so the
   real-git tests behave the same on any machine. Tests that need a
   variable set it through shell/parent-env."
  [f]
  (let [env    (-> (into {} (remove #(str/starts-with? (key %) "GIT_")) (System/getenv))
                   (assoc "GIT_CONFIG_GLOBAL" "/dev/null" "GIT_CONFIG_NOSYSTEM" "1"))
        shell* process/shell]
    (with-redefs [shell/parent-env (constantly env)
                  process/shell    (fn [opts & args]
                                     (apply shell*
                                            (-> opts
                                                (dissoc :extra-env)
                                                (assoc :env (merge env (:extra-env opts))))
                                            args))]
      (f))))

(deftest ^{:stratum 0} full-commit-ids-are-sha-1-or-sha-256-test
  (is (re-matches git/full-commit-id (apply str (repeat 40 "a"))))
  (is (re-matches git/full-commit-id (apply str (repeat 64 "a"))))
  (is (not (re-matches git/full-commit-id (apply str (repeat 12 "a"))))))

(deftest ^{:stratum 0} push-commit-needs-an-object-directory-test
  (testing "a push of a commit with no object directory to read from is refused before git runs"
    (let [calls (atom 0)]
      (with-redefs [shell/run-bounded (fn [& _] (swap! calls inc) {:exit 0 :out "" :err ""})]
        (doseq [store [nil {:objects (str (fs/path (fs/temp-dir) (str "absent-" (random-uuid))))}]]
          (let [refused (git/push-commit! "/tmp/wt" (apply str (repeat 40 "a")) "fix/x" nil nil store (apply str (repeat 40 "b")))]
            (is (not (:success? refused)))
            (is (str/includes? (str (:error refused)) "is not a directory"))))
        (is (zero? @calls))))))

(deftest ^{:stratum 0} a-caller-without-a-catch-keeps-an-interrupt-test
  (testing "find-pr! on an interrupted thread starts no gh, fails with :interrupted? and gh's not-started message, and leaves the flag set"
    (.interrupt (Thread/currentThread))
    (let [[r flag?] (try [(git/find-pr! "/nonexistent" "feat/x" "main" nil nil) (Thread/interrupted)]
                         (finally (Thread/interrupted)))]
      (is flag?)
      (is (not (:success? r)))
      (is (:interrupted? r))
      (is (str/includes? (str (:error r)) "was not started")))))

(defn- ^{:stratum 0} recording-shell
  "A process/shell stand-in that records each call's argv in `started`
   and exits 0 with `out`."
  [started out]
  (fn [_opts & args]
    (swap! started conj (vec args))
    {:exit 0 :out out :err ""}))

(def ^:private ^{:stratum 0} guarded-calls
  "Each local git call here that runs process/shell: the function, args
   that reach the call, how many process/shell calls run before the
   interrupt, and what it returns when stopped (a failure, or nil for the
   calls whose failure is nil)."
  [[git/exec!                 ["/tmp/wt" ["git" "rev-parse" "HEAD"]] 0 :failure]
   [git/stage-files!          ["/tmp/wt" :all]                       0 :failure]
   [git/commit-changes!       ["/tmp/wt" "m"]                        0 :failure]
   [git/commit-changes!       ["/tmp/wt" "m"]                        1 :failure]
   [#'git/reuse-branch!       [{:dir "/tmp/wt"} "mf/x" "main" "e"]   0 :failure]
   [#'git/reuse-branch!       [{:dir "/tmp/wt"} "mf/x" "main" "e"]   1 :failure]
   [#'git/reuse-branch!       [{:dir "/tmp/wt"} "mf/x" "main" "e"]   2 :failure]
   [git/create-branch!        ["/tmp/wt" "mf/x"]                     0 :failure]
   [git/diff-stats            ["/tmp/wt"]                            0 nil]
   [git/count-test-defs       ["/tmp/wt"]                            0 nil]
   [git/commits-ahead-of-base ["/tmp/wt" "main"]                     0 nil]
   [git/diff-stats-range      ["/tmp/wt" "main"]                     0 nil]
   [git/count-test-defs-range ["/tmp/wt" "main"]                     0 nil]])

(defn- ^{:stratum 0} shell-interrupting-after
  "A process/shell stand-in that counts its calls in `started` and
   interrupts the thread once `before` of them have run."
  [started before]
  (fn [& _]
    (when (= before (swap! started inc)) (.interrupt (Thread/currentThread)))
    {:exit 0 :out "" :err ""}))

(deftest ^{:stratum 0} remote-branch-sha-stops-at-a-stopped-get-url-test
  (testing "given the check's first read stopped at its deadline → it is the lookup's result, and nothing else runs"
    (let [calls (atom [])]
      (with-redefs [shell/run-bounded (fn [args opts]
                                        (swap! calls conj [(vec args) (:timeout-ms opts)])
                                        {:exit shell/timeout-exit-code :out "" :err "timed out" :timed-out? true})]
        (let [r (git/remote-branch-sha! "/tmp/wt" "fix/x" nil)]
          (is (:timed-out? r))
          (is (= [[push-auth/origin-target-argv git/config-list-timeout-ms]] @calls))))))
  (testing "given the check allows and the get-url of origin stopped at its deadline → it is the result, and the ls-remote
            does not run"
    (let [calls (atom [])]
      (with-redefs [shell/run-bounded (origin-read/answering "git@github.com:o/r.git"
                                                             (fn [args _]
                                                               (swap! calls conj (vec args))
                                                               (if (= push-auth/push-url-argv (vec args))
                                                                 {:exit 0 :out "git@github.com:o/r.git\n" :err ""}
                                                                 {:exit shell/timeout-exit-code :out "" :err "timed out"
                                                                  :timed-out? true})))]
        (let [r (git/remote-branch-sha! "/tmp/wt" "fix/x" nil)]
          (is (:timed-out? r))
          (is (= [push-auth/push-url-argv ["git" "remote" "get-url" "origin"]] @calls)))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} create-pr-against
  "git/create-pr! with each local git call answered from `git-replies`
   (argv → reply; any other prints nothing) and gh stubbed to print a PR
   URL. Returns [result gh-argvs]."
  [git-replies]
  (let [gh-argvs (atom [])]
    (with-redefs [shell/run-bounded (fn [args _opts]
                                      (if (= "git" (first args))
                                        (get git-replies (vec args) (git-out ""))
                                        (do (swap! gh-argvs conj args)
                                            (git-out "https://github.com/o/r/pull/7"))))]
      [(git/create-pr! "/tmp/wt" {:title "t" :body "b" :base-branch "main"} "tok")
       @gh-argvs])))

;;-------------------------------------------- GH_TOKEN injection (parity)
(deftest ^{:stratum 1} gh-token-injection-test
  (testing "create-pr! injects GH_TOKEN via :extra-env when a token is present"
    (let [seen (atom nil)]
      (with-redefs [shell/run-bounded (fn [args opts]
                                        (if (look-up? args)
                                          (git-out "") ; no branch: gh runs without --head
                                          (do (reset! seen opts)
                                              (git-out "https://github.com/o/r/pull/7"))))]
        (git/create-pr! "/tmp/wt" {:title "t" :body "b" :base-branch "main"} "sekret"))
      (is (= "sekret" (get-in @seen [:extra-env "GH_TOKEN"])))))
  (testing "given no token → create-pr! runs gh with GH_REPO cleared and no GH_TOKEN, inheriting
            the rest of the ambient env"
    (let [seen (atom :unset)]
      (with-redefs [shell/run-bounded (fn [args opts]
                                        (if (look-up? args)
                                          (git-out "") ; no branch: gh runs without --head
                                          (do (reset! seen opts)
                                              (git-out "https://github.com/o/r/pull/7"))))]
        (git/create-pr! "/tmp/wt" {:title "t" :body "b" :base-branch "main"} nil))
      (is (= {"GH_REPO" ""} (:extra-env @seen)))
      (is (not (:no-trace? @seen)))))
  (testing "create-pr! rejects an unsafe base branch without shelling out"
    (let [called (atom false)]
      (with-redefs [shell/run-bounded (fn [args opts] (apply process/shell opts args))
                    process/shell (fn [& _] (reset! called true) {:exit 0 :out "" :err ""})]
        (let [r (git/create-pr! "/tmp/wt" {:title "t" :body "b" :base-branch "-x"} "tok")]
          (is (not (:success? r)))
          (is (false? @called) "no gh process is spawned for an unsafe base")))))
  (testing "check-gh-auth! injects GH_TOKEN on the auth-status call"
    (let [calls (atom [])]
      (with-redefs [fs/which (fn [& _] "/usr/bin/gh")
                    shell/run-bounded (fn [args opts] (apply process/shell opts args))
                    process/shell (fn [opts & args]
                                    (swap! calls conj {:opts opts :args (vec args)})
                                    {:exit 0 :out "Logged in to github.com account me (X)" :err ""})]
        (git/check-gh-auth! "tok-123"))
      (let [auth (first (filter #(= "gh" (first (:args %))) @calls))]
        (is (= "tok-123" (get-in auth [:opts :extra-env "GH_TOKEN"])))))))

(deftest ^{:stratum 1} interrupted-host-calls-are-unknown-outcomes-test
  (testing "an interrupt during a host push or PR create may have taken effect:
            the result says so, no HTTPS retry follows, and the flag is kept"
    (let [calls (atom [])]
      (with-redefs [shell/run-bounded (origin-read/answering
                                       "git@github.com:o/r.git"
                                       (fn [args _opts]
                                         (if (or (some #{"push"} args) (= ["gh" "pr" "create"] (take 3 args)))
                                           ;; run-bounded's interrupt data, the flag set
                                           (do (swap! calls conj args)
                                               (.interrupt (Thread/currentThread))
                                               {:exit shell/interrupted-exit-code :out "" :err "cancelled" :interrupted? true})
                                           ;; The head lookups and the config reads before a push answer.
                                           (git-out ""))))]
        (let [pushed (git/push-branch! "/tmp/wt" "feat/x" "token")
              push-flag (Thread/interrupted)
              forced (git/force-push! "/tmp/wt" "feat/x" "token")
              force-flag (Thread/interrupted)
              created (git/create-pr! "/tmp/wt" {:title "t" :body "b" :base-branch "main"} "token")
              create-flag (Thread/interrupted)]
          (is (:interrupted? pushed))
          (is (:interrupted? forced))
          (is (= [2 1] [(count (filter #(some #{"push"} %) @calls))
                        (count (filter #(some #{"create"} %) @calls))])
              "one push, one force push, one create: no retry over HTTPS")
          (is push-flag)
          (is force-flag)
          (is (:interrupted? created))
          (is create-flag)))))
  (testing "an interrupt during create-pr!'s git lookup stops it before gh
            starts, and the flag is kept"
    (let [gh-calls (atom 0)]
      (with-redefs [shell/run-bounded (fn [args _opts]
                                        (if (look-up? args)
                                          (do (.interrupt (Thread/currentThread))
                                              {:exit shell/interrupted-exit-code :out "" :err "cancelled" :interrupted? true})
                                          (do (swap! gh-calls inc) (git-out ""))))]
        (let [created (git/create-pr! "/tmp/wt" {:title "t" :body "b" :base-branch "main"} "token")
              flag    (Thread/interrupted)]
          (is (:interrupted? created))
          (is (zero? @gh-calls) "gh never starts")
          (is flag)))))
  (testing "another exception with no message gives the push an error text too"
    (with-redefs [shell/run-bounded (fn [& _] (throw (RuntimeException.)))]
      (let [pushed (git/push-branch! "/tmp/wt" "feat/x" nil)]
        (is (not (:success? pushed)))
        (is (not (str/blank? (:error pushed))))))))

;;------------------------------------------------------ PR head by name
(deftest ^{:stratum 1} create-pr-from-a-named-branch-test
  (testing "given a head branch that has a PR, and another branch checked out → that PR is the one reused, whatever other forks have"
    (let [ours   "https://github.com/o/r/pull/7\to\tr\tfalse\n"
          forked "https://github.com/o/r/pull/8\tforker\tr\ttrue\n"
          create (fn [listed]
                   (let [argvs (atom [])]
                     (with-redefs [shell/run-bounded (fn [argv _opts]
                                                       (when-not (look-up? argv) (swap! argvs conj argv))
                                                       (cond
                                                         (= pr-lookup/push-url-argv argv) (git-out "git@github.com:o/r.git")
                                                         (look-up? argv)                  (git-out "other")
                                                         (some #{"create"} argv)          {:exit 1 :out "" :err "a pull request already exists"}
                                                         :else                            (git-out listed)))]
                       [(git/create-pr! "/tmp/wt" {:title "t" :base-branch "release" :head-branch "named"} "tok") @argvs])))
          [reused [created looked-up]] (create (str forked ours))
          [missed]                     (create forked)]
      (is (= 7 (:pr-number reused)))
      (is (= "o:named" (last created)))
      (is (= ["--head" "named" "--base" "release" "--limit" (str Integer/MAX_VALUE)] (subvec looked-up 3 9))
          "gh filters no owner, so a limit could leave out this branch's PR")
      (is (false? (:success? missed)))
      (is (str/ends-with? (:error missed) "via gh pr list: it shows none open from o:named into release")
          "the error names the command that ran, and no other fork's PR"))))

(deftest ^{:stratum 1} create-pr-refuses-a-blank-head-branch-test
  (testing "given a head branch with a blank name → an error, and gh does not run: it would take the branch checked out"
    (doseq [blank ["" " \n"]]
      (let [ran? (atom false)]
        (with-redefs [shell/run-bounded (fn [argv _opts]
                                          (if (look-up? argv)
                                            (git-out "other")
                                            (do (reset! ran? true) (git-out "https://github.com/o/r/pull/7"))))]
          (is (false? (:success? (git/create-pr! "/tmp/wt" {:title "t" :head-branch blank} "tok"))) (pr-str blank))
          (is (false? @ran?)))))))

(deftest ^{:stratum 1} create-branch-stops-at-an-interrupted-fetch-test
  (testing "an interrupted fetch fails create-branch! with :interrupted? and the flag set; no checkout starts"
    (let [started (atom [])]
      (with-redefs [process/shell     (recording-shell started "refs/remotes/origin/main\n")
                    shell/run-bounded (fn [& _]
                                        (.interrupt (Thread/currentThread))
                                        {:exit shell/interrupted-exit-code :out "" :err "git fetch origin was interrupted"
                                         :interrupted? true})]
        (let [[r flag?] (try [(git/create-branch! "/tmp/wt" "mf/task") (Thread/interrupted)]
                             (finally (Thread/interrupted)))]
          (is (false? (:success? r)))
          (is (true? (:interrupted? r)))
          (is (= "git fetch origin was interrupted" (:error r)) "the failure names the fetch")
          (is (true? flag?))
          (is (= [["git" "symbolic-ref" "refs/remotes/origin/HEAD"]] @started) "no checkout was started")))))
  (testing "an interrupt after the fetch returns starts no checkout either, and the failure carries :interrupted?"
    (let [started (atom [])]
      (with-redefs [process/shell     (recording-shell started "refs/remotes/origin/main\n")
                    shell/run-bounded (fn [& _] (.interrupt (Thread/currentThread)) {:exit 0 :out "" :err ""})]
        (let [[r flag?] (try [(git/create-branch! "/tmp/wt" "mf/task") (Thread/interrupted)]
                             (finally (Thread/interrupted)))]
          (is (true? (:interrupted? r)))
          (is (true? flag?))
          (is (= [["git" "symbolic-ref" "refs/remotes/origin/HEAD"]] @started)))))))

(deftest ^{:stratum 1} local-git-calls-on-an-interrupted-thread-start-nothing-test
  (testing "after an interrupt no local git call starts git; each fails with :interrupted? (or returns nil) and the flag stays set"
    (doseq [[f args before stopped] guarded-calls]
      (let [label   (str f " after " before " call(s)")
            started (atom 0)]
        (with-redefs [process/shell (shell-interrupting-after started before)]
          (when (zero? before) (.interrupt (Thread/currentThread)))
          (let [[r flag?] (try [(apply f args) (Thread/interrupted)] (finally (Thread/interrupted)))]
            (is (= before @started) label)
            (is (true? flag?) label)
            (if stopped
              (is (and (false? (:success? r)) (true? (:interrupted? r))) label)
              (is (nil? r) label))))))))

(defn- ^{:stratum 1} init-repo!
  "Initialise a throwaway git repo with one seed commit. No `origin` remote
   is added, so origin-relative host-mode calls (create-branch!'s best-effort
   fetch) degrade gracefully — which is itself part of what these tests cover."
  [dir]
  (sh! dir "git" "init" "-q")
  (sh! dir "git" "config" "user.email" "test@example.com")
  (sh! dir "git" "config" "user.name" "Test")
  (sh! dir "git" "config" "commit.gpgsign" "false")
  (spit (str (fs/path dir "README.md")) "seed\n")
  (sh! dir "git" "add" ".")
  (sh! dir "git" "commit" "-q" "-m" "seed"))

(deftest ^{:stratum 1} find-pr-takes-only-the-push-repositorys-pr-test
  (let [listed (str "9\thttps://github.com/o/r/pull/9\tOPEN\tb\tforker\tr\ttrue\n"
                    "8\thttps://github.com/o/r/pull/8\tOPEN\tc\to\tr-release\ttrue\n"
                    "7\thttps://github.com/o/r/pull/7\tOPEN\ta\to\tr\tfalse\n")
        find!  (fn [url-reply]
                 (let [calls (atom [])]
                   (with-redefs [shell/run-bounded (fn [argv opts]
                                                     (swap! calls conj [argv (:timeout-ms opts)])
                                                     (if (= "gh" (first argv)) (git-out listed) url-reply))]
                     [(git/find-pr! "/tmp/wt" "mf/x" "main" nil nil) @calls])))
        found  (fn [url-reply] (get-in (first (find! url-reply)) [:pr :pr-number]))]
    (testing "given newer PRs from other repositories' branches of that name → the push repository's"
      (is (= 7 (found (git-out "git@github.com:o/r.git\n"))))
      (is (= 8 (found (git-out "git@github.com:o/r-release.git\n"))))
      (is (= 9 (found (git-out "git@github.com:forker/r.git\n")))))
    (testing "given no origin → the base repository's"
      (is (= 7 (found no-origin))))
    (testing "the read of origin has the config deadline; stopped there, it is the failure and gh does not run"
      (let [[r calls] (find! {:exit shell/timeout-exit-code :out "" :err "timed out" :timed-out? true})]
        (is (false? (:success? r)))
        (is (true? (:timed-out? r)))
        (is (= [[pr-lookup/push-url-argv git/config-list-timeout-ms]] calls))))))

;------------------------------------------------------------------------------ Layer 2

;;------------------------------------------- PR head is the checked-out branch
(deftest ^{:stratum 2} create-pr-names-checked-out-branch-test
  (testing "given a branch → it is the --head, so gh does not search
            remote-tracking refs for one"
    (let [on-branch {pr-lookup/branch-argv (git-out "release/x\n")}]
      (is (= ["--head" "o:release/x"]
             (gh-head-args (create-pr-against
                            (assoc on-branch pr-lookup/push-url-argv (git-out "git@github.com:o/r.git\n")))))
          "a GitHub origin → <owner>:<branch>")
      (is (= ["--head" "release/x"]
             (gh-head-args (create-pr-against (assoc on-branch pr-lookup/push-url-argv no-origin))))
          "no origin → the bare branch")))
  (testing "given a detached HEAD → no --head; gh's own detection decides"
    (let [[result gh-argvs] (create-pr-against {pr-lookup/branch-argv (git-out "")})]
      (is (:success? result))
      (is (not-any? #{"--head"} (first gh-argvs)))))
  (testing "given a branch name the guard rejects → failure, gh not run"
    (let [[result gh-argvs] (create-pr-against {pr-lookup/branch-argv (git-out "a$b\n")})]
      (is (not (:success? result)))
      (is (empty? gh-argvs)))))

;;-------------------------------------------------- real-git round-trip
(deftest ^{:stratum 2} stage-commit-diff-roundtrip-test
  (let [dir (fs/create-temp-dir {:prefix "git-host-mode-"})]
    (try
      (init-repo! dir)
      (testing "exec! runs a command in the worktree"
        (is (:success? (git/exec! dir ["git" "rev-parse" "--is-inside-work-tree"]))))
      (testing "write-file! + stage-files! + commit-changes! round-trip"
        (is (:success? (git/write-file! dir "src/a.clj" "(ns a)\n")))
        (is (:success? (git/stage-files! dir :all)))
        (let [c (git/commit-changes! dir "add a")]
          (is (:success? c))
          (is (re-matches #"[0-9a-f]{7,40}" (:commit-sha c)))))
      (testing "diff-stats counts staged additions"
        (is (:success? (git/write-file! dir "src/b.clj" "(ns b)\n(def x 1)\n")))
        (is (:success? (git/stage-files! dir :all)))
        (let [s (git/diff-stats dir)]
          (is (= 1 (:files s)))
          (is (pos? (:additions s)))))
      (finally (fs/delete-tree dir)))))

(deftest ^{:stratum 2} create-branch-test
  (let [dir (fs/create-temp-dir {:prefix "git-host-mode-branch-"})]
    (try
      (init-repo! dir)
      (testing "create-branch! creates and checks out the branch"
        (let [r (git/create-branch! dir "release/x")]
          (is (:success? r))
          (is (= "release/x" (:branch r)))
          (is (= "release/x"
                 (:output (git/exec! dir ["git" "rev-parse" "--abbrev-ref" "HEAD"]))))))
      (testing "create-branch! rejects an option-injection name before any git call"
        (let [r (git/create-branch! dir "-rf")]
          (is (not (:success? r)))))
      (testing "an existing branch that contains HEAD is reused, not renamed"
        (let [r (git/create-branch! dir "release/x")]
          (is (:success? r))
          (is (= "release/x" (:branch r)))
          (is (:reused? r))))
      (testing "an existing branch that does not contain HEAD is refused"
        (sh! dir "git" "checkout" "-q" "-b" "work")
        (spit (str (fs/path dir "new.txt")) "new\n")
        (sh! dir "git" "add" ".")
        (sh! dir "git" "commit" "-q" "-m" "new work")
        (let [r (git/create-branch! dir "release/x")]
          (is (not (:success? r)))
          (is (re-find #"does not contain HEAD" (str (:error r))))))
      (finally (fs/delete-tree dir)))))

(deftest ^{:stratum 2} range-fns-reject-unsafe-base-test
  (let [dir (fs/create-temp-dir {:prefix "git-host-mode-range-"})]
    (try
      (init-repo! dir)
      (testing "range/ahead functions return nil for an unsafe base (no git call)"
        (is (nil? (git/diff-stats-range dir "-x")))
        (is (nil? (git/count-test-defs-range dir "--upload-pack=evil")))
        (is (nil? (git/commits-ahead-of-base dir "a;rm -rf /"))))
      (finally (fs/delete-tree dir)))))

;;------------------------------------------- remote calls are bounded
(deftest ^{:stratum 2} remote-calls-time-out-test
  (testing "fetch and push to a remote that never answers fail with a :timeout
            anomaly at the deadline, and git's children see prompts disabled"
    (let [dir    (fs/create-temp-dir {:prefix "git-host-mode-hang-"})
          wt     (fs/path dir "wt")
          fake   (str (fs/path dir "hang"))
          prompt (str (fs/path dir "prompt.txt"))]
      (try
        (fs/create-dirs wt)
        (init-repo! wt)
        (sh! dir "git" "init" "-q" "--bare" "remote.git")
        ;; git starts the remote's upload-pack / receive-pack through these
        ;; settings; the stand-in records the prompt setting it inherited and
        ;; then stalls like a dead connection.
        (spit fake (str "#!/bin/sh\necho \"$GIT_TERMINAL_PROMPT\" > " prompt "\nsleep 15\n"))
        (fs/set-posix-file-permissions fake "rwx------")
        (sh! wt "git" "remote" "add" "origin" (str (fs/path dir "remote.git")))
        (sh! wt "git" "config" "remote.origin.uploadpack" fake)
        (sh! wt "git" "config" "remote.origin.receivepack" fake)
        (sh! wt "git" "checkout" "-q" "-b" "release/hang")
        (with-redefs [shell/default-timeout-ms 1000]
          (doseq [[label call] [["fetch-branch!" #(git/fetch-branch! wt "main")]
                                ["push-branch!" #(git/push-branch! wt "release/hang")]]]
            (let [started (System/currentTimeMillis)
                  r       (call)]
              (is (not (:success? r)) label)
              (is (:timed-out? r) label)
              (is (= :timeout (get-in r [:anomaly :anomaly/type])) label)
              (is (< (- (System/currentTimeMillis) started) 10000)
                  (str label " returns at the deadline, not when the remote gives up")))))
        (is (= "0" (str/trim (slurp prompt))) "GIT_TERMINAL_PROMPT=0 reaches git's children")
        (finally (fs/delete-tree dir))))))

;;------------------------------------------- token never reaches git config
(deftest ^{:stratum 2} push-fallback-keeps-token-out-of-git-config-test
  (testing "while the HTTPS token-fallback push hangs, and after it is killed,
            .git/config holds no token and origin is unchanged"
    (let [dir     (fs/create-temp-dir {:prefix "git-host-mode-token-"})
          token   (str "ghp" "_" "fallbackTestToken0000000000000000000")
          ;; The header carries base64("x-access-token:" token); check that too.
          encoded (.encodeToString (java.util.Base64/getEncoder)
                                   (.getBytes (str "x-access-token:" token) "UTF-8"))
          leaked? #(let [c (slurp %)] (or (str/includes? c token) (str/includes? c encoded)))
          origin  "git@github.com:o/r.git"
          config  (str (fs/path dir ".git" "config"))]
      (with-open [proxy (java.net.ServerSocket. 0 1 (java.net.InetAddress/getByName "127.0.0.1"))]
        (try
          (.setSoTimeout proxy 20000)
          (init-repo! dir)
          (sh! dir "git" "checkout" "-q" "-b" "release/token")
          (sh! dir "git" "remote" "add" "origin" origin)
          ;; The SSH push fails at once; the HTTPS retry goes through a local
          ;; proxy that accepts the connection and never answers, so nothing
          ;; reaches github.com.
          (sh! dir "git" "config" "core.sshCommand" "false")
          (sh! dir "git" "config" "http.proxy" (str "http://127.0.0.1:" (.getLocalPort proxy)))
          (with-redefs [shell/default-timeout-ms 2000]
            (let [push (future (git/push-branch! dir "release/token" token))]
              (with-open [_conn (.accept proxy)]
                (is (not (leaked? config))
                    "no token, plain or encoded, in .git/config while the retry is in flight")
                (let [r (deref push 30000 ::stuck)]
                  (is (not= ::stuck r) "the hung retry is killed at the deadline")
                  (is (:timed-out? r))))))
          (is (not (leaked? config)) "no token, plain or encoded, in .git/config afterwards")
          (is (= origin (:output (git/exec! dir ["git" "remote" "get-url" "origin"]))))
          (finally (fs/delete-tree dir)))))))

;;------------------------------------------- token retry scope
(deftest ^{:stratum 2} push-fallback-retry-scope-test
  (let [h      "https://github.com/o/r.git"
        header (str "Authorization: Basic "
                    (.encodeToString (java.util.Base64/getEncoder)
                                     (.getBytes "x-access-token:tok" "UTF-8")))
        github ["remote" "add" "origin" "git@github.com:o/r.git"]
        add    (fn [url] ["config" "--add" "remote.origin.pushurl" url])]
    (doseq [[label setup expected]
            [["SSH github.com origin" [github] :retry]
             ["HTTPS github.com origin" [["remote" "add" "origin" h]] :retry]
             ["uppercase SSH host" [["remote" "add" "origin" "git@GITHUB.COM:o/r.git"]] :retry]
             ["HTTPS origin with :443" [["remote" "add" "origin" "https://github.com:443/o/r.git"]] :retry]
             ["single SSH pushurl on github.com"
              [["remote" "add" "origin" h] (add "git@github.com:o/r.git")] :retry]
             ["mirror pushurl"
              [github (add "git@github.com:o/r.git") (add "git@mirror.example.com:o/r.git")]
              :push/token-retry-not-single-target]
             ["mixed remotes"
              [github (add "git@github.com:o/r.git") (add "/srv/git/r.git")]
              :push/token-retry-not-single-target]
             ["pushurl on another host"
              [["remote" "add" "origin" h] (add "git@gitlab.example.com:o/r.git")]
              :push/token-retry-untrusted-host]
             ["equal-length pushInsteadOf"
              [["remote" "add" "origin" h] ["config" "url.git@github.com:o/r.git.pushInsteadOf" h]]
              :push/token-retry-rewritten]
             ["identity pushInsteadOf"
              [github ["config" "url.git@github.com:o/r.git.pushInsteadOf" "git@github.com:o/r.git"]]
              :push/token-retry-rewritten]
             ["insteadOf alias"
              [["remote" "add" "origin" "gh:o/r.git"] ["config" "url.git@github.com:.insteadOf" "gh:"]]
              :push/token-retry-rewritten]]]
      (testing label
        (let [dir (fs/create-temp-dir {:prefix "git-host-mode-scope-"})]
          (try
            (init-repo! dir)
            (doseq [args setup] (apply sh! dir "git" args))
            (sh! dir "git" "config" (str "http." h ".extraHeader") "Authorization: Basic OLD")
            (let [envs     (atom [])
                  run      shell/run-bounded
                  r        (with-redefs [shell/run-bounded (fn [args opts]
                                                             (if (some #{"push"} args)
                                                               (do (swap! envs conj (:extra-env opts))
                                                                   {:exit 1 :out "" :err "denied"})
                                                               (run args opts)))]
                             (git/push-branch! dir "main" "tok"))
                  real-git (fn [& args]
                             (str/trim (:out (apply process/shell
                                                    {:dir (str dir) :extra-env (second @envs)
                                                     :out :string :continue true}
                                                    "git" args))))]
              (if (= :retry expected)
                (do (is (= 2 (count @envs)))
                    (is (= h (real-git "remote" "get-url" "--push" "origin"))
                        "the retry pushes to the HTTPS URL")
                    (is (= header (real-git "config" "--get-urlmatch" "http.extraHeader" h))
                        "the token header replaces a repository-scoped one"))
                (do (is (= 1 (count @envs)) "no retry, so the token is sent nowhere")
                    (is (= expected (:token-retry-skipped r)))
                    (is (str/includes? (:error r) "no credential was sent"))
                    (is (str/includes? (:error r) "denied") "the original push error is kept"))))
            (finally (fs/delete-tree dir))))))))

;;------------------------------------------- full refspec on every release push
(deftest ^{:stratum 2} release-pushes-use-full-refspec-test
  (testing "with remote.origin.push remapping branches, push-branch! and the
            amend force-push! both update refs/heads/<branch> on origin"
    (let [dir    (fs/create-temp-dir {:prefix "git-host-mode-refspec-"})
          wt     (fs/path dir "wt")
          remote (str (fs/path dir "remote.git"))]
      (try
        (fs/create-dirs wt)
        (init-repo! wt)
        (sh! dir "git" "init" "-q" "--bare" "remote.git")
        (sh! wt "git" "checkout" "-q" "-b" "release/x")
        (sh! wt "git" "remote" "add" "origin" remote)
        (sh! wt "git" "config" "remote.origin.push" "refs/heads/*:refs/heads/review/*")
        (is (:success? (git/push-branch! wt "release/x")))
        (sh! wt "git" "commit" "-q" "--amend" "-m" "amended")
        (is (:success? (git/force-push! wt "release/x" nil)))
        (is (= (:output (git/exec! wt ["git" "rev-parse" "HEAD"]))
               (:output (git/exec! remote ["git" "rev-parse" "refs/heads/release/x"])))
            "the amended commit is on refs/heads/release/x")
        (is (= "refs/heads/release/x"
               (:output (git/exec! remote ["git" "for-each-ref" "--format=%(refname)"])))
            "nothing was pushed to review/release/x")
        (finally (fs/delete-tree dir))))))

;;------------------------------------------- origin's branch by its exact ref
(deftest ^{:stratum 2} remote-branch-sha-reads-the-exact-ref-test
  (testing "ls-remote also prints a ref whose tail is refs/heads/fix/x; only refs/heads/fix/x is read"
    (let [dir    (fs/create-temp-dir {:prefix "git-host-mode-ls-remote-"})
          wt     (fs/path dir "wt")
          remote (str (fs/path dir "remote.git"))]
      (try
        (fs/create-dirs wt)
        (init-repo! wt)
        (sh! dir "git" "init" "-q" "--bare" "remote.git")
        (sh! wt "git" "remote" "add" "origin" remote)
        (sh! wt "git" "push" "-q" "origin" "HEAD:refs/heads/a/refs/heads/fix/x")
        (is (str/includes? (:out (sh! wt "git" "ls-remote" "origin")) "refs/heads/a/refs/heads/fix/x"))
        (let [r (git/remote-branch-sha! wt "fix/x" nil)]
          (is (:success? r))
          (is (nil? (:sha r)) "a branch whose name only ends in fix/x is not fix/x"))
        (sh! wt "git" "commit" "-q" "--allow-empty" "-m" "tip")
        (sh! wt "git" "push" "-q" "origin" "HEAD:refs/heads/fix/x")
        (is (= (:output (git/exec! wt ["git" "rev-parse" "HEAD"]))
               (:sha (git/remote-branch-sha! wt "fix/x" nil))))
        (finally (fs/delete-tree dir))))))

;;------------------------------------------- no git tracing with a credential
(deftest ^{:stratum 2} credentialed-push-drops-trace-env-test
  (testing "a push carrying the token starts without git's tracing variables,
            even when the parent environment sets them"
    (let [dir    (fs/create-temp-dir {:prefix "git-host-mode-trace-"})
          wt     (fs/path dir "wt")
          dump   (str (fs/path dir "child-env"))
          fake   (str (fs/path dir "receive-pack"))
          log    (str (fs/path dir "trace.log"))
          traced {"GIT_TRACE" log "GIT_TRACE_CURL" log "GIT_TRACE_PACKET" log
                  "GIT_TRACE2_EVENT" log "GIT_TRACE_REDACT" "0" "GIT_CURL_VERBOSE" "1"}
          seen   #(set (keep (fn [line] (some (fn [v] (when (str/starts-with? line (str v "=")) v))
                                              (keys traced)))
                             (str/split-lines (slurp dump))))]
      (try
        (fs/create-dirs wt)
        (init-repo! wt)
        (sh! dir "git" "init" "-q" "--bare" "remote.git")
        ;; receive-pack stand-in: record the push child's environment, refuse.
        (spit fake (str "#!/bin/sh\nenv > " dump "\nexit 1\n"))
        (fs/set-posix-file-permissions fake "rwx------")
        (sh! wt "git" "remote" "add" "origin" (str (fs/path dir "remote.git")))
        (sh! wt "git" "config" "remote.origin.receivepack" fake)
        (sh! wt "git" "checkout" "-q" "-b" "release/t")
        (with-redefs [shell/parent-env (constantly (merge (shell/parent-env) traced))]
          (git/push-branch! wt "release/t")
          (is (= (set (keys traced)) (seen)) "control: without a token they reach the child")
          (git/push-branch! wt "release/t" "tok")
          (is (empty? (seen)) "with the token none of them reach the child"))
        (finally (fs/delete-tree dir))))))

(use-fixtures :each isolate-git)
