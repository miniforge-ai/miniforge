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
(ns ai.miniforge.pr-lifecycle.fix-gate-integration-test
  "The gate against real git: the fix loop's git commands run under its
   triple, a program the config plants does not run, a config that would
   move a command elsewhere is refused, a partial clone's missing object
   is not fetched, a signer runs for no fetch or push, a signer reads the
   gpg home the gate checks, where gpg 2.4 or later is on PATH, and the
   gate judges the worktree whatever the process defaults bind. Project
   tests: each builds real repositories, which takes longer than a brick
   test may."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.git-repo-fixtures :refer [branch git! marker-script! pushed-repo! repo!]]
   [ai.miniforge.pr-lifecycle.bounded-git :as bounded-git]
   [ai.miniforge.pr-lifecycle.fix-gate :as sut]
   [babashka.fs :as fs]
   [babashka.process :as process]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} host-env
  "The environment the gate is given: PATH with base/bin first, then git's
   own directory and the system's, HOME at `base`, a global config that
   allows the file transport, and no system config."
  [base]
  (spit (str (fs/path base "global.gitconfig")) "[protocol \"file\"]\n\tallow = always\n")
  {"PATH" (str base "/bin:" (fs/parent (fs/which "git")) ":/usr/bin:/bin") "HOME" (str base)
   "GIT_CONFIG_GLOBAL" (str (fs/path base "global.gitconfig")) "GIT_CONFIG_NOSYSTEM" "1"})

(defn ^{:stratum 0} run
  "`git <args> <cmd>` in `dir` under the gate's triple's :args and :env,
   with `opts` (:in); returns {:exit :out :err}. Throws, starting no git,
   when the triple lacks :args or :env, as the :data of a refusal does:
   without them git would run with the host's environment and no pins."
  ([triple dir cmd] (run triple dir cmd {}))
  ([{:keys [args env]} dir cmd opts]
   (when-not (and (seq args) (seq env))
     (throw (ex-info "no gate triple to run under" {:cmd cmd})))
   (bounded-git/run dir env (concat args cmd) opts)))

(defn ^{:stratum 0} without-config
  "`args` without each `-c <kv>` pair whose kv is in `kvs`."
  [args kvs]
  (loop [[a b :as xs] args out []]
    (cond
      (empty? xs) out
      (and (= "-c" a) (contains? kvs b)) (recur (drop 2 xs) out)
      :else (recur (rest xs) (conj out a)))))

