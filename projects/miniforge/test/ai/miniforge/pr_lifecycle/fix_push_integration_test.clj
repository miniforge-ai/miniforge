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
(ns ai.miniforge.pr-lifecycle.fix-push-integration-test
  "The fix's push reads only checked copies of the objects it sends,
   from a store of its own that lists base as shallow. Objects forged in
   the repository's store after the check reach neither the push nor
   git's fast-forward check, which reads no commit under base. Real git
   repositories and bare remotes."
  (:require
   [ai.miniforge.git-repo-fixtures :refer [branch commit-text! git! pushed-repo!]]
   [ai.miniforge.pr-lifecycle.fix-head :as fix-head]
   [ai.miniforge.pr-lifecycle.fix-loop :as fix]
   [ai.miniforge.pr-lifecycle.fix-objects-fixtures
    :refer [blob! fake-credential file-entry forge-loose! modified parent-line run-fix! text-bytes token-value
            tree-bytes tree-commit!]]
   [ai.miniforge.pr-lifecycle.git-object :refer [blob-type-name commit-type-name tree-type-name]]
   [ai.miniforge.pr-lifecycle.messages :as messages]
   [ai.miniforge.pr-lifecycle.policy-eval.git-dir :as git-dir]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.fs :as fs]
   [babashka.process :as process]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} holds-text?
  "True when an object in repository `repo` holds `text`, whether or not
   a ref reaches it."
  [repo text]
  (let [opts {:dir (str repo) :env (release/local-git-env)}]
    (str/includes? (str (:out (process/sh opts "git" "cat-file" "--batch-all-objects" "--batch"))) text)))

(defn- ^{:stratum 0} base-with-dir!
  "A worktree on `branch`, pushed to its bare remote origin, whose tip
   (:head) holds a.txt and dir/x.txt. Returns `pushed-repo!`'s map with
   :head; the caller deletes :base."
  [prefix]
  (let [{:keys [worktree] :as repo} (pushed-repo! prefix)]
    (fs/create-dirs (fs/path worktree "dir"))
    (spit (str (fs/path worktree "dir" "x.txt")) "x\n")
    (git! worktree "add" "-A")
    (git! worktree "commit" "-q" "-m" "base")
    (git! worktree "push" "-q" "origin" branch)
    (assoc repo :head (git! worktree "rev-parse" "HEAD"))))

(defn- ^{:stratum 0} copied-store!
  "The store `fix-head/write-store!` fills in a new directory under
   `base` for a push of a commit on `head`: checked copies of `objects`
   ([type id]) from `worktree`, and `head` listed as shallow. Nil when one
   cannot be copied."
  [base worktree head objects]
  (fix-head/write-store! (str (fs/create-dirs (fs/path base "store"))) worktree (release/local-git-env)
                            head objects))

(defn- ^{:stratum 0} control-remote!
  "A bare repository under `base`, given `worktree`'s commits `shas` in
   turn on `branch` by plain pushes. Returns its path."
  [base worktree & shas]
  (let [control (str (fs/path base "control.git"))]
    (git! base "init" "-q" "--bare" control)
    (doseq [sha shas]
      (git! worktree "push" "-q" control (str sha ":refs/heads/" branch)))
    control))

(defn- ^{:stratum 0} forge-base-trees!
  "Rewrite, in `worktree`'s store, the root tree of commit `head` to list
   only a.txt, and its dir tree to also list token.txt holding
   `fake-credential`, as a process that writes the git dir can. A push
   reading that store then finds no dir in base and sends dir's forged
   tree and the credential's blob."
  [worktree head]
  (let [id     #(git! worktree "rev-parse" (str head %))
        a      (id ":a.txt")
        token  (blob! worktree fake-credential)]
    (forge-loose! worktree (id ":dir") tree-type-name
                  (tree-bytes [(file-entry "token.txt" token) (file-entry "x.txt" (id ":dir/x.txt"))]))
    (forge-loose! worktree (id "^{tree}") tree-type-name (tree-bytes [(file-entry "a.txt" a)]))))

