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
   is replaced by the host, so each git command runs here. A project test:
   it runs real git."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.capsule-git :as capsule-git]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.container :as container]
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.git-credentials :as git-credentials]
   [ai.miniforge.dag-executor.result :as result]
   [clojure.java.io :as io]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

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

;------------------------------------------------------------------------------ Layer 1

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

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} with-no-branch-the-clone-is-on-the-remote-s-default-test
  (let [root (temp-dir)]
    (try
      (let [origin (origin! (io/file root "origin"))]
        (testing "no :branch: the remote's default, develop, not main"
          (let [work (io/file root "work")
                r    (bootstrap origin work {})]
            (is (result/ok? r))
            (is (= "develop" (get-in r [:data :base-branch])))
            (is (= (git! origin "rev-parse" "develop") (get-in r [:data :base-sha])))
            (is (= "develop" (git! work "branch" "--show-current")))))
        (testing "a named branch is cloned as before"
          (let [work (io/file root "work-feature")
                r    (bootstrap origin work {:branch "feature"})]
            (is (= "feature" (get-in r [:data :base-branch])))
            (is (= "feature" (git! work "branch" "--show-current"))))))
      (finally (delete-tree! root)))))

(deftest ^{:stratum 2} a-remote-head-detached-off-every-branch-fails-the-bootstrap-test
  (let [root (temp-dir)]
    (try
      (let [origin (origin! (io/file root "origin"))
            work   (io/file root "work")]
        ;; A commit made on the detached HEAD is no branch's tip; develop~1
        ;; would be feature's, which the clone checks out instead.
        (git! origin "checkout" "-q" "--detach" "develop")
        (git! origin "commit" "-q" "--allow-empty" "-m" "three")
        (testing "the clone is detached at the remote's HEAD, so there is no
                  base branch to name: a typed error, not \"main\""
          (let [r (bootstrap origin work {})]
            (is (= :capsule-default-branch-unresolved (get-in r [:error :code])))
            (is (= (messages/t :oci/default-branch-unresolved {:repo (str origin)})
                   (get-in r [:error :message]))))))
      (finally (delete-tree! root)))))

(deftest ^{:stratum 2} a-remote-head-detached-at-a-branch-tip-clones-that-branch-test
  (let [root (temp-dir)]
    (try
      (let [origin (origin! (io/file root "origin"))
            bare   (io/file root "bare.git")
            work   (io/file root "work")]
        (git! root "clone" "-q" "--bare" (str origin) (str bare))
        (git! bare "update-ref" "--no-deref" "HEAD" "develop")
        (testing "git checks out the branch whose tip HEAD's commit is"
          (let [r (bootstrap bare work {})]
            (is (= "develop" (get-in r [:data :base-branch])))
            (is (= "develop" (git! work "branch" "--show-current"))))))
      (finally (delete-tree! root)))))

(comment
  (clojure.test/run-tests 'ai.miniforge.dag-executor.capsule-clone-default-branch-integration-test))
