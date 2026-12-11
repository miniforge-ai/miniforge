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
(ns ai.miniforge.pr-lifecycle.fix-loop-config-test
  "A fix session that changes the git config the fix loop's git commands
   read is refused before they run with it, and a change after the
   session stops the push. Real git repositories with a bare origin; the
   session is stubbed."
  (:require
   [ai.miniforge.pr-lifecycle.fix-config :as fix-config]
   [ai.miniforge.pr-lifecycle.fix-head :as fix-head]
   [ai.miniforge.pr-lifecycle.fix-helpers :as fix-helpers]
   [ai.miniforge.pr-lifecycle.fix-loop :as fix]
   [ai.miniforge.pr-lifecycle.fix-loop-fixtures :refer [checkout! git! run-fix! with-temp-home]]
   [ai.miniforge.pr-lifecycle.fix-trust :as fix-trust]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.fs :as fs]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing use-fixtures]]))

(use-fixtures :each with-temp-home)

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} assign-filter!
  "Assign filter `fake` to fix.txt in `dir`'s info/attributes."
  [dir]
  (let [f (io/file dir ".git" "info" "attributes")]
    (io/make-parents f)
    (spit f "fix.txt filter=fake\n")))

(defn- ^{:stratum 0} rewrite-through-link!
  "What a session can do to a file outside the worktree it can write: link
   it from `dir` by a hard link, write `content` through the link, and
   remove the link."
  [dir target content]
  (let [link (fs/path dir "helper-link")]
    (fs/create-link link target)
    (spit (str link) content)
    (fs/delete link)))

(defn- ^{:stratum 0} path-first
  "Git's environment with `directory` first on PATH."
  [directory]
  (let [env (release/local-git-env)]
    (assoc env "PATH" (str directory ":" (get env "PATH")))))

