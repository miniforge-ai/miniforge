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
(ns ai.miniforge.pr-lifecycle.fix-helpers-integration-test
  "The helper check against real git: every scope and an included file
   are judged, the commands git-lfs runs are refused under the keys git
   lists, and a never-read key runs nothing on the git subcommands the
   fix loop runs. Project tests: each builds a real repository, which
   takes longer than a brick test may."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.git-repo-fixtures :refer [git! marker-script! pushed-repo!]]
   [ai.miniforge.pr-lifecycle.fix-helper-rules :as rules]
   [ai.miniforge.pr-lifecycle.fix-helpers :as sut]
   [ai.miniforge.pr-lifecycle.policy-eval.git-dir :as git-dir]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.fs :as fs]
   [babashka.process :as process]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} guarded-runs
  "The git subcommands the fix loop runs, each as the args of one run in
   the never-read test's worktree, in an order where each succeeds."
  [["config" "--list"] ["rev-parse" "HEAD"] ["ls-remote" "origin"] ["fetch" "-q" "origin"]
   ["add" "--" "a.txt"] ["update-index" "-q" "--refresh"] ["write-tree"] ["read-tree" "HEAD"]
   ["ls-files" "-z"] ["cat-file" "-t" "HEAD"] ["diff" "--name-only" "HEAD" "other"]
   ["commit-tree" "HEAD^{tree}" "-p" "HEAD" "-m" "fix"] ["update-ref" "refs/heads/fixed" "HEAD"]
   ["checkout" "-q" "-f" "--detach" "HEAD"] ["rebase" "-q" "--merge" "other"]
   ["push" "-q" "origin" "HEAD:refs/heads/pushed"]])

