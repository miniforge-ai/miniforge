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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli-capsule-config-test
  "The workspace git config check before a command with a credential in an
   OCI capsule: the listing's parse, the allowlist, origin's URL, and the
   locks the command runs with."
  (:require
   [ai.miniforge.dag-executor.protocols.executor :as proto]
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli-test-support
    :refer [fake-token recorded-clone-url recorded-remote-executor]]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.capsule-config :as cc]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.capsule-config-rules :as ccr]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.container :as oci-ctr]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.git-credentials :as git-cred]
   [ai.miniforge.dag-executor.protocols.impl.runtime.process :as runtime-process]
   [ai.miniforge.dag-executor.result :as result]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private planted
  "A value planted in refused entries. No refusal may hold it."
  "planted-value-4242")

(def ^{:stratum 0} ^:private command ["git" "push"])

(def ^{:stratum 0} ^:private failed-exit 128)

(def ^{:stratum 0} ^:private container-count 2)

(def ^{:stratum 0} ^:private timeout-ms 5000)

(defn- ^{:stratum 0} version-answer
  "`version-argv`'s execute! result when git prints STDOUT and exits 0."
  [stdout]
  (result/ok {:exit-code 0 :stdout stdout :stderr ""}))

(def ^{:stratum 0} ^:private trusted-path
  "The PATH the listing and a credentialed command run with."
  "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin")

(def ^{:stratum 0} ^:private no-repository-text
  "What git prints, with LC_ALL=C, in a directory in no repository."
  "fatal: not a git repository (or any of the parent directories): .git\n")

(defn- ^{:stratum 0} lock-of
  "The {key value} the GIT_CONFIG_* entries of ENV set, the last of each
   key winning, as git applies them."
  [env]
  (into {} (git-cred/git-config-entries env)))

(defn- ^{:stratum 0} entry
  "One entry as `git config --list --show-scope -z` prints it: scope, NUL,
   key, then LF and the value when it has one, then NUL."
  ([scope k] (str scope \u0000 k \u0000))
  ([scope k v] (str scope \u0000 k "\n" v \u0000)))

(def ^{:stratum 0} ^:private cloned
  "The config `git clone` and the bootstrap's `git config user.*` leave,
   and entries in the scopes the capsule cannot write."
  [["local" "core.repositoryformatversion" "0"]
   ["local" "core.filemode" "true"]
   ["local" "core.bare" "false"]
   ["local" "core.logallrefupdates" "true"]
   ["local" "remote.origin.url" recorded-clone-url]
   ["local" "remote.origin.fetch" "+refs/heads/*:refs/remotes/origin/*"]
   ["local" "branch.main.remote" "origin"]
   ["local" "branch.main.merge" "refs/heads/main"]
   ["local" "user.email" "miniforge@miniforge.ai"]
   ["local" "user.name" "miniforge"]
   ["system" "credential.helper" "store"]
   ["command" "safe.directory" "/workspace"]])