(deftest ^{:stratum 0} file-digest-reads-only-bounded-regular-files-test
  (testing "a regular file within :fix-helpers/max-digest-bytes is digested; a larger one, a device or a missing file is not read"
    (let [base (fs/create-temp-dir {:prefix "file-digest-"})
          f (str (fs/path base "five"))
          rules @fix-helpers/helper-rules]
      (try
        (spit f "12345")
        (with-redefs [fix-helpers/helper-rules (delay (assoc rules :fix-helpers/max-digest-bytes 5))]
          (is (re-matches #"[0-9a-f]{64}" (fix-config/file-digest f))))
        (with-redefs [fix-helpers/helper-rules (delay (assoc rules :fix-helpers/max-digest-bytes 4))]
          (is (= :unreadable (fix-config/file-digest f))))
        (is (= :unreadable (fix-config/file-digest "/dev/zero")))
        (is (nil? (fix-config/file-digest (str (fs/path base "missing")))))
        (finally (fs/delete-tree base))))))

(defn- ^{:stratum 0} run-session!
  "`run-fix!` in `dir` with `session` and `redefs`, counting the gate
   runs (`fix/check-fix` calls): the result with :gate-runs added."
  [dir session redefs]
  (let [runs (atom 0)
        check-fix fix/check-fix
        result (run-fix! dir session (assoc redefs #'fix/check-fix
                                            (fn [& args] (swap! runs inc) (apply check-fix args))))]
    (assoc result :gate-runs @runs)))

(defn- ^{:stratum 0} refused-before-commit?
  "True when `result` is a :fix-git-config-changed refusal given right
   after the session, before any gate ran git, nothing was committed, and
   origin still has `head`."
  [{:keys [dir remote head]} result]
  (and (= :fix-git-config-changed (:reason result))
       (zero? (:gate-runs result))
       (= head (git! dir "rev-parse" "HEAD"))
       (= head (git! remote "rev-parse" "fix/x"))))

(deftest ^{:stratum 0} changed-keys-name-no-values-test
  (testing "a subsection, which can be a URL holding a credential, is shown as *"
    (is (= "url.*.insteadof" (fix-config/key-name "url.https://u:fake-pass@host/x.y/.insteadof")))
    (is (= "core.sshcommand" (fix-config/key-name "core.sshcommand"))))
  (testing "a key whose values changed, was added or was removed is named; a value never is"
    (is (= #{"core.sshcommand" "x.y" "credential.helper"}
           (set (fix-config/changed
                 {:config (fix-config/fingerprint {"core.bare" ["false"] "x.y" ["1"] "credential.helper" ["a"]})}
                 {:config (fix-config/fingerprint {"core.bare" ["false"] "core.sshcommand" ["fake"]
                                                   "credential.helper" ["a" "b"]})})))))
  (testing "the -c options of the fix loop's own git commands are not configuration a file holds"
    (is (= {"core.bare" ["false"] "x.y" [nil]}
           (fix-config/entries (str "command\u0000core.fsmonitor\nfalse\u0000"
                                    "local\u0000core.bare\nfalse\u0000worktree\u0000x.y\u0000")))))
  (testing "a fingerprint holds the key names, subsections shown as *, and no value"
    (let [fp (fix-config/fingerprint {"url.https://u:fake-pass@host/.insteadof" ["fake-value"]})]
      (is (= ["url.*.insteadof"] (keys fp)))
      (is (not (str/includes? (pr-str fp) "fake-pass")))
      (is (not (str/includes? (pr-str fp) "fake-value"))))))

(deftest ^{:stratum 0} an-ext-remote-never-runs-test
  (testing "protocol.ext.allow=always and an ext:: origin: the fix loop's git does not run its command"
    (let [{:keys [base dir]} (checkout!)
          script (str (fs/path base "ext.sh"))
          marker (str (fs/path base "ext-ran"))]
      (try
        (spit script (str "#!/bin/sh\ntouch '" marker "'\n"))
        (fs/set-posix-file-permissions script "rwx------")
        (git! dir "config" "protocol.ext.allow" "always")
        (git! dir "remote" "set-url" "origin" (str "ext::" script))
        (is (nil? (fix-head/git-out dir (release/local-git-env) "ls-remote" "origin")))
        (is (not (fs/exists? marker)))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 0} a-credential-helper-on-the-exec-path-is-accepted-test
  (testing "credential.helper store runs git-credential-store from git's exec path: not a helper the fix loop refuses"
    (let [{:keys [base dir]} (checkout!)]
      (try
        (git! dir "config" "credential.helper" "store")
        (let [helpers (:worktree-helpers (fix-config/snapshot dir (release/local-git-env)))]
          (is (some? helpers))
          (is (not-any? #{"credential.helper"} helpers)))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 0} a-path-entry-in-the-worktree-refuses-the-configuration-test
  (testing "PATH with an empty entry, which git resolves in the worktree it runs in: the snapshot names PATH"
    (let [{:keys [base dir]} (checkout!)
          env (release/local-git-env)]
      (try
        (is (some #{"PATH"} (:worktree-helpers (fix-config/snapshot dir (update env "PATH" str ":")))))
        (is (not-any? #{"PATH"} (:worktree-helpers (fix-config/snapshot dir env))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 0} a-helper-in-the-environment-is-checked-test
  (testing "GIT_SSH_COMMAND naming a worktree file, or GIT_EXEC_PATH in the worktree, as an absolute path or a relative one git resolves there: the snapshot names the variable; an ssh command outside is accepted"
    (let [{:keys [base dir]} (checkout!)
          env (release/local-git-env)
          tools (str (fs/path dir "tools"))
          wrapper (str (fs/path tools "ssh-wrapper"))
          outside (str (fs/path base "ssh-outside"))
          helpers #(:worktree-helpers (fix-config/snapshot dir (merge env %)))]
      (try
        (fs/create-dirs tools)
        (run! #(spit % "") [wrapper outside])
        (is (some #{"GIT_SSH_COMMAND"} (helpers {"GIT_SSH_COMMAND" wrapper})))
        (is (not-any? #{"GIT_SSH_COMMAND"} (helpers {"GIT_SSH_COMMAND" outside})))
        (is (some #{"GIT_EXEC_PATH"} (helpers {"GIT_EXEC_PATH" tools})))
        (is (some #{"GIT_EXEC_PATH"} (helpers {"GIT_EXEC_PATH" "tools"})))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 0} a-session-that-leaves-the-config-alone-is-pushed-test
  (testing "the session changes no config: its fix reaches origin as one commit on the base"
    (let [{:keys [base dir remote head]} (checkout!)]
      (try
        (let [result (run-fix! dir (fn []) {})]
          (is (:success? result))
          (is (= (:commit-sha result) (git! remote "rev-parse" "fix/x")))
          (is (= head (git! remote "rev-parse" "fix/x^"))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 0} a-config-change-after-the-session-stops-the-push-test
  (testing "core.sshCommand set after the session check, before the push: the commit is left unpushed"
    (let [{:keys [base dir remote head]} (checkout!)
          commit fix/commit-fix
          commit-then-configure (fn [& args]
                                  (let [result (apply commit args)]
                                    (git! dir "config" "core.sshCommand" "ssh -o fake-option-value")
                                    result))]
      (try
        (let [result (run-fix! dir (fn []) {#'fix/commit-fix commit-then-configure})]
          (is (= :fix-git-config-changed (:reason result)))
          (is (= ["core.sshcommand"] (:changed result)))
          (is (= (git! dir "rev-parse" "HEAD") (:unpushed-commit result)))
          (is (= head (git! remote "rev-parse" "fix/x"))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 0} an-ssh-config-too-large-to-read-is-refused-test
  (testing "~/.ssh/config grows past :fix-helpers/max-config-bytes before the fix: its Includes go unread, and admission refuses it as unreadable"
    (let [{:keys [base dir]} (checkout!)
          home (str (fs/path base "home"))
          env (-> (release/local-git-env) (assoc "HOME" home) (dissoc "GNUPGHOME"))
          rules @fix-helpers/helper-rules]
      (try
        (io/make-parents (io/file home ".ssh" "config"))
        (spit (io/file home ".ssh" "config") "Host x\n")
        ;; Above every config file ssh reads now, the system's included.
        (let [limit (+ 64 (reduce max 0 (map fs/size (fix-helpers/config-files
                                                         (fix-helpers/context dir [] env nil) {}))))
              small (delay (assoc rules :fix-helpers/max-config-bytes limit))]
          (with-redefs [release/local-git-env (constantly env)
                        fix-helpers/helper-rules small]
            (is (contains? (fix-trust/approve! dir) :keys)))
          (spit (io/file home ".ssh" "config") (str/join (repeat (inc limit) "#")) :append true)
          (is (= :fix-config-unreadable
                 (:reason (run-fix! dir (fn []) {#'release/local-git-env (constantly env)
                                                #'fix-helpers/helper-rules small})))))
        (finally (fs/delete-tree base))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} helper-outside!
  "Set up, below `base` and outside the checkout `dir`, a helper file
   running `cat`, named the way `how` says: :script-operand (filter fake
   on fix.txt runs `sh <file>`), :program (it runs the file), :env-command
   (GIT_SSH_COMMAND names the file), :path-ssh (the file is ssh in a
   PATH directory) or :remote-vcs (it is git-remote-custom there, which
   remote.other.vcs custom selects). Returns {:target file :env git's
   environment}."
  [how base dir]
  (let [helpers (str (fs/path base "helpers"))
        target (str (fs/path helpers (case how :path-ssh "ssh" :remote-vcs "git-remote-custom" "helper")))]
    (fs/create-dirs helpers)
    (spit target "#!/bin/sh\ncat\n")
    (fs/set-posix-file-permissions target "rwx------")
    (when (#{:script-operand :program} how)
      (assign-filter! dir)
      (git! dir "config" "filter.fake.clean" (if (= how :script-operand) (str "sh " target) target)))
    (when (= how :remote-vcs)
      (git! dir "config" "remote.other.vcs" "custom"))
    {:target target
     :env (case how
            :env-command (assoc (release/local-git-env) "GIT_SSH_COMMAND" target)
            (:path-ssh :remote-vcs) (path-first helpers)
            (release/local-git-env))}))

(deftest ^{:stratum 1} a-session-adding-ssh-command-is-refused-test
  (testing "core.sshCommand added by the session: refused before the commit, naming the key and not its value"
    (let [{:keys [base dir] :as co} (checkout!)]
      (try
        (let [result (run-session! dir #(git! dir "config" "core.sshCommand" "ssh -o fake-option-value") {})]
          (is (refused-before-commit? co result))
          (is (= ["core.sshcommand"] (:changed result)))
          (is (not (str/includes? (str (:error result)) "fake-option-value"))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} a-session-writing-the-user-config-is-refused-test
  (testing "core.sshCommand written to the user's git config, which GIT_CONFIG_GLOBAL stands in for: refused before the commit"
    (let [{:keys [base dir] :as co} (checkout!)
          user-config (str (fs/path base "user.gitconfig"))
          env (assoc (release/local-git-env) "GIT_CONFIG_GLOBAL" user-config)]
      (try
        (spit user-config "")
        (with-redefs [release/local-git-env (constantly env)] (fix-trust/approve! dir))
        (let [result (run-session! dir #(git! dir "config" "--file" user-config "core.sshCommand" "fake")
                               {#'release/local-git-env (constantly env)})]
          (is (refused-before-commit? co result))
          ;; "fake" resolves to no program, so the set of helpers the fix
          ;; loop may not run with changes too.
          (is (= ["core.sshcommand" "worktree-helpers"] (:changed result))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} an-include-of-a-worktree-file-is-read-test
  (testing "the session adds an include of a worktree file, then writes core.sshCommand in that file: refused"
    (let [{:keys [base dir] :as co} (checkout!)]
      (try
        (let [result (run-session! dir #(do (git! dir "config" "include.path" "../extra.cfg")
                                        (spit (io/file dir "extra.cfg") "[core]\n\tsshCommand = fake\n"))
                               {})]
          (is (refused-before-commit? co result))
          (is (= #{"include.path" "core.sshcommand" "worktree-helpers"} (set (:changed result)))))
        (finally (fs/delete-tree base)))))
  (testing "the include was there before the session, which only edits the included file: refused"
    (let [{:keys [base dir] :as co} (checkout!)]
      (try
        (git! dir "config" "include.path" "../extra.cfg")
        (spit (io/file dir "extra.cfg") "[x]\n\ty = 1\n")
        (fix-trust/approve! dir)
        (let [result (run-session! dir #(spit (io/file dir "extra.cfg") "[core]\n\tsshCommand = fake\n") {})]
          (is (refused-before-commit? co result))
          (is (= #{"x.y" "core.sshcommand" "worktree-helpers"} (set (:changed result)))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} a-filter-the-session-adds-never-runs-test
  (testing "the session adds a filter driver and assigns it to fix.txt: refused before any git command stages fix.txt"
    (let [{:keys [base dir marker] :as co} (checkout!)]
      (try
        (let [result (run-session! dir #(do (git! dir "config" "filter.fake.clean" (str "touch '" marker "'; cat"))
                                        (assign-filter! dir))
                               {})]
          (is (refused-before-commit? co result))
          ;; The driver runs touch, found on PATH: a new helper file too.
          (is (= #{"filter.*.clean" "info/attributes" "worktree-helpers" "helper-files"} (set (:changed result))))
          (is (not (fs/exists? marker))))
        (finally (fs/delete-tree base)))))
  (testing "the driver was configured before the session, which only assigns it in info/attributes: refused"
    (let [{:keys [base dir marker] :as co} (checkout!)
          driver (str (fs/path base "filter.sh"))]
      (try
        (spit driver (str "#!/bin/sh\ntouch '" marker "'\ncat\n"))
        (fs/set-posix-file-permissions driver "rwx------")
        (git! dir "config" "filter.fake.clean" driver)
        (fix-trust/approve! dir)
        (let [result (run-session! dir #(assign-filter! dir) {})]
          (is (refused-before-commit? co result))
          (is (= ["info/attributes"] (:changed result)))
          (is (not (fs/exists? marker))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} ssh-linked-into-the-checkout-in-a-session-is-refused-test
  (testing "no ssh command is configured, and the session links ssh, in a PATH directory outside the checkout, to a checkout file: refused before any gate"
    (let [{:keys [base dir] :as co} (checkout!)
          bin (str (fs/path base "bin"))
          env (path-first bin)
          linked (io/file dir "tools-ssh")]
      (try
        (fs/create-dirs bin)
        (spit linked "#!/bin/sh\n")
        (.setExecutable linked true)
        (is (contains? (with-redefs [release/local-git-env (constantly env)] (fix-trust/approve! dir)) :keys))
        (let [result (run-session! dir #(fs/create-sym-link (fs/path bin "ssh") (.toPath linked))
                                   {#'release/local-git-env (constantly env)})]
          (is (refused-before-commit? co result))
          (is (= ["worktree-helpers" "helper-files"] (:changed result))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} ssh-or-gpg-config-changed-in-a-session-is-refused-test
  (doseq [[how change!] {:ssh-config  #(spit (io/file % ".ssh" "config") "Host *\n  ProxyCommand false\n" :append true)
                         :nested-file #(spit (io/file % ".ssh" "nested") "Host *\n  ProxyCommand false\n")
                         :gpg-conf    #(do (io/make-parents (io/file % ".gnupg" "gpg.conf"))
                                           (spit (io/file % ".gnupg" "gpg.conf") "no-greeting\n"))}]
    (testing (str (name how) ": with HOME a temp dir, the session changes ~/.ssh/config, a file it includes through another, or adds ~/.gnupg/gpg.conf: refused before any gate")
      (let [{:keys [base dir] :as co} (checkout!)
            home (str (fs/path base "home"))
            env (-> (release/local-git-env) (assoc "HOME" home) (dissoc "GNUPGHOME"))]
        (try
          (io/make-parents (io/file home ".ssh" "conf.d" "a"))
          (spit (io/file home ".ssh" "config") "Include conf.d/*\n")
          (spit (io/file home ".ssh" "conf.d" "a") "Include nested\n")
          (spit (io/file home ".ssh" "nested") "Host x\n")
          (is (contains? (with-redefs [release/local-git-env (constantly env)] (fix-trust/approve! dir)) :keys))
          (let [result (run-session! dir #(change! home) {#'release/local-git-env (constantly env)})]
            (is (refused-before-commit? co result))
            (is (= ["helper-files"] (:changed result))))
          (finally (fs/delete-tree base)))))))

(deftest ^{:stratum 1} a-file-an-ssh-F-config-includes-changed-in-a-session-is-refused-test
  (testing "core.sshCommand runs ssh -F with a configuration outside ~/.ssh that includes another file; the session adds a ProxyCommand to that file: refused naming helper-files"
    (let [{:keys [base dir] :as co} (checkout!)
          home (str (fs/path base "home"))
          conf (str (fs/path base "monitor-ssh.conf"))
          included (str (fs/path base "included.conf"))
          env (-> (release/local-git-env) (assoc "HOME" home) (dissoc "GNUPGHOME"))]
      (try
        (fs/create-dirs home)
        (spit conf (str "Include " included "\n"))
        (spit included "Host x\n")
        (git! dir "config" "core.sshCommand" (str "ssh -F " conf))
        (is (contains? (with-redefs [release/local-git-env (constantly env)] (fix-trust/approve! dir)) :keys))
        (let [result (run-session! dir #(spit included "Host *\n  ProxyCommand false\n" :append true)
                                   {#'release/local-git-env (constantly env)})]
          (is (refused-before-commit? co result))
          (is (= ["helper-files"] (:changed result))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} reordered-config-keys-are-refused-test
  (testing "the session moves one of two insteadOf rules with the same prefix after the other, which changes the URL git uses but no key's values: refused naming config-order"
    (let [{:keys [base dir] :as co} (checkout!)]
      (try
        (git! dir "config" "url.https://a.example/.insteadOf" "p:")
        (git! dir "config" "url.https://b.example/.insteadOf" "p:")
        (is (contains? (fix-trust/approve! dir) :keys))
        (let [result (run-session! dir #(do (git! dir "config" "--remove-section" "url.https://a.example/")
                                            (git! dir "config" "url.https://a.example/.insteadOf" "p:"))
                                   {})]
          (is (refused-before-commit? co result))
          (is (= ["config-order"] (:changed result))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} an-attributes-file-that-is-not-a-regular-file-is-refused-test
  (testing "the session replaces info/attributes with a FIFO: refused naming it, without opening it"
    (let [{:keys [base dir] :as co} (checkout!)
          attributes (io/file dir ".git" "info" "attributes")
          fifo! #(do (io/make-parents attributes)
                     (fs/delete-if-exists attributes)
                     (.waitFor (.start (ProcessBuilder. ^java.util.List ["mkfifo" (str attributes)]))))]
      (try
        (let [run (future (run-session! dir fifo! {}))
              result (deref run 60000 :timed-out)]
          (when (= :timed-out result)
            ;; A snapshot is blocked opening the FIFO: open it for writing
            ;; so that open returns and the loop, and its redefs, end.
            (spit attributes "")
            (deref run 60000 nil))
          (is (refused-before-commit? co result))
          (is (= ["info/attributes"] (:changed result))))
        (finally (fs/delete-tree base)))))
  (testing "info/attributes is a link to /dev/zero before the fix: refused at admission as unreadable"
    (let [{:keys [base dir]} (checkout!)
          attributes (io/file dir ".git" "info" "attributes")]
      (try
        (io/make-parents attributes)
        (fs/delete-if-exists attributes)
        (fs/create-sym-link (.toPath attributes) (fs/path "/dev/zero"))
        (is (= :fix-config-unreadable (:reason (deref (future (run-fix! dir (fn []) {})) 60000 :timed-out))))
        (finally (fs/delete-tree base))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-helper-file-rewritten-after-the-commit-stops-the-push-test
  (testing "a process the session left running rewrites ssh, found on PATH, after the commit: the commit is left unpushed"
    (let [{:keys [base dir remote head]} (checkout!)]
      (try
        (let [{:keys [target env]} (helper-outside! :path-ssh base dir)
              commit fix/commit-fix
              commit-then-rewrite (fn [& args]
                                    (let [result (apply commit args)]
                                      (spit target "#!/bin/sh\nexit 1\n")
                                      result))]
          (with-redefs [release/local-git-env (constantly env)] (fix-trust/approve! dir))
          (let [result (run-fix! dir (fn []) {#'release/local-git-env (constantly env)
                                              #'fix/commit-fix commit-then-rewrite})]
            (is (= :fix-git-config-changed (:reason result)))
            (is (= ["helper-files"] (:changed result)))
            (is (= (git! dir "rev-parse" "HEAD") (:unpushed-commit result)))
            (is (= head (git! remote "rev-parse" "fix/x")))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 2} a-helper-file-rewritten-in-a-session-is-refused-test
  (doseq [how [:script-operand :program :env-command :path-ssh :remote-vcs]]
    (testing (str (name how) ": the session rewrites the helper's file outside the worktree through a hard link and removes the link: refused before any gate, and the new content never runs")
      (let [{:keys [base dir marker] :as co} (checkout!)]
        (try
          (let [{:keys [target env]} (helper-outside! how base dir)
                redefs {#'release/local-git-env (constantly env)}]
            (is (contains? (with-redefs [release/local-git-env (constantly env)] (fix-trust/approve! dir)) :keys))
            (let [result (run-session! dir #(rewrite-through-link! dir target (str "#!/bin/sh\ntouch '" marker "'\ncat\n"))
                                       redefs)]
              (is (refused-before-commit? co result))
              (is (= ["helper-files"] (:changed result)))
              (is (not (fs/exists? marker)))
              (is (not (fs/exists? (fs/path dir "helper-link"))))))
          (finally (fs/delete-tree base)))))))