(defn- ^{:stratum 0} check-env
  "The environment the check test runs git from: PATH with base/bin
   first, then git's own directory and the system's, HOME at `base`, the
   global config base/global.gitconfig and no system config."
  [base]
  {"PATH" (str base "/bin:" (fs/parent (fs/which "git")) ":/usr/bin:/bin") "HOME" base
   "GIT_CONFIG_GLOBAL" (str base "/global.gitconfig") "GIT_CONFIG_NOSYSTEM" "1"})

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-check-judges-every-scope-and-an-included-file
  (testing "given approved helpers in the repository's config → ok; given refused values in the global config, a file the repository's config includes and the command line → a refusal for each by key, scope and origin; given a directory that is no repository → unreadable"
    (let [{:keys [base worktree]} (pushed-repo! "fix-helpers-check-")
          at #(str (fs/path base %))
          env (check-env base)
          exec-path (str/trim (:out (process/sh "git" "--exec-path")))]
      (try
        (fs/create-dirs (at "bin"))
        (run! #(marker-script! (at (str "bin/" %)) (at "ran")) ["gh" "git-lfs"])
        (spit (at "global.gitconfig") "")
        (git! worktree "config" "credential.helper" "!gh auth git-credential")
        (git! worktree "config" "filter.lfs.process" "git-lfs filter-process")
        (is (dag/ok? (sut/check worktree env :local)))
        (testing "given a credential helper's short name → accepted when git's exec path holds git, else refused as such"
          (git! worktree "config" "--add" "credential.helper" "store")
          (is (= (if (fs/exists? (fs/path exec-path "git")) nil [:git-not-in-exec-path])
                 (some->> (sut/check worktree env :local) :error :data :refused (mapv :reason))))
          (git! worktree "config" "--unset" "credential.helper" "store"))
        (spit (at "global.gitconfig") "[core]\n\tsshCommand = ssh-x\n")
        (spit (at "extra.inc") "[filter \"x\"]\n\tclean = cat\n")
        (git! worktree "config" "include.path" (at "extra.inc"))
        (let [r (sut/check worktree (assoc env "GIT_CONFIG_COUNT" "1" "GIT_CONFIG_KEY_0" "diff.external"
                                           "GIT_CONFIG_VALUE_0" "difft")
                           :local)
              refused (get-in r [:error :data :refused])]
          (is (= :fix-helper-refused (get-in r [:error :code])))
          (is (= #{["core.sshcommand" "global" :not-allowed] ["filter.x.clean" "local" :not-allowed]
                   ["diff.external" "command" :not-allowed]}
                 (set (map (juxt :key :scope :reason) refused))))
          (is (str/ends-with? (:origin (first (filter #(= "filter.x.clean" (:key %)) refused))) "extra.inc")))
        (is (= :fix-helper-unreadable (get-in (sut/check (at "bin") env :local) [:error :code])))
        (is (not (fs/exists? (at "ran"))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} test-the-commands-git-lfs-runs-are-refused-under-the-keys-git-lists
  (testing (str "given git-lfs extension and custom transfer agent commands in the repository's config, set with "
                "the section and name in capitals, a subsection in mixed case, İ for i, ſ for s, and an agent's "
                "path in another section → each refused, under the key git lists")
    (let [{:keys [base worktree]} (pushed-repo! "fix-helpers-lfs-")
          set-keys ["LFS.extension.x.CLEAN" "lfs.CustomTransfer.agent.path" "lfs.extens\u0130on.x.smudge"
                    "lfs.cu\u017Ftomtran\u017Ffer.agent.args" "x.lfs.CustomTransfer.y.path"]]
      (try
        (spit (str (fs/path base "global.gitconfig")) "")
        (doseq [k set-keys] (git! worktree "config" k "./run.sh"))
        (is (= (set (cons "lfs.extension.x.clean" (rest set-keys)))
               (set (map :key (get-in (sut/check worktree (check-env base) :local) [:error :data :refused])))))
        (finally (fs/delete-tree base))))))

(def ^{:stratum 1} never-read-keys
  "A key for each never-read exemption of the shipped allowlist that
   names no directions, and an alias named for each subcommand of
   `guarded-runs`."
  (concat ["alias.st" "interactive.difffilter" "difftool.x.cmd" "difftool.x.path" "mergetool.x.cmd"
           "mergetool.x.path" "tar.tgz.command" "man.viewer" "man.x.cmd" "man.x.path" "browser.x.cmd"
           "browser.x.path" "web.browser" "help.browser" "instaweb.browser" "instaweb.httpd" "guitool.x.cmd"
           "trailer.x.command" "trailer.x.cmd" "imap.tunnel" "sendemail.tocmd" "sendemail.cccmd"
           "sendemail.headercmd" "sendemail.sendmailcmd" "sendemail.smtpserver" "sendemail.x.tocmd"]
          (map #(str "alias." (first %)) guarded-runs)))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-never-read-key-runs-nothing-on-the-fix-loop-subcommands
  (testing "given each never-read key for every direction set to a script that leaves a marker, and an alias named for each subcommand → each subcommand the fix loop runs succeeds and leaves no marker; given the script as an alias run by its name → the marker"
    (let [{:keys [base worktree]} (pushed-repo! "fix-helpers-never-read-")
          script (str (fs/path base "marker.sh"))
          marker (str (fs/path base "marker"))
          never-read (map :key (filter #(and (= :never-read (:reason %)) (nil? (:directions %)))
                                       (:fix-helpers/exempt rules/rules)))]
      (try
        (marker-script! script marker)
        (doseq [r never-read] (is (some #(re-matches (re-pattern r) %) never-read-keys) r))
        (doseq [k never-read-keys] (is (some #(re-matches (re-pattern %) k) never-read) k))
        (git! worktree "-c" (str "alias.zz=!" script) "zz")
        (is (fs/exists? marker))
        (fs/delete marker)
        (git! worktree "checkout" "-q" "-b" "other")
        (spit (str (fs/path worktree "b.txt")) "b\n")
        (git! worktree "add" "b.txt")
        (git! worktree "commit" "-q" "-m" "other")
        (git! worktree "checkout" "-q" "-")
        (spit (str (fs/path worktree "a.txt")) "changed\n")
        (doseq [k never-read-keys]
          (git! worktree "config" k (if (str/starts-with? k "alias.") (str "!" script) script)))
        (doseq [args guarded-runs
                :let [r (apply process/sh {:dir worktree :env (release/local-git-env)}
                               "git" (concat git-dir/hooks-disabled-args args))]]
          (is (zero? (:exit r)) (pr-str [args (:err r)])))
        (is (not (fs/exists? marker)))
        (finally (fs/delete-tree base))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
