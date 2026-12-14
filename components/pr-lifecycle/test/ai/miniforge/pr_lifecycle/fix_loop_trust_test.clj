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
(ns ai.miniforge.pr-lifecycle.fix-loop-trust-test
  "A fix loop starts only in a worktree that is not quarantined and has
   an approved git configuration, both checked before any git command,
   and whose configuration is the approved one, checked before any git
   command that can run a program the configuration names. Nothing in
   the fix path approves one. A refusal the operator must inspect
   quarantines the worktree until they approve it. The config a new PR
   monitor is created on is the approved one; a restarted monitor
   approves nothing. A program key that runs a file in the checkout is
   refused at approval and at admission. A change in a session is found before HEAD is
   read again; a change after the session check stops the fix before
   staging and before the commit; and the user's attributes file is part
   of the configuration. Real git
   repositories with a bare origin; the session is stubbed; the miniforge
   home is a temp dir."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.pr-lifecycle.fix-loop :as fix]
   [ai.miniforge.pr-lifecycle.fix-head :as fix-head]
   [ai.miniforge.pr-lifecycle.fix-helpers :as fix-helpers]
   [ai.miniforge.pr-lifecycle.fix-loop-fixtures :refer [checkout! git! git-commands run-fix! unapproved-checkout!
                                                         with-temp-home]]
   [ai.miniforge.pr-lifecycle.fix-stage :as fix-stage]
   [ai.miniforge.pr-lifecycle.fix-trust :as fix-trust]
   [ai.miniforge.pr-lifecycle.monitor-state :as monitor-state]
   [ai.miniforge.pr-lifecycle.pr-poller :as poller]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.fs :as fs]
   [babashka.process :as process]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing use-fixtures]]))

(use-fixtures :each with-temp-home)

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} unreachable-origin
  "An ssh URL for origin: ls-remote then runs core.sshCommand."
  "ssh://git@example.invalid/fake.git")

(defn- ^{:stratum 0} touching-ssh-command
  "A core.sshCommand that only creates `marker`."
  [marker]
  (str "sh -c \"touch '" marker "'\" --"))

(defn- ^{:stratum 0} unchanged?
  "True when the checkout and origin are both still at `head`."
  [{:keys [dir remote head]}]
  (and (= head (git! dir "rev-parse" "HEAD"))
       (= head (git! remote "rev-parse" "fix/x"))))

(defn- ^{:stratum 0} approved-file
  "The file holding `dir`'s approved configuration record."
  [dir]
  (fs/file (fix-trust/state-file (fix-trust/canonical-path dir) fix-trust/approved-file-name)))

(defn- ^{:stratum 0} start-monitor!
  "Create a PR monitor on `dir` for repo fake/repo, as `mf pr monitor`
   does at each start."
  [dir]
  (monitor-state/create-monitor {:worktree-path dir :repo-slug "fake/repo"}))

(defn- ^{:stratum 0} save-state!
  "Save a watermark for fake/repo, as a running monitor does: its repo
   then has saved state, so a later start is a restart."
  []
  (poller/save-watermarks! (poller/advance-watermark (poller/empty-watermarks "fake/repo")
                                                     1 "2026-12-01T00:00:00Z")))

(defn- ^{:stratum 0} counting
  "`f`, counting its calls in `calls`."
  [f calls]
  (fn [& args]
    (swap! calls inc)
    (apply f args)))

(defn- ^{:stratum 0} then-configure
  "`f`, then core.sshCommand set in `dir`: what a process the session
   left running could do while that step runs."
  [f dir]
  (fn [& args]
    (let [result (apply f args)]
      (git! dir "config" "core.sshCommand" "fake")
      result)))