(deftest ^{:stratum 0} test-the-packaged-config-is-checked-against-its-schema
  (testing "given the packaged capsule-git-config.edn → it loads"
    (is (= #{"https"} (:allowed-protocols @ccr/rules))))
  (testing "given a config missing a rule, or with a misspelled key → the load fails"
    (doseq [bad [(dissoc @ccr/rules :locks) (assoc @ccr/rules :lock [])]]
      (is (thrown? clojure.lang.ExceptionInfo (ccr/checked bad)) (pr-str (keys bad))))))

(deftest ^{:stratum 0} test-a-remote-helper-address-takes-the-helper-s-protocol
  (testing "given a remote-helper address → the helper's name as written; other addresses as before"
    (is (= "persistent-https" (cc/url-protocol "persistent-https::https://h/o/r.git")))
    (is (= "ext" (cc/url-protocol "ext::ssh -i k h %S o/r.git")))
    (is (= "https" (cc/url-protocol "https://h/o/r.git")))
    (is (= "ssh" (cc/url-protocol "git@h:o/r.git")))
    (is (= "file" (cc/url-protocol "/srv/r.git")))))

(def ^{:stratum 0} ^:private found-repository
  "`probe-argv`'s execute! result in a repository."
  (result/ok {:exit-code 0 :stdout ".git\n" :stderr ""}))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-an-env-that-selects-another-repository-is-refused
  (testing "given a command env setting GIT_DIR, GIT_COMMON_DIR or GIT_CONFIG_SYSTEM → refused, naming
            the variable and not its value"
    (doseq [n ["GIT_DIR" "GIT_COMMON_DIR" "GIT_CONFIG_SYSTEM"]]
      (let [r (cc/selector-env-failure {n planted "GH_TOKEN" planted})]
        (is (= :workspace-config-refused (get-in r [:error :code])) n)
        (is (= :selector-env (get-in r [:error :data :reason])) n)
        (is (= [n] (get-in r [:error :data :names])) n)
        (is (not (str/includes? (pr-str r) planted)) n))))
  (testing "given an env with none of them → nil"
    (is (nil? (cc/selector-env-failure {"GH_TOKEN" planted "GIT_CONFIG_COUNT" "1"})))))

(def ^{:stratum 1} ^:private timed-out-listing
  "The listing's execute! result when the call's deadline stopped it, with
   what it had read by then, marked as `exec-in-container` marks it."
  (assoc (result/ok {:exit-code runtime-process/timeout-exit-code :stdout planted :stderr planted})
         :timed-out? true
         :captured {:stdout planted :stderr planted}))

(def ^{:stratum 1} ^:private interrupted-listing
  "The listing's execute! result when an interrupt stopped it."
  (result/ok {:exit-code runtime-process/interrupted-exit-code :stdout planted :stderr planted}))

(def ^{:stratum 1} ^:private no-repository
  "`probe-argv`'s execute! result in a directory in no repository."
  (result/ok {:exit-code failed-exit :stdout ""
              :stderr no-repository-text}))

(def ^{:stratum 1} ^:private other-probe-failure
  "`probe-argv`'s execute! result when git fails for another reason."
  (result/ok {:exit-code failed-exit :stdout ""
              :stderr "fatal: detected dubious ownership in repository at '/tmp/mf-gh.x'\n"}))

(def ^{:stratum 1} ^:private quoting-probe-failure
  "`probe-argv`'s execute! result when git refuses a repository whose
   path holds the phrase git's no-repository message has."
  (result/ok {:exit-code failed-exit :stdout ""
              :stderr "fatal: detected dubious ownership in repository at '/tmp/not a git repository'\n"}))

(defn- ^{:stratum 1} listed
  "`listing-argv`'s execute! result for ENTRIES ([scope key value?])."
  [entries]
  (result/ok {:exit-code 0 :stdout (str/join (map #(apply entry %) entries))}))

(def ^{:stratum 1} ^:private vectors
  "Entries the capsule can write that a command with a credential must not
   run with, each [label entry finding]."
  [["an include" ["local" "include.path" planted] {:scope "local" :key "include.path"}]
   ["a conditional include" ["local" "includeif.gitdir:/workspace/.path" planted]
    {:scope "local" :key "includeif.gitdir:/workspace/.path"}]
   ["a hooks path" ["local" "core.hookspath" planted] {:scope "local" :key "core.hookspath"}]
   ["a config-defined hook" ["local" "hook.pre-push.command" planted]
    {:scope "local" :key "hook.pre-push.command"}]
   ["an fsmonitor" ["local" "core.fsmonitor" planted] {:scope "local" :key "core.fsmonitor"}]
   ["an ssh command" ["local" "core.sshcommand" planted] {:scope "local" :key "core.sshcommand"}]
   ["a credential helper" ["local" "credential.helper" planted] {:scope "local" :key "credential.helper"}]
   ["a URL rewrite" ["local" "url.https://elsewhere.example/.insteadof" planted]
    {:scope "local" :key "url.https://elsewhere.example/.insteadof"}]
   ["a push URL" ["local" "remote.origin.pushurl" planted] {:scope "local" :key "remote.origin.pushurl"}]
   ["an upload pack" ["local" "remote.origin.uploadpack" planted] {:scope "local" :key "remote.origin.uploadpack"}]
   ["another remote" ["local" "remote.other.url" planted] {:scope "local" :key "remote.other.url"}]
   ["a protocol allowed" ["local" "protocol.ext.allow" planted] {:scope "local" :key "protocol.ext.allow"}]
   ["an extra header" ["local" "http.extraheader" planted] {:scope "local" :key "http.extraheader"}]
   ["a submodule command" ["local" "submodule.s.update" planted] {:scope "local" :key "submodule.s.update"}]
   ["a branch's push remote" ["local" "branch.main.pushremote" planted]
    {:scope "local" :key "branch.main.pushremote"}]
   ["a branch remote other than origin" ["local" "branch.main.remote" planted]
    {:scope "local" :key "branch.main.remote"}]
   ["a worktree-scope key" ["worktree" "core.hookspath" planted] {:scope "worktree" :key "core.hookspath"}]
   ["a global-scope key" ["global" "core.pager" planted] {:scope "global" :key "core.pager"}]])

(defn- ^{:stratum 1} execute
  "execute! `command` with OPTS in the recorded remote's capsule, whose
   workspace config listing answers LISTING and `git --version` VERSIONED
   (git 2.43.0 by default). Returns the result and each [command opts] the
   container was given."
  ([listing opts] (execute listing opts (version-answer "git version 2.43.0\n")))
  ([listing opts versioned]
   (let [execs (atom [])]
     (with-redefs [git-cred/resolve-git-token  (fn [_url _opts] fake-token)
                   oci-ctr/container-git-count (fn [_ _ _] 0)
                   oci-ctr/exec-in-container   (fn [_d _id cmd o _started]
                                                 (swap! execs conj [cmd o])
                                                 (condp = cmd
                                                   cc/version-argv versioned
                                                   cc/listing-argv listing
                                                   (result/ok {:exit-code 0})))]
       [(proto/execute! (recorded-remote-executor) "c1" command opts) @execs]))))

(deftest ^{:stratum 1} test-the-listing-runs-without-the-commands-env
  (testing "given a command's opts with a credential in :env and its own workdir → the listing
            runs in the workspace, keeps the timeout, and gets only the config file's env"
    (let [opts (cc/listing-opts {:env {"GH_TOKEN" planted} :workdir "/tmp/mf-gh.x" :timeout-ms timeout-ms}
                                "/workspace")]
      (is (= "/workspace" (:workdir opts)))
      (is (= timeout-ms (:timeout-ms opts)))
      (is (= "/dev/null" (get-in opts [:env "GIT_CONFIG_GLOBAL"])))
      (is (not (contains? (:env opts) "GH_TOKEN"))))))

(deftest ^{:stratum 1} test-a-credentialed-command-runs-with-the-locks-last
  (testing "given a command env with its own entry → that entry kept, the locks after it, and https alone allowed"
    (let [env  (cc/locked-env {"GH_TOKEN" planted "GIT_CONFIG_COUNT" "1"
                               "GIT_CONFIG_KEY_0" "push.default" "GIT_CONFIG_VALUE_0" "simple"}
                              recorded-clone-url (delay (throw (ex-info "the container count is not read" {}))))
          lock (lock-of env)]
      (is (= ["push.default" "simple"] (first (git-cred/git-config-entries env))))
      (is (= "/dev/null" (lock "core.hooksPath")))
      (is (= "" (lock "credential.helper")))
      (is (= "never" (lock "protocol.allow")))
      (is (= "false" (lock "submodule.recurse")))
      (is (= ["never" "never" "never" "never" "never" "always"]
             (map #(lock (str "protocol." % ".allow")) ["ext" "file" "git" "ssh" "http" "https"])))
      (is (= planted (get env "GH_TOKEN")))
      (is (= "/dev/null" (get env "GIT_CONFIG_GLOBAL")))
      (is (= "1" (get env "GIT_TRACE_REDACT")))))
  (testing "given a command env with no count → the locks numbered after the container's own entries"
    (let [env (cc/locked-env {"GH_TOKEN" planted} recorded-clone-url (delay container-count))]
      (is (= "core.hooksPath" (get env (str "GIT_CONFIG_KEY_" container-count)))))))

(deftest ^{:stratum 1} test-a-credentialed-command-runs-with-fsmonitor-and-submodule-status-off
  (testing "given a credentialed command's env → fsmonitor off, submodules ignored by status and
            diff, and no submodule summary"
    (let [lock (lock-of (cc/locked-env {"GH_TOKEN" planted} recorded-clone-url (delay 0)))]
      (is (= "false" (lock "core.fsmonitor")))
      (is (= "all" (lock "diff.ignoreSubmodules")))
      (is (= "false" (lock "status.submoduleSummary"))))))

(deftest ^{:stratum 1} test-the-clone-urls-own-protocol-stays-allowed
  (testing "given an SSH or a local-path clone → its protocol allowed, and the others not"
    (let [ssh   (lock-of (cc/locked-env {} "git@github.com:o/r.git" (delay 0)))
          local (lock-of (cc/locked-env {} "/srv/r.git" (delay 0)))]
      (is (= ["always" "never"] [(ssh "protocol.ssh.allow") (ssh "protocol.file.allow")]))
      (is (= ["always" "never"] [(local "protocol.file.allow") (local "protocol.ssh.allow")])))))

(deftest ^{:stratum 1} test-a-clone-protocol-the-file-does-not-list-stays-allowed
  (testing "given a clone over ftp, or through a remote helper → that protocol allowed, and ssh not"
    (doseq [[url p] [["ftp://h/o/r.git" "ftp"] ["persistent-https::https://h/o/r.git" "persistent-https"]]]
      (let [lock (lock-of (cc/locked-env {} url (delay 0)))]
        (is (= "always" (lock (str "protocol." p ".allow"))) url)
        (is (= "never" (lock "protocol.ssh.allow")) url)
        (is (= "never" (lock "protocol.allow")) url)))))

(deftest ^{:stratum 1} test-the-listing-and-a-credentialed-command-find-programs-only-on-the-trusted-path
  (testing "given a command env whose PATH starts with a workspace directory → the listing, git's
            repository check and the command all run with the trusted PATH"
    (let [env {"GH_TOKEN" planted "PATH" "/workspace/bin:/usr/bin"}]
      (is (= trusted-path (get-in (cc/listing-opts {:env env} "/workspace") [:env "PATH"])))
      (is (= trusted-path (get-in (cc/probe-opts {:env env} "/workspace/sub") [:env "PATH"])))
      (is (= trusted-path (get (cc/locked-env env "https://h/o/r.git" (delay 0)) "PATH"))))))

(deftest ^{:stratum 1} test-a-credentialed-command-runs-ssh-with-no-config-file
  (testing "given a credentialed command, its caller's env naming another ssh command → ssh -F /dev/null"
    (is (= "ssh -F /dev/null"
           (get (cc/locked-env {"GIT_SSH_COMMAND" planted} "ssh://h/o/r.git" (delay 0)) "GIT_SSH_COMMAND")))))

(deftest ^{:stratum 1} test-the-z-listing-is-read-whole-or-not-at-all
  (testing "given entries with a value, a multi-line value, and no value → each read as scope, key and value"
    (is (= [{:scope "local" :key "user.name" :value "miniforge"}
            {:scope "local" :key "alias.x" :value "!a\nb"}
            {:scope "local" :key "core.bare" :value nil}]
           (cc/parse-listing (str (entry "local" "user.name" "miniforge")
                                  (entry "local" "alias.x" "!a\nb")
                                  (entry "local" "core.bare"))))))
  (testing "given no final NUL, an odd number of fields, or a blank scope or key → nil"
    (doseq [out [(str "local" \u0000 "core.bare")
                 (str "local" \u0000 "core.bare" \u0000 "local" \u0000)
                 (entry "" "core.bare")
                 (entry "local" "")]]
      (is (nil? (cc/parse-listing out)) (pr-str out)))))

(def ^{:stratum 1} ^:private timed-out-probe
  "`probe-argv`'s execute! result when the call's deadline stopped it,
   marked as `exec-in-container` marks it, after git printed the text of a
   directory in no repository."
  (assoc (result/ok {:exit-code runtime-process/timeout-exit-code :stdout "" :stderr no-repository-text})
         :timed-out? true))

(def ^{:stratum 1} ^:private interrupted-probe
  "`probe-argv`'s execute! result when an interrupt stopped it."
  (result/ok {:exit-code runtime-process/interrupted-exit-code :stdout ""
              :stderr no-repository-text}))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-cloned-workspace-config-passes
  (testing "given only what git clone and the bootstrap write, plus system and command scope entries → nil"
    (is (nil? (cc/workspace-config-failure (listed cloned) recorded-clone-url)))))

(deftest ^{:stratum 2} test-a-listing-that-cannot-be-read-refuses-the-command
  (testing "given no recorded clone URL → :no-remote"
    (is (= :no-remote (get-in (cc/workspace-config-failure (listed cloned) nil) [:error :data :reason]))))
  (testing "given a listing that exits non-zero → :unreadable, with its exit code and not its output"
    (let [r (cc/workspace-config-failure (result/ok {:exit-code failed-exit :stdout planted :stderr planted})
                                         recorded-clone-url)]
      (is (= :unreadable (get-in r [:error :data :reason])))
      (is (= failed-exit (get-in r [:error :data :exit-code])))
      (is (not (str/includes? (pr-str r) planted)))))
  (testing "given output not in git's -z form → :malformed, without the output"
    (let [r (cc/workspace-config-failure (result/ok {:exit-code 0 :stdout planted}) recorded-clone-url)]
      (is (= :malformed (get-in r [:error :data :reason])))
      (is (not (str/includes? (pr-str r) planted)))))
  (testing "given a listing that exits with the timeout code before its deadline → :unreadable, its own code"
    (let [r (cc/workspace-config-failure
             (result/ok {:exit-code runtime-process/timeout-exit-code :stdout planted}) recorded-clone-url)]
      (is (= :unreadable (get-in r [:error :data :reason])))
      (is (not (str/includes? (pr-str r) planted)))))
  (testing "given a listing that did not run → its own error"
    (let [failed (result/err :exec-failed planted)]
      (is (= failed (cc/workspace-config-failure failed recorded-clone-url))))))

(deftest ^{:stratum 2} test-a-stopped-listing-returns-the-stop-without-its-output
  (testing "given a listing the call's deadline stopped → its exit code and :timed-out?, the text
            naming the stop as stderr, and none of its output"
    (let [r (cc/workspace-config-failure timed-out-listing recorded-clone-url)]
      (is (result/ok? r))
      (is (= runtime-process/timeout-exit-code (get-in r [:data :exit-code])))
      (is (true? (:timed-out? r)))
      (is (= (messages/t :oci/workspace-config-listing-timed-out) (get-in r [:data :stderr])))
      (is (not (str/includes? (pr-str r) planted)))))
  (testing "given an interrupted listing → its exit code, not a refusal, the text naming the
            interrupt as stderr, and none of its output"
    (let [r (cc/workspace-config-failure interrupted-listing recorded-clone-url)]
      (is (result/ok? r))
      (is (= runtime-process/interrupted-exit-code (get-in r [:data :exit-code])))
      (is (= (messages/t :oci/workspace-config-listing-interrupted) (get-in r [:data :stderr])))
      (is (not (str/includes? (pr-str r) planted)))))
  (testing "given a stopped listing and no recorded clone URL → the stop"
    (is (true? (:timed-out? (cc/workspace-config-failure timed-out-listing nil))))))

(deftest ^{:stratum 2} test-a-stopped-listing-stops-the-credentialed-command
  (testing "given a listing the deadline or an interrupt stopped → execute! returns that stop with
            the listing's text as stderr, and only the version read and the listing ran"
    (doseq [[label listing exit-code k]
            [["timed out" timed-out-listing runtime-process/timeout-exit-code
              :oci/workspace-config-listing-timed-out]
             ["interrupted" interrupted-listing runtime-process/interrupted-exit-code
              :oci/workspace-config-listing-interrupted]]]
      (let [[r execs] (execute listing {:git-credentials? true})]
        (is (= exit-code (get-in r [:data :exit-code])) label)
        (is (= (:timed-out? listing) (:timed-out? r)) label)
        (is (= (messages/t k) (get-in r [:data :stderr])) label)
        (is (= [cc/version-argv cc/listing-argv] (map first execs)) label)))))

(deftest ^{:stratum 2} test-a-stopped-version-read-names-the-version-read-not-the-listing
  (testing "given a version read the deadline or an interrupt stopped → execute! returns that stop
            with the version read's text as stderr, never the listing's, none of its output, and
            only the read ran"
    (doseq [[label versioned k listing-k]
            [["timed out" timed-out-listing :oci/git-version-read-timed-out
              :oci/workspace-config-listing-timed-out]
             ["interrupted" interrupted-listing :oci/git-version-read-interrupted
              :oci/workspace-config-listing-interrupted]]]
      (let [[r execs] (execute (listed cloned) {:git-credentials? true} versioned)]
        (is (= (get-in versioned [:data :exit-code]) (get-in r [:data :exit-code])) label)
        (is (= (:timed-out? versioned) (:timed-out? r)) label)
        (is (= (messages/t k) (get-in r [:data :stderr])) label)
        (is (not= (messages/t listing-k) (get-in r [:data :stderr])) label)
        (is (not (str/includes? (pr-str r) planted)) label)
        (is (= [cc/version-argv] (map first execs)) label)))))

(deftest ^{:stratum 2} test-a-credentialed-command-runs-only-after-a-clean-workspace-config
  (let [hooked (listed (conj cloned ["local" "core.hookspath" planted]))]
    (testing "given a key outside the allowlist, with either flag → refused, and only the listing ran"
      (doseq [opts [{:git-credentials? true} {:credential-env? true :env {"GH_TOKEN" planted}}]]
        (let [[r execs] (execute hooked opts)]
          (is (= :workspace-config-refused (get-in r [:error :code])) (pr-str opts))
          (is (= [cc/version-argv cc/listing-argv] (map first execs))))))
    (testing "given a clean config → the version read and the listing without the command's env, then
              the command with the locks"
      (let [[r [[_ version-opts] [_ listing-opts] [cmd cmd-opts]]]
            (execute (listed cloned) {:credential-env? true :env {"GH_TOKEN" planted}})]
        (is (result/ok? r))
        (is (= listing-opts version-opts))
        (is (not (contains? (:env listing-opts) "GH_TOKEN")))
        (is (= command cmd))
        (is (= planted (get-in cmd-opts [:env "GH_TOKEN"])))
        (is (= "never" ((lock-of (:env cmd-opts)) "protocol.allow")))))
    (testing "given neither flag → the command alone, with no listing"
      (let [[r execs] (execute hooked {:env {"A" "1"}})]
        (is (result/ok? r))
        (is (= [command] (map first execs)))))))

(deftest ^{:stratum 2} test-a-credentialed-command-runs-only-on-git-2-31-or-newer
  (testing "given git older than 2.31, with either flag → :git-too-old, and neither the listing nor
            the command ran"
    (doseq [opts [{:git-credentials? true} {:credential-env? true :env {"GH_TOKEN" planted}}]]
      (let [[r execs] (execute (listed cloned) opts (version-answer "git version 2.30.9\n"))]
        (is (= :git-too-old (get-in r [:error :code])) (pr-str opts))
        (is (= [cc/version-argv] (map first execs)) (pr-str opts)))))
  (testing "given a version read that names no version, exits nonzero, or did not run → refused, and
            only the read ran"
    (doseq [[label versioned code] [["no version" (version-answer "not git\n") :git-version-unreadable]
                                    ["a nonzero exit"
                                     (result/ok {:exit-code failed-exit :stdout "git version 2.43.0\n"})
                                     :git-version-unreadable]
                                    ["an error" (result/err :exec-failed "no runtime") :exec-failed]]]
      (let [[r execs] (execute (listed cloned) {:git-credentials? true} versioned)]
        (is (= code (get-in r [:error :code])) label)
        (is (= [cc/version-argv] (map first execs)) label))))
  (testing "given a version read the deadline stopped → that stop with none of its output, and only
            the read ran"
    (let [[r execs] (execute (listed cloned) {:git-credentials? true} timed-out-listing)]
      (is (= runtime-process/timeout-exit-code (get-in r [:data :exit-code])))
      (is (true? (:timed-out? r)))
      (is (not (str/includes? (pr-str r) planted)))
      (is (= [cc/version-argv] (map first execs)))))
  (testing "given git 2.31 → the listing, then the command"
    (let [[r execs] (execute (listed cloned) {:git-credentials? true} (version-answer "git version 2.31.0\n"))]
      (is (result/ok? r))
      (is (= [cc/version-argv cc/listing-argv command] (map first execs))))))

(deftest ^{:stratum 2} test-a-selector-env-stops-the-command-before-the-listing
  (testing "given a credentialed command with GIT_DIR in its env → refused, and neither the listing
            nor the command ran"
    (let [[r execs] (execute (listed cloned) {:credential-env? true
                                              :env {"GH_TOKEN" planted "GIT_DIR" "/workspace/other.git"}})]
      (is (= :selector-env (get-in r [:error :data :reason])))
      (is (empty? execs)))))

(deftest ^{:stratum 2} test-the-config-is-checked-in-the-workspace-and-where-the-command-runs
  (let [workspace "/workspace/task"
        nested    "/workspace/task/vendor/lib"
        fresh     "/tmp/mf-gh.x"
        no-repo   [["system" "credential.helper" "store"] ["command" "safe.directory" "/workspace"]]
        probe-env (atom nil)
        ;; PROBES maps a workdir to `probe-argv`'s result there; any other
        ;; finds a repository, as git does in one.
        run-in    (fn run-in
                    ([executor listings workdir] (run-in executor listings {} workdir))
                    ([executor listings probes workdir]
                     (let [execs (atom [])]
                       (with-redefs [oci-ctr/container-git-count (fn [_ _ _] 0)
                                     oci-ctr/exec-in-container
                                     (fn [_d _id cmd o _started]
                                       (swap! execs conj [cmd (:workdir o)])
                                       (condp = cmd
                                         cc/version-argv (version-answer "git version 2.43.0\n")
                                         cc/listing-argv (listed (get listings (:workdir o)))
                                         cc/probe-argv   (do (reset! probe-env (:env o))
                                                             (get probes (:workdir o) found-repository))
                                         (result/ok {:exit-code 0})))]
                         [(proto/execute! executor "c1" command
                                          {:workdir workdir :credential-env? true :env {"GH_TOKEN" planted}})
                          @execs]))))
        recorded  (recorded-remote-executor {:workdir workspace})]
    (testing "given a command in a nested repository that sets a key outside the allowlist → refused,
              naming it, after the version read and listing in the workspace and the nested listing,
              and the command did not run"
      (let [[r execs] (run-in recorded {workspace cloned nested (conj cloned ["local" "core.hookspath" planted])}
                              nested)]
        (is (= [{:scope "local" :key "core.hookspath"}] (get-in r [:error :data :findings])))
        (is (= [[cc/version-argv workspace] [cc/listing-argv workspace] [cc/listing-argv nested]] execs))))
    (testing "given a nested repository whose origin is not set → refused"
      (let [[r] (run-in recorded {workspace cloned nested (remove #(= "remote.origin.url" (second %)) cloned)}
                        nested)]
        (is (= [{:key "remote.origin.url"}] (get-in r [:error :data :findings])))))
    (testing "given a command in the workspace → the version read and one listing, and the command runs"
      (let [[r execs] (run-in recorded {workspace cloned} workspace)]
        (is (result/ok? r))
        (is (= [[cc/version-argv workspace] [cc/listing-argv workspace] [command workspace]] execs))))
    (testing "given a command in a directory git finds in no repository → both listings and git's
              check pass, and the command runs there; the workspace's own check refuses that listing,
              which sets no origin"
      (let [[r execs] (run-in recorded {workspace cloned fresh no-repo} {fresh no-repository} fresh)]
        (is (result/ok? r))
        (is (= [[cc/version-argv workspace] [cc/listing-argv workspace] [cc/listing-argv fresh]
                [cc/probe-argv fresh] [command fresh]]
               execs))
        (is (= "C" (get @probe-env "LC_ALL")))
        (is (not (contains? @probe-env "GH_TOKEN")))
        (is (result/err? (cc/workspace-config-failure (listed no-repo) recorded-clone-url)))))
    (testing "given a repository whose config lists nothing the capsule can write, as one whose
              .git/config is empty and whose remote is in .git/remotes or .git/branches → refused,
              since it sets no origin, and the command did not run"
      (let [[r execs] (run-in recorded {workspace cloned nested no-repo} nested)]
        (is (= [{:key "remote.origin.url"}] (get-in r [:error :data :findings])))
        (is (= [[cc/version-argv workspace] [cc/listing-argv workspace] [cc/listing-argv nested]
                [cc/probe-argv nested]]
               execs))))
    (testing "given git's check stopped by the deadline or an interrupt, or failing for another
              reason, also one whose message quotes the no-repository phrase in a path → refused
              as a repository"
      (doseq [[label probed] [["timed out" timed-out-probe] ["interrupted" interrupted-probe]
                              ["another failure" other-probe-failure] ["the phrase quoted" quoting-probe-failure]
                              ["an error" (result/err :exec-failed "no")]]]
        (let [[r] (run-in recorded {workspace cloned fresh no-repo} {fresh probed} fresh)]
          (is (= [{:key "remote.origin.url"}] (get-in r [:error :data :findings])) label))))
    (testing "given a command that names no workdir, so runs in the capsule's own → the version read
              and one listing, in the workspace, and the command runs"
      (let [[r execs] (run-in recorded {workspace cloned} nil)]
        (is (result/ok? r))
        (is (= [[cc/version-argv workspace] [cc/listing-argv workspace] [command nil]] execs))))
    (testing "given a recorded remote with no workdir → the version read and one listing, where the
              command runs"
      (let [[_ execs] (run-in (recorded-remote-executor) {fresh cloned} fresh)]
        (is (= [[cc/version-argv fresh] [cc/listing-argv fresh] [command fresh]] execs))))))

(deftest ^{:stratum 2} test-each-config-a-credential-must-not-run-with-refuses-the-command
  (testing "given each entry outside the allowlist in a scope the capsule can write → refused, naming its scope and key"
    (doseq [[label planted-entry finding] vectors]
      (let [r (cc/workspace-config-failure (listed (conj cloned planted-entry)) recorded-clone-url)]
        (is (= :workspace-config-refused (get-in r [:error :code])) label)
        (is (= :entries (get-in r [:error :data :reason])) label)
        (is (= [finding] (get-in r [:error :data :findings])) label)
        (is (str/includes? (get-in r [:error :message]) (str (:scope finding) " " (:key finding))) label)))))

(deftest ^{:stratum 2} test-a-refused-key-names-its-url-without-the-userinfo
  (testing "given a refused key whose URL carries user:secret@ → named with ***@, the secret in neither the
            text nor :findings"
    (let [r (cc/workspace-config-failure (listed (conj cloned ["local" "credential.https://user:secret@example.test.helper"
                                                               planted]))
                                         recorded-clone-url)]
      (is (= [{:scope "local" :key "credential.https://***@example.test.helper"}]
             (get-in r [:error :data :findings])))
      (is (str/includes? (get-in r [:error :message]) "local credential.https://***@example.test.helper"))
      (is (not (str/includes? (pr-str r) "secret")) (pr-str r)))))

(deftest ^{:stratum 2} test-a-refusal-never-holds-a-config-value
  (testing "given every refused entry planted with one value → neither the text nor the data holds it"
    (let [r (cc/workspace-config-failure (listed (into cloned (map second vectors))) recorded-clone-url)]
      (is (result/err? r))
      (is (not (str/includes? (pr-str r) planted))))))

(deftest ^{:stratum 2} test-origin-must-be-the-clone-url-set-once
  (let [without-origin (remove #(= "remote.origin.url" (second %)) cloned)
        origin         {:scope "local" :key "remote.origin.url"}]
    (testing "given no origin URL → refused, naming remote.origin.url"
      (is (= [{:key "remote.origin.url"}]
             (get-in (cc/workspace-config-failure (listed without-origin) recorded-clone-url) [:error :data :findings]))))
    (testing "given another URL → refused, without the URL"
      (let [r (cc/workspace-config-failure (listed (conj (vec without-origin) ["local" "remote.origin.url" planted]))
                                           recorded-clone-url)]
        (is (= [origin] (get-in r [:error :data :findings])))
        (is (not (str/includes? (pr-str r) planted)))))
    (testing "given the clone URL and a second URL → refused"
      (is (= [origin] (get-in (cc/workspace-config-failure (listed (conj cloned ["local" "remote.origin.url" planted]))
                                                           recorded-clone-url)
                              [:error :data :findings]))))))

(comment (clojure.test/run-tests 'ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli-capsule-config-test))
