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
(ns ai.miniforge.dag-executor.capsule-clone-default-branch-integration-test
  "A capsule's bootstrap clone of a real repository when the run names no
   branch: the remote's default, read back as :base-branch. The container
   is replaced by the host, so each git command runs here, with no GIT_*
   variable and no global or system git config from the caller. A project
   test: it runs real git."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.capsule-git :as capsule-git]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.container :as container]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.git-credentials :as git-credentials]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.repo-address :as repo-address]
   [ai.miniforge.dag-executor.result :as result]
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing use-fixtures]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} isolated-env
  "This process's env without its GIT_* variables, which could point git
   at another repository, and with no global or system config, whose
   hooks or settings could change what git does here."
  []
  (-> (into {} (remove (fn [[k _]] (str/starts-with? k "GIT_"))) (System/getenv))
      (assoc "GIT_CONFIG_GLOBAL" "/dev/null" "GIT_CONFIG_NOSYSTEM" "1")))

(defn- ^{:stratum 0} git! [dir & args]
  (let [{:keys [exit out err]} (apply shell/sh "git" "-C" (str dir)
                                      "-c" "user.name=Test" "-c" "user.email=test@example.com"
                                      "-c" "commit.gpgsign=false" "-c" "advice.detachedHead=false" args)]
    (when-not (zero? exit) (throw (ex-info err {:args args})))
    (str/trim out)))

(defn- ^{:stratum 0} temp-dir []
  (.toFile (Files/createTempDirectory "capsule-clone" (make-array FileAttribute 0))))

(defn- ^{:stratum 0} delete-tree! [dir]
  (doseq [f (reverse (file-seq dir))] (io/delete-file f true)))

(defn- ^{:stratum 0} on-host
  "`container/exec-in-container`, run on the host: CMD with no shell."
  [_descriptor _container-id cmd _opts _started]
  (let [{:keys [exit out err]} (apply shell/sh cmd)]
    (result/ok {:exit-code exit :stdout out :stderr err})))

(defn- ^{:stratum 0} recorder!
  "An executable at FILE that writes its arguments, one per line, to OUT
   and exits 1."
  [file out]
  (spit file (str "#!/bin/sh\nprintf '%s\\n' \"$@\" > '" out "'\nexit 1\n"))
  (.setExecutable (io/file file) true))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} with-isolated-git
  "Run F with every `shell/sh` in it, the fixture's git and the
   bootstrap's, in `isolated-env`."
  [f]
  (shell/with-sh-env (isolated-env) (f)))

(defn- ^{:stratum 1} bootstrap
  "`bootstrap-workspace!` cloning REPO into WORKDIR with ENV-CONFIG's
   other keys, on the host and with no credential."
  [repo workdir env-config]
  (with-redefs [container/exec-in-container on-host
                git-credentials/git-auth    (constantly nil)]
    (capsule-git/bootstrap-workspace! {:runtime/kind :test} "capsule" (str workdir)
                                      (assoc env-config :repo-url (str repo)))))

(defn- ^{:stratum 1} origin!
  "A repository in DIR on develop, its default, with two commits, and a
   branch feature at the first."
  [dir]
  (.mkdirs (io/file dir))
  (git! dir "init" "-q" "-b" "develop")
  (git! dir "commit" "-q" "--allow-empty" "-m" "one")
  (git! dir "branch" "feature")
  (git! dir "commit" "-q" "--allow-empty" "-m" "two")
  dir)