(defn- ^{:stratum 0} forge-parent!
  "Rewrite, in `worktree`'s store, commit `head` to name `other` as a
   parent too, as a process that writes the git dir can."
  [worktree head other]
  (let [text (str (git! worktree "cat-file" commit-type-name head) "\n")
        [tree-line & more] (str/split text #"\n" 2)]
    (forge-loose! worktree head commit-type-name
                  (text-bytes (str tree-line "\n" (parent-line other) "\n" (first more))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} a-forged-base-tree-sends-nothing-from-the-store-test
  (testing "base's root tree forged to drop dir, and dir's tree forged to list the credential, after the copies are made: a plain push gives a remote the credential as an object no ref reaches; the push from the copies gives origin the fix and no credential"
    (let [{:keys [base worktree remote head]} (base-with-dir! "fix-push-")
          control (control-remote! base worktree head)]
      (try
        (let [fix     (commit-text! worktree "fixed\n")
              objects (:objects (fix-head/commit-files worktree (release/local-git-env) head fix))
              store   (copied-store! base worktree head objects)]
          (is (some? store))
          (forge-base-trees! worktree head)
          (git! worktree "push" "-q" control (str fix ":refs/heads/" branch))
          (is (holds-text? control token-value) "the plain push sends the forged objects")
          (is (:success? (release/push-commit! worktree fix branch nil git-dir/hooks-disabled-args store)))
          (is (= fix (git! remote "rev-parse" branch)))
          (is (not (holds-text? remote token-value))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} the-fix-loop-refuses-a-base-forged-before-its-push-test
  (testing "base's trees forged as above after the second gate run, right before the push: the copy of base's root tree fails its check, so git does not run, and origin is unchanged and holds no credential"
    (let [{:keys [base worktree remote head]} (base-with-dir! "fix-push-")
          push fix/push-fix]
      (try
        (let [result (with-redefs [fix/push-fix (fn [& args]
                                                  (forge-base-trees! worktree head)
                                                  (apply push args))]
                       (run-fix! worktree [(modified "a.txt" "fixed\n")] (constantly nil) (constantly nil)))]
          (is (= :fix-push-failed (:reason result)))
          (is (str/includes? (str (:error result)) (messages/system-t :fix/objects-uncopied)))
          (is (= head (git! remote "rev-parse" branch)))
          (is (not (holds-text? remote token-value))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} a-push-missing-an-object-fails-closed-test
  (testing "an object directory without the fix's blob of a.txt: the push fails, reading nothing from the repository's store; so it does with a promisor remote holding the blob in the repository's config, and git fetches nothing into the directory; origin is unchanged"
    (let [{:keys [base worktree remote head]} (base-with-dir! "fix-push-")
          lazy (str (fs/path base "lazy.git"))]
      (try
        (let [fix     (commit-text! worktree "fixed\n")
              blob    (git! worktree "rev-parse" (str fix ":a.txt"))
              objects (:objects (fix-head/commit-files worktree (release/local-git-env) head fix))
              store   (copied-store! base worktree head (remove #{[blob-type-name blob]} objects))
              push!   #(release/push-commit! worktree fix branch nil git-dir/hooks-disabled-args store)]
          (is (some #{[blob-type-name blob]} objects))
          (is (not (:success? (push!))))
          (git! base "init" "-q" "--bare" lazy)
          (git! worktree "push" "-q" lazy (str fix ":refs/heads/held"))
          (doseq [[k v] {"core.repositoryformatversion" "1" "extensions.partialClone" "lazy"
                         "remote.lazy.url" lazy "remote.lazy.promisor" "true"}]
            (git! worktree "config" k v))
          (is (not (:success? (push!))))
          (is (not (fs/exists? (fs/path (:objects store) (subs blob 0 2) (subs blob 2)))))
          (is (empty? (fs/glob (:objects store) "pack/*")))
          (is (= head (git! remote "rev-parse" branch))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} a-base-forged-to-reach-origin-s-tip-does-not-replace-it-test
  (testing "origin's branch moved on to another author's commit, then base's commit forged to name it as a parent after the copies are made: a plain push replaces that commit; the push from the copies is refused and origin keeps it"
    (let [{:keys [base worktree remote]} (pushed-repo! "fix-push-")
          head  (git! worktree "rev-parse" "HEAD")
          other (tree-commit! worktree head {"a.txt" (git! worktree "rev-parse" "HEAD:a.txt")
                                             "other.txt" (blob! worktree "other\n")})
          control (control-remote! base worktree head other)]
      (try
        (git! worktree "push" "-q" "origin" (str other ":refs/heads/" branch))
        (let [fix     (commit-text! worktree "fixed\n")
              objects (:objects (fix-head/commit-files worktree (release/local-git-env) head fix))
              store   (copied-store! base worktree head objects)]
          (is (some? store))
          (forge-parent! worktree head other)
          (git! worktree "push" "-q" control (str fix ":refs/heads/" branch))
          (is (= fix (git! control "rev-parse" branch)) "the plain push replaces the other author's commit")
          (let [refused (release/push-commit! worktree fix branch nil git-dir/hooks-disabled-args store)]
            (is (not (:success? refused)))
            (is (str/includes? (str (:error refused)) "fetch first") "origin's tip is not in the store"))
          (is (= other (git! remote "rev-parse" branch))))
        (finally (fs/delete-tree base))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.pr-lifecycle.fix-push-integration-test)

  :leave-this-here)
