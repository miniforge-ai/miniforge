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
(ns ai.miniforge.pr-lifecycle.fix-loop-head-test
  "The fix loop pushes only commits its gates read: the gates read the
   fix worktree whatever repository variables this process inherited.
   Real git repositories; the session and the push are stubbed."
  (:require
   [ai.miniforge.pr-lifecycle.fix-loop :as fix]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.fs :as fs]
   [babashka.process :as process]
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} fake-credential
  "A line the secret gate flags (a quoted value assigned to a name ending
   in _TOKEN), built in pieces so that this source does not match."
  (str "FAKE_TEST" "_TOKEN" "=" \" "not-a-real-token" \" "\n"))

(defn- ^{:stratum 0} git!
  "Trimmed stdout of `git args` in `dir`, without the repository
   variables a git hook exports, with hooks and signing off."
  [dir & args]
  (str/trim (str (:out (apply process/sh {:dir (str dir) :env (release/local-git-env)}
                              "git" "-c" "core.hooksPath=/dev/null" "-c" "commit.gpgsign=false"
                              "-c" "user.email=t@example.com" "-c" "user.name=t" args)))))

(defn- ^{:stratum 0} write!
  "Write `content` to `path` in `dir`, or delete it when `content` is nil."
  [dir path content]
  (let [file (io/file dir path)]
    (if content
      (do (io/make-parents file) (spit file content))
      (fs/delete file))))

(defn- ^{:stratum 0} run-fix!
  "One review fix for branch fix/x through the fix loop in `dir`. The
   session runs `(session)`, which returns the fix artifact; the push only
   sets `pushed`. Returns the fix loop's result."
  [dir session pushed]
  (with-redefs [fix/generate-fix (fn [& _] {:success true :artifact (session) :metrics {}})
                release/push-branch! (fn [& _] (reset! pushed true) {:success? true})]
    (fix/run-fix-loop {:task/id (random-uuid)} {:pr/id 1 :pr/branch "fix/x"}
                      {:type :review-changes} (fn [& _]) {}
                      :worktree-path dir :max-attempts 1)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} repo!
  "A temp git repository with `files` (path to content) committed and the
   identity the fix loop's own commit reads. The host's excludes file is
   not read."
  [files]
  (let [dir (str (fs/create-temp-dir {:prefix "fix-loop-head-"}))]
    (git! dir "init" "-q")
    (doseq [[k v] {"user.email" "t@example.com" "user.name" "t"
                   "commit.gpgsign" "false" "core.excludesFile" "/dev/null"}]
      (git! dir "config" k v))
    (doseq [[path content] files] (write! dir path content))
    (git! dir "add" "-A")
    (git! dir "commit" "-q" "-m" "base")
    dir))

(defn- ^{:stratum 1} fix-files!
  "Write `files` (path to content) in `dir`, uncommitted, and return them
   as a fix artifact."
  [dir files]
  (doseq [[path content] files] (write! dir path content))
  {:code/files (vec (for [[path content] files] {:path path :content content :action :create}))})

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} uncommitted-fix-is-committed-and-pushed-test
  (testing "a session that only writes files: its fix is committed on the commit it started from and pushed"
    (let [dir (repo! {"README" "base\n"})
          head (git! dir "rev-parse" "HEAD")
          pushed (atom false)]
      (try
        (is (:success? (run-fix! dir #(fix-files! dir {"fix.txt" "fixed\n"}) pushed)))
        (is (true? @pushed))
        (is (= head (git! dir "rev-parse" "HEAD^")))
        (is (= "fix.txt" (git! dir "show" "--name-only" "--format=" "HEAD")))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 2} gates-read-the-fix-worktree-under-inherited-git-env-test
  (testing "GIT_DIR and GIT_WORK_TREE name a repository that already holds the credential: the gates still read the fix worktree, and nothing is committed or pushed"
    (let [dir (repo! {"README" "base\n"})
          other (repo! {"settings.txt" fake-credential})
          head (git! dir "rev-parse" "HEAD")
          pushed (atom false)
          ;; The JVM's environment cannot change, so the binding stands in
          ;; for it: every sh call without :env starts from *sh-env*.
          inherited (assoc (into {} (System/getenv))
                           "GIT_DIR" (str other "/.git") "GIT_WORK_TREE" other)]
      (try
        (let [result (shell/with-sh-env inherited
                       (run-fix! dir #(fix-files! dir {"settings.txt" fake-credential}) pushed))]
          (is (false? (:success? result)))
          (is (= head (git! dir "rev-parse" "HEAD")))
          (is (false? @pushed)))
        (finally (fs/delete-tree dir) (fs/delete-tree other))))))