(defn ^{:stratum 0} gpg-reading-common-conf
  "The gpg on this process's PATH when it is 2.4 or later, which reads
   common.conf from its home; nil otherwise. `gpg --version` starts no
   daemon."
  []
  (when-let [gpg (fs/which "gpg")]
    (let [[_ major minor] (re-find #"(\d+)\.(\d+)" (:out (shell/sh (str gpg) "--version")))]
      (when (and major (>= (+ (* 100 (parse-long major)) (parse-long minor)) 204)) (str gpg)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-command-without-a-gate-triple-starts-no-git
  (testing "given the :data of a refusal (nil) or a triple without :env → run throws before git starts"
    (doseq [triple [nil {:args ["-c" "x.y=z"]}]]
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"no gate triple" (run triple "." ["status"]))
          (pr-str triple)))))

(defn ^{:stratum 1} with-repo
  "Call `f` with {:base :worktree :remote :env} for a worktree on `branch`
   pushed to a bare remote, with base/bin made; base is deleted after."
  [prefix f]
  (let [{:keys [base] :as repo} (pushed-repo! prefix)]
    (try
      (fs/create-dirs (fs/path base "bin"))
      (f (assoc repo :env (host-env base)))
      (finally (fs/delete-tree base)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-the-fix-loop-git-commands-run-under-the-gate
  (testing "given a file remote the operator allows → ls-remote, fetch and push succeed under the :fetch and :push triples, at the address given, and the local commands under the :local triple"
    (with-repo "fix-gate-run-"
      (fn [{:keys [worktree remote env]}]
        (let [fetch (:data (sut/gate worktree env remote :fetch))
              local (:data (sut/gate worktree env nil :local))
              push (:data (sut/gate worktree env remote :push))
              ok? #(= 0 (:exit (run %1 worktree %2)))
              tree (str/trim (:out (run local worktree ["write-tree"])))
              commit (str/trim (:out (run local worktree ["commit-tree" tree "-p" "HEAD" "-m" "fix"])))]
          (is (= [remote remote] [(:url fetch) (:url push)]))
          (is (ok? fetch ["ls-remote" remote]))
          (is (ok? fetch ["fetch" "-q" remote branch]))
          (doseq [cmd [["update-ref" "refs/heads/fixed" commit] ["diff-tree" "-r" "HEAD" commit] ["cat-file" "-t" commit]]]
            (is (ok? local cmd) (pr-str cmd)))
          (is (ok? push ["push" "-q" remote (str commit ":refs/heads/pushed")]))
          (is (= commit (git! remote "rev-parse" "refs/heads/pushed"))))))))

(deftest ^{:stratum 2} test-a-program-the-config-plants-does-not-run-under-the-pins
  (testing "given core.askPass, core.editor, sequence.editor and core.pager set to a marker script, and protocol.mfprobe.allow=always with a git-remote-mfprobe marker script on PATH → the gate passes, git var gives : for the editors and cat for the pager, by --no-pager or GIT_PAGER alone, a credential fill and an mfprobe:: ls-remote fail, and no marker; without the pins → the askpass runs"
    (with-repo "fix-gate-plant-"
      (fn [{:keys [base worktree remote env]}]
        (let [at #(str (fs/path base %))
              fill-in "protocol=https\nhost=example.com\n\n"]
          (marker-script! (at "plant.sh") (at "ran"))
          (marker-script! (at "bin/git-remote-mfprobe") (at "ran"))
          (doseq [k ["core.askPass" "core.editor" "sequence.editor" "core.pager"]]
            (git! worktree "config" k (at "plant.sh")))
          (git! worktree "config" "protocol.mfprobe.allow" "always")
          (let [triple (:data (sut/gate worktree env remote :fetch))
                var-of #(str/trim (:out (run %1 worktree ["var" %2])))]
            (is (= [":" ":" "cat"] (map (partial var-of triple) ["GIT_EDITOR" "GIT_SEQUENCE_EDITOR" "GIT_PAGER"])))
            (is (= ["cat" "cat"] [(var-of (update triple :args (partial remove #{"--no-pager"})) "GIT_PAGER")
                                  (var-of (update triple :env dissoc "GIT_PAGER") "GIT_PAGER")]))
            (is (not= 0 (:exit (run triple worktree ["credential" "fill"] {:in fill-in}))))
            (is (not= 0 (:exit (run triple worktree ["ls-remote" "mfprobe::x"]))))
            (is (not (fs/exists? (at "ran"))))
            (bounded-git/run worktree env ["credential" "fill"] {:in fill-in})
            (is (fs/exists? (at "ran")))))))))

(deftest ^{:stratum 2} test-an-ssh-address-runs-the-ssh-the-gate-found
  (testing "given an ssh address, an ssh script first on PATH outside the worktree, and GIT_SSH and GIT_SSH_COMMAND naming a marker script → ls-remote under the :fetch triple runs that ssh with no config file and BatchMode, and not the marker"
    (with-repo "fix-gate-ssh-"
      (fn [{:keys [base worktree env]}]
        (let [at #(str (fs/path base %))
              url "ssh://git@github.com/o/r"]
          (spit (at "bin/ssh") (str "#!/bin/sh\nprintf '%s\\n' \"$@\" > '" (at "ssh-args") "'\nexit 1\n"))
          (fs/set-posix-file-permissions (at "bin/ssh") "rwx------")
          (marker-script! (at "plant.sh") (at "ran"))
          (let [triple (:data (sut/gate worktree (assoc env "GIT_SSH" (at "plant.sh") "GIT_SSH_COMMAND" (at "plant.sh"))
                                        url :fetch))]
            (is (= url (:url triple)))
            (is (not= 0 (:exit (run triple worktree ["ls-remote" url]))))
            (is (= ["-F" "/dev/null" "-o" "BatchMode=yes"] (take 4 (str/split-lines (slurp (at "ssh-args"))))))
            (is (some #{"git@github.com"} (str/split-lines (slurp (at "ssh-args")))))
            (is (not (fs/exists? (at "ran"))))))))))

(deftest ^{:stratum 2} test-a-fetch-under-the-pins-enters-no-submodule
  (testing "given a populated submodule whose config names a marker script as its remote's upload-pack, and its fetchRecurseSubmodules set true in the repository's config or in .gitmodules → the :fetch triple's fetch of the PR remote succeeds and runs no marker; without the two recursion pins → the fetch enters the submodule and the marker runs"
    (doseq [where [:config :gitmodules]]
      (with-repo "fix-gate-submodule-"
        (fn [{:keys [base worktree remote env]}]
          (let [at #(str (fs/path base %))
                sub (repo! (fs/path base "sub") {"s.txt" "s\n"})
                allow ["-c" "protocol.file.allow=always"]]
            (apply git! worktree (concat allow ["submodule" "-q" "add" (str sub) "s"]))
            (git! worktree "commit" "-q" "-m" "add s")
            (git! worktree "push" "-q" "origin" branch)
            (marker-script! (at "plant.sh") (at "ran"))
            (git! (fs/path worktree "s") "config" "remote.origin.uploadpack" (at "plant.sh"))
            (if (= :config where)
              (git! worktree "config" "submodule.s.fetchRecurseSubmodules" "true")
              (git! worktree "config" "-f" ".gitmodules" "submodule.s.fetchRecurseSubmodules" "true"))
            (let [triple (:data (sut/gate worktree env remote :fetch))
                  unpinned (update triple :args without-config #{"submodule.recurse=false" "fetch.recurseSubmodules=false"})]
              (is (= 0 (:exit (run triple worktree ["fetch" "-q" remote branch]))) (name where))
              (is (not (fs/exists? (at "ran"))) (name where))
              (run unpinned worktree ["fetch" "-q" remote branch])
              (is (fs/exists? (at "ran")) (name where)))))))))

(deftest ^{:stratum 2} test-a-config-that-moves-the-command-is-refused
  (testing "given a remote named by the address, an insteadOf or a pushInsteadOf to another repository, or an http proxy → the gate refuses the direction it moves, naming why"
    (with-repo "fix-gate-moved-"
      (fn [{:keys [base worktree remote env]}]
        (let [other (str (fs/path base "other.git"))
              why #(let [{{:keys [problem refused]} :data} (:error (sut/gate worktree env remote %))]
                     (or problem (mapv :reason refused)))]
          (doseq [[k v direction expected] [[(str "remote." remote ".url") other :fetch [:named-remote]]
                                            [(str "url." other ".insteadOf") remote :fetch :fix/target-file-elsewhere]
                                            [(str "url." other ".pushInsteadOf") remote :push :fix/target-file-elsewhere]
                                            ["http.proxy" "http://127.0.0.1:9" :fetch [:http-variable]]]]
            (git! worktree "config" k v)
            (is (= expected (why direction)) k)
            (git! worktree "config" "--unset" k))
          (is (dag/ok? (sut/gate worktree env remote :push))))))))

(deftest ^{:stratum 2} test-a-partial-clone-fetches-no-missing-object-under-the-pins
  (testing "given a blob:none clone → the :fetch gate refuses it as a partial clone, the :local triple's read of a missing blob fails and leaves it missing, also with the file transport allowed, and without the pins git fetches it"
    (with-repo "fix-gate-partial-"
      (fn [{:keys [base remote env]}]
        (let [partial (str (fs/path base "partial"))
              blob (git! remote "rev-parse" (str branch ":a.txt"))
              has? #(= 0 (:exit (bounded-git/run partial (assoc env "GIT_NO_LAZY_FETCH" "1") ["cat-file" "-e" blob])))]
          (git! remote "config" "uploadpack.allowFilter" "true")
          (git! base "clone" "-q" "--filter=blob:none" "--no-checkout" (str "file://" remote) partial)
          (is (= [:partial-clone] (->> (get-in (sut/gate partial env (str "file://" remote) :fetch) [:error :data :refused])
                                       (map :reason) distinct)))
          (let [local (:data (sut/gate partial env nil :local))]
            (is (not= 0 (:exit (run local partial ["cat-file" "-e" blob]))))
            (is (not= 0 (:exit (run (assoc-in local [:env "GIT_ALLOW_PROTOCOL"] "file") partial ["cat-file" "-e" blob])))))
          (is (not (has?)))
          (bounded-git/run partial env ["cat-file" "-e" blob])
          (is (has?)))))))

(deftest ^{:stratum 2} test-a-signer-the-config-names-runs-for-no-fetch-and-is-judged-for-a-local-command
  (testing "given gpg.program and gpg.ssh.program set to a marker script, with gpg.format ssh, in the global config → the :fetch and :push gates pass, an ls-remote and a fetch under the :fetch triple leave no marker, and the :local gate refuses both keys"
    (with-repo "fix-gate-signer-"
      (fn [{:keys [base worktree remote env]}]
        (let [at #(str (fs/path base %))]
          (marker-script! (at "sign.sh") (at "ran"))
          (doseq [[k v] [["gpg.program" (at "sign.sh")] ["gpg.ssh.program" (at "sign.sh")] ["gpg.format" "ssh"]]]
            (git! base "config" "--file" (get env "GIT_CONFIG_GLOBAL") k v))
          (let [fetch (sut/gate worktree env remote :fetch)]
            (is (dag/ok? fetch))
            (is (dag/ok? (sut/gate worktree env remote :push)))
            (is (= 0 (:exit (run (:data fetch) worktree ["ls-remote" remote]))))
            (is (= 0 (:exit (run (:data fetch) worktree ["fetch" "-q" remote branch]))))
            (is (not (fs/exists? (at "ran"))))
            (is (= #{["gpg.program" "global"] ["gpg.ssh.program" "global"]}
                   (set (map (juxt :key :scope) (get-in (sut/gate worktree env nil :local) [:error :data :refused])))))))))))

(deftest ^{:stratum 2} test-a-local-command-signs-with-the-signer-the-gate-found
  (testing "given no gpg.program and a gpg script first on PATH outside the worktree → a signed commit-tree under the :local triple runs that script, also once the worktree's config names another signer and another format after the gate"
    (with-repo "fix-gate-signer-pin-"
      (fn [{:keys [base worktree env]}]
        (let [at #(str (fs/path base %))]
          (marker-script! (at "bin/gpg") (at "ran-found"))
          (marker-script! (at "planted.sh") (at "ran-planted"))
          (let [local (:data (sut/gate worktree env nil :local))
                tree (str/trim (:out (run local worktree ["write-tree"])))]
            (doseq [[k v] [["gpg.program" (at "planted.sh")] ["gpg.format" "ssh"] ["gpg.ssh.program" (at "planted.sh")]]]
              (git! worktree "config" k v))
            (run local worktree ["commit-tree" "-S" tree "-m" "signed"])
            (is (= [true false] (map (comp fs/exists? at) ["ran-found" "ran-planted"])))))))))

(deftest ^{:stratum 2} test-a-local-command-signs-with-the-program-the-gate-judged
  (testing "given gpg.program in the global config set to the path of a gpg script first on PATH outside the worktree, which the allowlist approves → a signed commit-tree under the :local triple runs it, also once the worktree's config names another gpg.program after the gate"
    (with-repo "fix-gate-signer-judged-"
      (fn [{:keys [base worktree env]}]
        (let [at #(str (fs/path base %))]
          (marker-script! (at "bin/gpg") (at "ran-judged"))
          (marker-script! (at "planted.sh") (at "ran-planted"))
          (git! base "config" "--file" (get env "GIT_CONFIG_GLOBAL") "gpg.program" (at "bin/gpg"))
          (let [local (:data (sut/gate worktree env nil :local))
                tree (str/trim (:out (run local worktree ["write-tree"])))]
            (git! worktree "config" "gpg.program" (at "planted.sh"))
            (run local worktree ["commit-tree" "-S" tree "-m" "signed"])
            (is (= [true false] (map (comp fs/exists? at) ["ran-judged" "ran-planted"])))))))))

(deftest ^{:stratum 2} test-a-default-key-command-written-after-the-gate-does-not-run
  (testing "given gpg.format ssh, no user.signingKey, and gpg.ssh.defaultKeyCommand set in the worktree's config after the gate → a signed commit-tree under the :local triple does not run it; without the pin it runs"
    (with-repo "fix-gate-default-key-"
      (fn [{:keys [base worktree env]}]
        (let [at #(str (fs/path base %))]
          (marker-script! (at "bin/ssh-keygen") (at "ran-keygen"))
          (marker-script! (at "keycmd.sh") (at "ran-keycmd"))
          (git! base "config" "--file" (get env "GIT_CONFIG_GLOBAL") "gpg.format" "ssh")
          (let [local (:data (sut/gate worktree env nil :local))
                tree (str/trim (:out (run local worktree ["write-tree"])))
                sign #(run % worktree ["commit-tree" "-S" tree "-m" "signed"])]
            (git! worktree "config" "gpg.ssh.defaultKeyCommand" (at "keycmd.sh"))
            (is (= [false true] (for [args [local (update local :args without-config #{"gpg.ssh.defaultKeyCommand="})]]
                                  (do (sign args) (fs/exists? (at "ran-keycmd"))))))))))))

(deftest ^{:stratum 2} test-a-push-under-the-pins-starts-no-signer
  (testing "given push.gpgSign true and gpg.program a marker script in the global config, and a remote that takes signed pushes → a push under the :push triple succeeds and runs no marker; with --signed on the command line, which the pin does not cover, or without the pin → the push runs the marker"
    (with-repo "fix-gate-push-sign-"
      (fn [{:keys [base worktree remote env]}]
        (let [at #(str (fs/path base %))
              push (:data (sut/gate worktree env remote :push))
              unpinned (update push :args without-config #{"push.gpgSign=false"})
              signs? (fn [triple cmd]
                       (fs/delete-if-exists (at "ran"))
                       (run triple worktree (concat ["push" "-q"] cmd [remote (str "HEAD:refs/heads/" (gensym "p"))]))
                       (fs/exists? (at "ran")))]
          (marker-script! (at "sign.sh") (at "ran"))
          (doseq [[k v] [["push.gpgSign" "true"] ["gpg.program" (at "sign.sh")]]]
            (git! base "config" "--file" (get env "GIT_CONFIG_GLOBAL") k v))
          (git! remote "config" "receive.certNonceSeed" "seed")
          (is (= 0 (:exit (run push worktree ["push" "-q" remote "HEAD:refs/heads/pinned"]))))
          (is (not (fs/exists? (at "ran"))))
          (is (signs? push ["--signed"]))
          (is (signs? unpinned [])))))))

(deftest ^{:stratum 2
           :doc "Runs only where gpg 2.4 or later is on PATH; elsewhere it asserts nothing. The gpg version-checked is linked into base/bin, first on the gate's PATH, so the test runs that gpg. gpg runs with GNUPGHOME and HOME in the test's temp dir, and its config names a script that records its arguments and exits as keyboxd, gpg-agent and dirmngr, so gpg starts none of them and no process is left to stop. It takes about 9 s: gpg waits that long for the keyboxd socket the script never makes, which is how the row shows a config file in the home starting a program. The signed commit-tree runs under bounded-git's 60 s bound, and a run that reaches it fails the row."}
  test-a-signer-reads-the-gpg-home-the-gate-checks
  (testing "given gpg 2.4 or later, and a gpg home outside the worktree whose common.conf names a recording script as keyboxd → the :local gate passes and a signed commit-tree under its triple runs the script with that home as --homedir; given the same home in the worktree → the :local gate refuses, naming it from the worktree"
    (when-let [gpg (gpg-reading-common-conf)]
      (with-repo "fix-gate-gpg-home-"
        (fn [{:keys [base worktree env]}]
          (let [at #(str (fs/path base %))
                home! (fn [dir]
                        (fs/create-dirs dir)
                        (fs/set-posix-file-permissions dir "rwx------")
                        (spit (str (fs/path dir "common.conf")) (str "use-keyboxd\nkeyboxd-program " (at "rec.sh") "\n"))
                        (spit (str (fs/path dir "gpg.conf")) (str "agent-program " (at "rec.sh") "\ndirmngr-program " (at "rec.sh") "\n"))
                        dir)
                inside (str (fs/path worktree ".gh"))]
            (fs/create-sym-link (at "bin/gpg") gpg)
            (spit (at "rec.sh") (str "#!/bin/sh\nprintf '%s\\n' \"$@\" >> '" (at "ran") "'\nexit 1\n"))
            (fs/set-posix-file-permissions (at "rec.sh") "rwx------")
            (let [local (sut/gate worktree (assoc env "GNUPGHOME" (home! (at "gh"))) nil :local)
                  tree (str/trim (:out (run (:data local) worktree ["write-tree"])))]
              (is (dag/ok? local))
              (is (not (:timed-out? (run (:data local) worktree ["commit-tree" "-S" tree "-m" "signed"])))
                  "the signed commit-tree reached bounded-git's 60 s bound")
              (is (= ["--homedir" (at "gh")] (take 2 (str/split-lines (slurp (at "ran")))))))
            (home! inside)
            (is (= ".gh" (get-in (sut/gate worktree (assoc env "GNUPGHOME" inside) nil :local) [:error :data :path])))))))))

(deftest ^{:stratum 2} test-the-gate-judges-the-worktree-whatever-the-process-defaults-bind
  (testing "given core.sshCommand set in the worktree's config, and babashka.process *defaults* binding GIT_DIR to another repository's git dir and PATH in :extra-env → the :fetch gate still refuses the worktree's key"
    (with-repo "fix-gate-defaults-"
      (fn [{:keys [base worktree remote env]}]
        (let [other (repo! (fs/path base "other") {"o.txt" "o\n"})]
          (git! worktree "config" "core.sshCommand" "ssh-x")
          (binding [process/*defaults* (assoc process/*defaults* :extra-env {"GIT_DIR" (str (fs/path other ".git"))
                                                                             "PATH" (str base "/bin:" (get env "PATH"))})]
            (is (= [["core.sshcommand" :not-allowed]]
                   (map (juxt :key :reason) (get-in (sut/gate worktree env remote :fetch) [:error :data :refused]))))))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