(deftest ^{:stratum 1} test-git-hands-a-capitalized-ssh-scheme-to-a-helper-whose-address-is-withheld
  (let [root (temp-dir)]
    (try
      (let [bin       (doto (io/file root "bin") .mkdirs)
            helper    (io/file root "helper.args")
            ssh       (io/file root "ssh.args")
            fake-ssh  (io/file root "fake-ssh")
            _         (recorder! (io/file bin "git-remote-SSH") helper)
            _         (recorder! fake-ssh ssh)
            env       (assoc (isolated-env)
                             "PATH" (str bin ":" (System/getenv "PATH"))
                             "GIT_SSH_COMMAND" (str fake-ssh))
            ls-remote #(shell/with-sh-env env (shell/sh "git" "ls-remote" %))]
        (testing "given SSH:// with a password → git runs git-remote-SSH, not its
                  ssh transport, and passes it the whole URL, which is withheld"
          (let [url "SSH://u:pw-4242@h/o/r.git"]
            (ls-remote url)
            (is (= [url url] (str/split-lines (slurp helper))))
            (is (not (.exists ssh)))
            (is (= (str "SSH://" (messages/t :oci/address-withheld)) (repo-address/repo-name url)))))
        (testing "given ssh:// → git's ssh transport runs, not the helper, and the
                  host and path are shown"
          (io/delete-file helper true)
          (let [url "ssh://u@h/o/r.git"]
            (ls-remote url)
            (is (.exists ssh))
            (is (not (.exists helper)))
            (is (= "h/o/r.git" (repo-address/repo-name url))))))
      (finally (delete-tree! root)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-with-no-branch-the-clone-is-on-the-remote-s-default
  (let [root (temp-dir)]
    (try
      (let [origin (origin! (io/file root "origin"))]
        (testing "given no :branch → the remote's default, develop, not main"
          (let [work (io/file root "work")
                r    (bootstrap origin work {})]
            (is (result/ok? r))
            (is (= "develop" (get-in r [:data :base-branch])))
            (is (= (git! origin "rev-parse" "develop") (get-in r [:data :base-sha])))
            (is (= "develop" (git! work "branch" "--show-current")))))
        (testing "given a named branch → that branch, as before"
          (let [work (io/file root "work-feature")
                r    (bootstrap origin work {:branch "feature"})]
            (is (= "feature" (get-in r [:data :base-branch])))
            (is (= "feature" (git! work "branch" "--show-current"))))))
      (finally (delete-tree! root)))))

(deftest ^{:stratum 2} test-a-remote-head-detached-off-every-branch-fails-the-bootstrap
  (let [root (temp-dir)]
    (try
      (let [origin (origin! (io/file root "origin"))
            work   (io/file root "work")]
        ;; A commit made on the detached HEAD is no branch's tip; develop~1
        ;; would be feature's, which the clone checks out instead.
        (git! origin "checkout" "-q" "--detach" "develop")
        (git! origin "commit" "-q" "--allow-empty" "-m" "three")
        (testing "given a remote HEAD detached at a commit no branch points to →
                  a typed error, not \"main\""
          (let [r (bootstrap origin work {})]
            (is (= :capsule-default-branch-unresolved (get-in r [:error :code])))
            (is (= (messages/t :oci/default-branch-unresolved {:repo (str origin)})
                   (get-in r [:error :message]))))))
      (finally (delete-tree! root)))))

(deftest ^{:stratum 2} test-a-remote-head-detached-at-a-branch-tip-clones-that-branch
  (let [root (temp-dir)]
    (try
      (let [origin (origin! (io/file root "origin"))
            bare   (io/file root "bare.git")
            work   (io/file root "work")]
        (git! root "clone" "-q" "--bare" (str origin) (str bare))
        (git! bare "update-ref" "--no-deref" "HEAD" "develop")
        (testing "given a remote HEAD detached at develop's tip → develop, which git checks out"
          (let [r (bootstrap bare work {})]
            (is (= "develop" (get-in r [:data :base-branch])))
            (is (= "develop" (git! work "branch" "--show-current"))))))
      (finally (delete-tree! root)))))

(deftest ^{:stratum 2} test-a-tag-named-like-the-default-branch-leaves-its-name-alone
  (let [root (temp-dir)]
    (try
      (let [origin (origin! (io/file root "origin"))
            work   (io/file root "work")]
        (git! origin "tag" "develop" "feature")
        (testing "given a tag named develop → develop, not the heads/develop
                  `symbolic-ref --short` prints"
          (let [r (bootstrap origin work {})]
            (is (= "develop" (get-in r [:data :base-branch])))
            (is (= (git! origin "rev-parse" "refs/heads/develop") (get-in r [:data :base-sha]))))))
      (finally (delete-tree! root)))))

(deftest ^{:stratum 2} test-a-remote-head-naming-a-missing-branch-fails-the-bootstrap
  (let [root (temp-dir)]
    (try
      (let [origin (origin! (io/file root "origin"))
            bare   (io/file root "bare.git")
            work   (io/file root "work")]
        (git! root "clone" "-q" "--bare" (str origin) (str bare))
        (git! bare "symbolic-ref" "HEAD" "refs/heads/gone")
        (testing "given a remote HEAD naming a branch it does not have → the
                  typed error, not a failed rev-parse of an unborn HEAD"
          (let [r (bootstrap bare work {})]
            (is (= :capsule-default-branch-unresolved (get-in r [:error :code])))
            (is (= {:repo (str bare)} (get-in r [:error :data]))))))
      (finally (delete-tree! root)))))

(deftest ^{:stratum 2} test-an-empty-remote-fails-the-bootstrap-with-the-typed-error
  (let [root (temp-dir)]
    (try
      (let [empty-remote (io/file root "empty.git")
            work         (io/file root "work")]
        (git! root "init" "-q" "--bare" (str empty-remote))
        (testing "given an empty remote, which clones with an unborn HEAD → the
                  typed error with the catalog text, which covers an empty remote"
          (let [r (bootstrap empty-remote work {})]
            (is (= :capsule-default-branch-unresolved (get-in r [:error :code])))
            (is (= (messages/t :oci/default-branch-unresolved {:repo (str empty-remote)})
                   (get-in r [:error :message]))))))
      (finally (delete-tree! root)))))

(use-fixtures :each with-isolated-git)

(comment
  (clojure.test/run-tests 'ai.miniforge.dag-executor.capsule-clone-default-branch-integration-test))
