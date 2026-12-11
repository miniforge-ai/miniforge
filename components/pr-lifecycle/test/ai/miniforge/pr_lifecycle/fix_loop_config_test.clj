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

(deftest ^{:stratum 0} worktree-helpers-test
  (testing "the program keys whose command names a file in the checkout (relative) or under a root"
    (doseq [[entries expected]
            [[{"filter.x.clean" ["sh scripts/filter.sh"]} ["filter.*.clean"]]
             [{"filter.x.clean" ["bash -e filter.sh"]} ["filter.*.clean"]]
             [{"diff.x.textconv" ["python3 conv.py"]} ["diff.*.textconv"]]
             [{"core.sshcommand" ["ssh -F ./ssh_config"]} ["core.sshcommand"]]
             [{"gpg.program" ["/repo/tools/gpg"]} ["gpg.program"]]
             [{"credential.helper" ["!tools/helper get"]} ["credential.helper"]]
             [{"credential.https://host.helper" ["./h"]} ["credential.*.helper"]]
             [{"remote.origin.receivepack" ["./rp"]} ["remote.*.receivepack"]]
             [{"core.gitproxy" ["tools/proxy"]} ["core.gitproxy"]]
             [{"gpg.ssh.defaultkeycommand" ["/repo/.git/key"]} ["gpg.*.defaultkeycommand"]]
             [{"filter.lfs.process" ["/usr/bin/git-lfs filter-process"]} []]
             [{"filter.lfs.clean" ["git-lfs clean -- %f"]} []]
             [{"core.sshcommand" ["ssh -o UserKnownHostsFile=/dev/null -i ~/.ssh/id_test"]} []]
             [{"merge.x.driver" ["sh -c 'merge-tool %A %B'"]} []]
             [{"credential.helper" ["store --file=$HOME/creds"]} []]
             [{"gpg.program" ["/repository/gpg"]} []]
             [{"core.editor" ["./edit"]} []]]]
      (is (= expected (fix-config/worktree-helpers entries ["/repo"])) (pr-str entries)))))

(deftest ^{:stratum 0} a-link-into-the-checkout-is-inside-test
  (testing "an absolute path outside the checkout that links into it is inside; the link's own directory is not a root"
    (let [base (fs/create-temp-dir {:prefix "helper-link-"})
          root (str (fs/create-dirs (fs/path base "repo")))
          link (str (fs/path base "bin" "helper"))]
      (try
        (fs/create-dirs (fs/parent link))
        (spit (str (fs/path root "helper")) "")
        (fs/create-sym-link link (fs/path root "helper"))
        (is (fix-config/inside? [(.getCanonicalPath (io/file root))] link))
        (is (not (fix-config/inside? [(.getCanonicalPath (io/file root))] (str (fs/path base "bin" "other")))))
        (finally (fs/delete-tree base))))))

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

;------------------------------------------------------------------------------ Layer 1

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
          (is (= ["core.sshcommand"] (:changed result))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} an-include-of-a-worktree-file-is-read-test
  (testing "the session adds an include of a worktree file, then writes core.sshCommand in that file: refused"
    (let [{:keys [base dir] :as co} (checkout!)]
      (try
        (let [result (run-session! dir #(do (git! dir "config" "include.path" "../extra.cfg")
                                        (spit (io/file dir "extra.cfg") "[core]\n\tsshCommand = fake\n"))
                               {})]
          (is (refused-before-commit? co result))
          (is (= #{"include.path" "core.sshcommand"} (set (:changed result)))))
        (finally (fs/delete-tree base)))))
  (testing "the include was there before the session, which only edits the included file: refused"
    (let [{:keys [base dir] :as co} (checkout!)]
      (try
        (git! dir "config" "include.path" "../extra.cfg")
        (spit (io/file dir "extra.cfg") "[x]\n\ty = 1\n")
        (fix-trust/approve! dir)
        (let [result (run-session! dir #(spit (io/file dir "extra.cfg") "[core]\n\tsshCommand = fake\n") {})]
          (is (refused-before-commit? co result))
          (is (= #{"x.y" "core.sshcommand"} (set (:changed result)))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} a-filter-the-session-adds-never-runs-test
  (testing "the session adds a filter driver and assigns it to fix.txt: refused before any git command stages fix.txt"
    (let [{:keys [base dir marker] :as co} (checkout!)]
      (try
        (let [result (run-session! dir #(do (git! dir "config" "filter.fake.clean" (str "touch '" marker "'; cat"))
                                        (assign-filter! dir))
                               {})]
          (is (refused-before-commit? co result))
          (is (= #{"filter.*.clean" "info/attributes"} (set (:changed result))))
          (is (not (fs/exists? marker))))
        (finally (fs/delete-tree base)))))
  (testing "the driver was configured before the session, which only assigns it in info/attributes: refused"
    (let [{:keys [base dir marker] :as co} (checkout!)]
      (try
        (git! dir "config" "filter.fake.clean" (str "touch '" marker "'; cat"))
        (fix-trust/approve! dir)
        (let [result (run-session! dir #(assign-filter! dir) {})]
          (is (refused-before-commit? co result))
          (is (= ["info/attributes"] (:changed result)))
          (is (not (fs/exists? marker))))
        (finally (fs/delete-tree base))))))
