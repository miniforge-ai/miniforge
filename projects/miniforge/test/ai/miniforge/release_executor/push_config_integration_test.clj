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
(ns ai.miniforge.release-executor.push-config-integration-test
  "push-commit! runs no program the repository names: it refuses a push
   when the repository's config defines a hook, and it runs neither a
   pre-push hook nor a push signer. Project tests: each builds real
   repositories and pushes, which takes longer than a brick test may."
  (:require
   [ai.miniforge.git-repo-fixtures :refer [branch commit-text! git! pushed-repo!]]
   [ai.miniforge.release-executor.git :as git]
   [babashka.fs :as fs]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} marker-script!
  "Write an executable script at `path` that creates `marker` and fails."
  [path marker]
  (spit (str path) (str "#!/bin/sh\ntouch '" marker "'\nexit 1\n"))
  (fs/set-posix-file-permissions path "rwx------"))

(deftest ^{:stratum 0} push-commit-refuses-a-config-that-defines-hooks-test
  (testing "a hook the repository's config defines, on reference-transaction: the push is refused, naming it, and the hook never runs"
    (let [{:keys [base worktree remote]} (pushed-repo! "release-config-hooks-")
          marker (str (fs/path base "config-hook-ran"))
          pushed (git! remote "rev-parse" branch)
          held   (commit-text! worktree "held\n")
          refusal #(str (:error (git/push-commit! worktree held branch nil nil)))]
      (try
        (git! worktree "config" "hook.marker.command" (str "touch '" marker "'"))
        (git! worktree "config" "hook.marker.event" "reference-transaction")
        (let [refused (git/push-commit! worktree held branch nil nil)]
          (is (not (:success? refused)))
          (is (str/includes? (str (:error refused)) "hook.marker.command")))
        (is (not (fs/exists? marker)))
        (is (= pushed (git! remote "rev-parse" branch)))
        (git! worktree "config" "--remove-section" "hook.marker")
        (testing "one set on the command line, outside the repository's config, does not stop the push"
          (is (:success? (git/push-commit! worktree held branch nil ["-c" "hook.cl.command=true"]))))
        (testing "one in the worktree's own config is refused too"
          (git! worktree "config" "extensions.worktreeConfig" "true")
          (git! worktree "config" "--worktree" "hook.wt.command" (str "touch '" marker "'"))
          (is (str/includes? (refusal) "hook.wt.command"))
          (git! worktree "config" "--worktree" "--remove-section" "hook.wt")
          (git! worktree "config" "--unset" "extensions.worktreeConfig"))
        (testing "one in a file the repository's config includes is refused too"
          (let [included (str (fs/path base "hooks.cfg"))]
            (spit included (str "[hook \"inc\"]\n\tcommand = touch '" marker "'\n"))
            (git! worktree "config" "include.path" included)
            (is (str/includes? (refusal) "hook.inc.command"))
            (git! worktree "config" "--unset" "include.path")))
        (testing "a hook with no name (`hook.command`, `hook.event`) is refused too"
          (git! worktree "config" "hook.command" (str "touch '" marker "'"))
          (git! worktree "config" "hook.event" "reference-transaction")
          (is (str/includes? (refusal) "hook.command"))
          (git! worktree "config" "--unset" "hook.command")
          (git! worktree "config" "--unset" "hook.event"))
        (testing "an enabled key alone, which can turn back on a hook another config defines, is refused too"
          (git! worktree "config" "hook.en.enabled" "true")
          (is (str/includes? (refusal) "hook.en.enabled"))
          (git! worktree "config" "--remove-section" "hook.en"))
        (testing "an event key alone, whose command another config could define, is refused too"
          (git! worktree "config" "hook.ev.event" "reference-transaction")
          (let [error (refusal)]
            (is (str/includes? error "hook.ev.event"))
            (is (str/includes? error "config sets hook keys")))
          (git! worktree "config" "--remove-section" "hook.ev"))
        (is (not (fs/exists? marker)))
        (finally (fs/delete-tree base))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} push-commit-runs-no-pre-push-hook-or-signer-test
  (let [{:keys [base worktree remote]} (pushed-repo! "release-push-programs-")]
    (try
      (testing "a pre-push hook in the hooks directory does not run, as the push passes --no-verify"
        (let [marker  (str (fs/path base "pre-push-ran"))
              hook    (fs/path worktree ".git" "hooks" "pre-push")
              checked (commit-text! worktree "no-verify\n")]
          (fs/create-dirs (fs/parent hook))
          (marker-script! hook marker)
          (is (:success? (git/push-commit! worktree checked branch nil nil)))
          (is (not (fs/exists? marker)))
          (fs/delete hook)))
      (testing "with push.gpgSign set and a remote that offers signed pushes, the push runs no signing program"
        (let [marker (str (fs/path base "push-signer-ran"))
              signer (str (fs/path base "signer"))
              signed (commit-text! worktree "signed\n")]
          (marker-script! signer marker)
          (git! remote "config" "receive.certNonceSeed" "fake-seed")
          (doseq [[k v] {"push.gpgSign" "true" "gpg.format" "openpgp" "gpg.program" signer}]
            (git! worktree "config" k v))
          (is (:success? (git/push-commit! worktree signed branch nil nil)))
          (is (= signed (git! remote "rev-parse" branch)))
          (is (not (fs/exists? marker)))))
      (finally (fs/delete-tree base)))))