(deftest ^{:stratum 0} a-quarantined-worktree-runs-no-fix-until-approved-test
  (testing "a session that commits quarantines the worktree; a reset branch is not enough, an approval is"
    (let [{:keys [base dir remote head]} (checkout!)
          sessions (atom 0)
          session #(swap! sessions inc)
          committing #(do (session)
                          (spit (io/file dir "extra.txt") "extra\n")
                          (git! dir "add" "extra.txt")
                          (git! dir "commit" "-q" "-m" "session"))]
      (try
        (is (= :fix-head-moved (:reason (run-fix! dir committing {}))))
        (git! dir "reset" "-q" "--hard" head)
        (fs/delete (fs/path dir "fix.txt"))
        (is (= :fix-quarantined (:reason (run-fix! dir session {}))))
        (is (= 1 @sessions))
        (is (= :fix-head-moved (get-in (fix-trust/approve! dir) [:cleared :reason])))
        (let [result (run-fix! dir session {})]
          (is (:success? result))
          (is (= 2 @sessions))
          (is (= (:commit-sha result) (git! remote "rev-parse" "fix/x"))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 0} an-approved-fsmonitor-never-runs-test
  (testing "core.fsmonitor names a program in the approved config: the fix commits and pushes, and it never runs"
    (let [{:keys [base dir remote marker]} (checkout!)
          hook (str (fs/path base "fsmonitor"))]
      (try
        (spit hook (str "#!/bin/sh\ntouch '" marker "'\nexit 1\n"))
        (fs/set-posix-file-permissions hook "rwx------")
        (git! dir "config" "core.fsmonitor" hook)
        (fix-trust/approve! dir)
        (let [result (run-fix! dir (fn []) {})]
          (is (:success? result))
          (is (= (:commit-sha result) (git! remote "rev-parse" "fix/x"))))
        (is (not (fs/exists? marker)))
        (testing "git status without the override runs it: the check above can fail"
          (process/sh {:dir dir :env (release/local-git-env)} "git" "status" "--porcelain")
          (is (fs/exists? marker)))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 0} a-helper-outside-the-checkout-is-accepted-test
  (testing "filter.lfs.process runs git-lfs filter-process, found on PATH outside the checkout: approved and listed with its value, and the fix is pushed"
    (let [{:keys [base dir remote]} (unapproved-checkout!)
          bin (str (fs/path base "bin"))
          global (str (fs/path base "global.gitconfig"))
          ;; Neither the user's nor the system's config: a CI runner's
          ;; global git-lfs install sets filter.lfs.process too, and the
          ;; listing would show its value twice.
          env (-> (release/local-git-env)
                  (update "PATH" #(str bin ":" %))
                  (assoc "GIT_CONFIG_GLOBAL" global "GIT_CONFIG_NOSYSTEM" "1"))]
      (try
        (spit global "")
        (fs/create-dirs bin)
        (spit (str (fs/path bin "git-lfs")) "#!/bin/sh\nexit 1\n")
        (.setExecutable (io/file bin "git-lfs") true)
        (git! dir "config" "filter.lfs.process" "git-lfs filter-process")
        (with-redefs [release/local-git-env (constantly env)]
          (is (= ["git-lfs filter-process"]
                 (get-in (fix-trust/approve! dir) [:helpers "filter.lfs.process"])))
          (let [result (run-fix! dir (fn []) {})]
            (is (:success? result))
            (is (= (:commit-sha result) (git! remote "rev-parse" "fix/x")))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 0} a-changed-helper-is-refused-under-truncated-printing-test
  (testing "*print-length* 1 at approval and at admission: a changed core.sshCommand still differs from the approved one"
    (let [{:keys [base dir]} (unapproved-checkout!)
          [before after] (map #(str (fs/path base %)) ["ssh-a" "ssh-b"])]
      (try
        (run! #(spit % "") [before after])
        (binding [*print-length* 1 *print-level* 1]
          (git! dir "config" "core.sshCommand" before)
          (is (:keys (fix-trust/approve! dir)))
          (git! dir "config" "core.sshCommand" after)
          (let [result (run-fix! dir (fn []) {})]
            (is (= :fix-git-config-changed (:reason result)))
            ;; The key itself, not only the digest of the files it names.
            (is (some #{"core.sshcommand"} (:changed result)))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 0} ext-selected-by-a-vcs-or-a-rewrite-is-refused-test
  (doseq [[how url config] [[:vcs identity [["remote.origin.vcs" "ext"]]]
                            [:rewrite #(str "zzt::" %) [["url.ex.insteadOf" "zz"]]]]]
    (testing (str (name how) ": with protocol.ext.allow=always, origin reaches git-remote-ext, which runs its URL as a command, through its vcs or an insteadOf rule that joins it into ext::: refused at approval and at admission, naming git-remote-ext; the command never runs")
      (let [{:keys [base dir marker]} (unapproved-checkout!)
            script (str (fs/path base "ext.sh"))]
        (try
          (spit script (str "#!/bin/sh\ntouch '" marker "'\n"))
          (fs/set-posix-file-permissions script "rwx------")
          (git! dir "config" "protocol.ext.allow" "always")
          (git! dir "remote" "set-url" "origin" (url script))
          (doseq [[k v] config] (git! dir "config" k v))
          (let [refused (fix-trust/approve! dir)]
            (is (anomaly/anomaly? refused))
            (is (= ["git-remote-ext"] (get-in refused [:anomaly/data :keys]))))
          (fix-trust/adopt! dir)
          (let [result (run-fix! dir (fn []) {})]
            (is (= :fix-helper-in-worktree (:reason result)))
            (is (= ["git-remote-ext"] (:keys result))))
          (is (not (fs/exists? marker)))
          (finally (fs/delete-tree base)))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} a-poisoned-config-stops-the-next-loop-before-ls-remote-test
  (testing "a session points origin at an ssh URL and sets a core.sshCommand; no later loop runs it"
    (let [{:keys [base dir marker]} (checkout!)
          poison #(do (git! dir "remote" "set-url" "origin" unreachable-origin)
                      (git! dir "config" "core.sshCommand" (touching-ssh-command marker)))]
      (try
        (is (= :fix-git-config-changed (:reason (run-fix! dir poison {}))))
        (is (not (fs/exists? marker)))
        (testing "the next loop is refused as quarantined, before any git command"
          (let [[result commands] (git-commands #(run-fix! dir (fn []) {}))]
            (is (= :fix-quarantined (:reason result)))
            (is (= [] commands)))
          (is (not (fs/exists? marker))))
        (testing "the quarantine record deleted by hand: refused, the config is not the approved one"
          (fs/delete (fix-trust/state-file (fix-trust/canonical-path dir) fix-trust/quarantine-file-name))
          (is (= :fix-git-config-changed (:reason (run-fix! dir (fn []) {}))))
          (is (not (fs/exists? marker))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} a-fix-with-no-approved-config-is-refused-test
  (testing "no approved record: refused before any git, naming the approve command and the checkout, and none is written"
    (let [{:keys [base dir]} (unapproved-checkout!)
          sessions (atom 0)]
      (try
        (let [[result commands] (git-commands #(run-fix! dir (fn [] (swap! sessions inc)) {}))]
          (is (= :fix-config-unverified (:reason result)))
          (is (= [] commands))
          (is (str/includes? (str (:error result)) (str "mf pr monitor --approve-config --repo " dir))))
        (is (zero? @sessions))
        (is (not (fs/exists? (approved-file dir))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} a-helper-running-a-checkout-file-is-refused-test
  (testing "filter.x.clean runs sh scripts/filter.sh: refused at approval and at admission, naming the key and not the value; the script never runs"
    (let [{:keys [base dir marker]} (unapproved-checkout!)]
      (try
        (io/make-parents (io/file dir "scripts" "filter.sh"))
        (spit (io/file dir "scripts" "filter.sh") (str "touch '" marker "'\ncat\n"))
        (io/make-parents (io/file dir ".git" "info" "attributes"))
        (spit (io/file dir ".git" "info" "attributes") "fix.txt filter=x\n")
        (git! dir "config" "filter.x.clean" "sh scripts/filter.sh")
        (let [refused (fix-trust/approve! dir)]
          (is (anomaly/anomaly? refused))
          (is (str/includes? (str (:anomaly/message refused)) "filter.*.clean"))
          (is (not (str/includes? (str (:anomaly/message refused)) "scripts/filter.sh"))))
        (is (not (fs/exists? (approved-file dir))))
        (fix-trust/adopt! dir)
        (let [result (run-fix! dir (fn []) {})]
          (is (= :fix-helper-in-worktree (:reason result)))
          (is (= ["filter.*.clean"] (:keys result))))
        (is (not (fs/exists? marker)))
        (finally (fs/delete-tree base)))))
  (doseq [command ["sh %f" "sh -s /dev/null"]]
    (testing (str "filter.run.clean runs " command ", which runs the file git gives it: refused at approval and at admission; the file never runs")
      (let [{:keys [base dir marker]} (unapproved-checkout!)]
        (try
          (spit (io/file dir "fix.txt") (str "touch '" marker "'\n"))
          (io/make-parents (io/file dir ".git" "info" "attributes"))
          (spit (io/file dir ".git" "info" "attributes") "fix.txt filter=run\n")
          (git! dir "config" "filter.run.clean" command)
          (is (anomaly/anomaly? (fix-trust/approve! dir)))
          (is (not (fs/exists? (approved-file dir))))
          (fix-trust/adopt! dir)
          (let [result (run-fix! dir (fn []) {})]
            (is (= :fix-helper-in-worktree (:reason result)))
            (is (= ["filter.*.clean"] (:keys result))))
          (is (not (fs/exists? marker)))
          (finally (fs/delete-tree base)))))))

(deftest ^{:stratum 1} a-helper-too-large-to-digest-is-refused-test
  (testing "a helper git runs, such as ssh, is larger than :fix-helpers/max-digest-bytes: approval and admission refuse it as unreadable, since a session could rewrite it without changing its digest"
    (let [{:keys [base dir]} (unapproved-checkout!)
          rules @fix-helpers/helper-rules
          small (delay (assoc rules :fix-helpers/max-digest-bytes 4))]
      (try
        (with-redefs [fix-helpers/helper-rules small]
          (is (anomaly/anomaly? (fix-trust/approve! dir)))
          (is (not (fs/exists? (approved-file dir)))))
        (is (contains? (fix-trust/approve! dir) :keys))
        (is (= :fix-config-unreadable (:reason (run-fix! dir (fn []) {#'fix-helpers/helper-rules small}))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} ssh-linked-into-the-checkout-is-refused-test
  (doseq [[program config] [["ssh" nil] ["git-remote-custom" ["remote.other.vcs" "custom"]]
                            ["git-remote-SSH" ["remote.other.url" "SSH://example.com/r"]]]]
    (testing (str program ", which git runs by name (no ssh command is configured, or remote.other's vcs or URL selects it), in a PATH directory outside the checkout links to a checkout file: refused at approval and at admission, naming it; the file never runs")
      (let [{:keys [base dir marker]} (unapproved-checkout!)
            bin (str (fs/path base "bin"))
            linked (io/file dir (str "tools-" program))
            env (assoc (release/local-git-env) "PATH" (str bin ":" (System/getenv "PATH")))]
        (try
          (when config (apply git! dir "config" config))
          (fs/create-dirs bin)
          (spit linked (str "#!/bin/sh\ntouch '" marker "'\n"))
          (.setExecutable linked true)
          (fs/create-sym-link (fs/path bin program) (.toPath linked))
          (with-redefs [release/local-git-env (constantly env)]
            (let [refused (fix-trust/approve! dir)]
              (is (anomaly/anomaly? refused))
              (is (= [program] (get-in refused [:anomaly/data :keys]))))
            (is (not (fs/exists? (approved-file dir))))
            (fix-trust/adopt! dir))
          (let [result (run-fix! dir (fn []) {#'release/local-git-env (constantly env)})]
            (is (= :fix-helper-in-worktree (:reason result)))
            (is (= [program] (:keys result))))
          (is (not (fs/exists? marker)))
          (finally (fs/delete-tree base)))))))

(deftest ^{:stratum 1} a-new-monitor-approves-the-config-it-starts-on-test
  (testing "a monitor with no saved state approves its checkout's config; a change after it is refused before ls-remote, also after another new monitor starts there"
    (let [{:keys [base dir marker]} (unapproved-checkout!)]
      (try
        (start-monitor! dir)
        (is (fs/exists? (approved-file dir)))
        (git! dir "remote" "set-url" "origin" unreachable-origin)
        (git! dir "config" "core.sshCommand" (touching-ssh-command marker))
        (start-monitor! dir)
        (is (= :fix-git-config-changed (:reason (run-fix! dir (fn []) {}))))
        (is (not (fs/exists? marker)))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} a-restarted-monitor-approves-nothing-test
  (testing "a monitor restarted on a repo with saved state and no approved record: none is written, and its fix is refused before any git"
    (let [{:keys [base dir marker]} (unapproved-checkout!)]
      (try
        (save-state!)
        (git! dir "remote" "set-url" "origin" unreachable-origin)
        (git! dir "config" "core.sshCommand" (touching-ssh-command marker))
        (start-monitor! dir)
        (is (not (fs/exists? (approved-file dir))))
        (let [[result commands] (git-commands #(run-fix! dir (fn []) {}))]
          (is (= :fix-config-unverified (:reason result)))
          (is (= [] commands)))
        (is (not (fs/exists? marker)))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} the-config-is-compared-before-head-is-read-test
  (testing "a session changes the config: refused without reading HEAD again"
    (let [{:keys [base dir]} (checkout!)
          reads (atom 0)]
      (try
        (is (= :fix-git-config-changed
               (:reason (run-fix! dir #(git! dir "config" "core.sshCommand" "fake")
                                  {#'fix-head/state (counting fix-head/state reads)}))))
        (is (= 1 @reads))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} a-config-change-before-staging-stops-the-fix-test
  (testing "core.sshCommand set while check-fix runs: nothing is staged, committed or pushed"
    (let [{:keys [base dir] :as co} (checkout!)
          stages (atom 0)]
      (try
        (let [result (run-fix! dir (fn []) {#'fix/check-fix (then-configure fix/check-fix dir)
                                            #'fix-stage/stage-files! (counting fix-stage/stage-files! stages)})]
          (is (= :fix-git-config-changed (:reason result)))
          (is (= ["core.sshcommand" "worktree-helpers"] (:changed result)))
          (is (zero? @stages))
          (is (unchanged? co)))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} a-config-change-before-the-commit-stops-the-fix-test
  (testing "core.sshCommand set while the fix is staged: no commit, the staged index discarded"
    (let [{:keys [base dir] :as co} (checkout!)
          commits (atom 0)]
      (try
        (let [result (run-fix! dir (fn []) {#'fix-stage/stage-files! (then-configure fix-stage/stage-files! dir)
                                            #'release/commit-changes! (counting release/commit-changes! commits)})]
          (is (= :fix-git-config-changed (:reason result)))
          (is (zero? @commits))
          (is (not (fs/exists? (fs/path dir ".git" "index.lock"))))
          (is (unchanged? co)))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} a-session-editing-the-user-attributes-file-is-refused-test
  (testing "the file core.attributesFile names: refused before the commit"
    (let [{:keys [base dir] :as co} (checkout!)
          attributes (str (fs/path base "attributes"))]
      (try
        (spit attributes "")
        (git! dir "config" "core.attributesFile" attributes)
        (fix-trust/approve! dir)
        (let [result (run-fix! dir #(spit attributes "fix.txt filter=fake\n") {})]
          (is (= :fix-git-config-changed (:reason result)))
          (is (= ["attributes-file"] (:changed result)))
          (is (unchanged? co)))
        (finally (fs/delete-tree base)))))
  (testing "core.attributesFile unset: $XDG_CONFIG_HOME/git/attributes, refused before the commit"
    (let [{:keys [base dir] :as co} (checkout!)
          attributes (io/file base "xdg" "git" "attributes")
          user-config (str (fs/path base "user.gitconfig"))
          env (assoc (release/local-git-env)
                     "XDG_CONFIG_HOME" (str (fs/path base "xdg"))
                     "GIT_CONFIG_GLOBAL" user-config
                     "GIT_CONFIG_NOSYSTEM" "1")]
      (try
        (spit user-config "")
        (with-redefs [release/local-git-env (constantly env)] (fix-trust/approve! dir))
        (let [result (run-fix! dir #(do (io/make-parents attributes)
                                        (spit attributes "fix.txt filter=fake\n"))
                               {#'release/local-git-env (constantly env)})]
          (is (= :fix-git-config-changed (:reason result)))
          (is (= ["attributes-file"] (:changed result)))
          (is (unchanged? co)))
        (finally (fs/delete-tree base))))))
