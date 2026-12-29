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
   move a command elsewhere is refused, and a partial clone's missing
   object is not fetched. Project tests: each builds real repositories,
   which takes longer than a brick test may."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.git-repo-fixtures :refer [branch git! marker-script! pushed-repo!]]
   [ai.miniforge.pr-lifecycle.bounded-git :as bounded-git]
   [ai.miniforge.pr-lifecycle.fix-gate :as sut]
   [babashka.fs :as fs]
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
   with `opts` (:in); returns {:exit :out :err}."
  ([triple dir cmd] (run triple dir cmd {}))
  ([{:keys [args env]} dir cmd opts]
   (bounded-git/run dir env (concat args cmd) opts)))

;------------------------------------------------------------------------------ Layer 1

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

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
