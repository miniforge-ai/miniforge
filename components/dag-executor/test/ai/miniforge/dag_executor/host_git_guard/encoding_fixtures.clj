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
(ns ai.miniforge.dag-executor.host-git-guard.encoding-fixtures
  "Repositories whose config holds bytes outside ASCII, read by the guard
   with the JVM's environment set to a UTF-8 locale, for the encoding tests
   in this component and in projects/miniforge."
  (:require
   [ai.miniforge.dag-executor.host-git-fixtures :as fixtures]
   [ai.miniforge.dag-executor.host-git-guard :as guard]
   [ai.miniforge.dag-executor.protocols.executor :as proto]
   [ai.miniforge.dag-executor.result :as result]
   [clojure.java.shell :as shell]
   [clojure.string :as str])
  (:import
   [java.io File FileOutputStream]
   [java.nio.file Files]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} utf-8-environment
  "The JVM's environment with a UTF-8 locale, which the guard's reads must
   not depend on, and git reading no global or system config, so the
   snapshot holds the fixture repository's config alone."
  (assoc (into {} (System/getenv))
         "LC_ALL" "C.UTF-8" "LANG" "C.UTF-8" "GIT_CONFIG_GLOBAL" "/dev/null" "GIT_CONFIG_NOSYSTEM" "1"))

(defn ^{:stratum 0} write-config!
  "REPO's `.git/config` as `git init` wrote it (ORIGINAL), then TEXT, each
   char of which is one byte (ISO-8859-1)."
  [repo ^bytes original text]
  (with-open [o (FileOutputStream. (File. (str repo) ".git/config"))]
    (.write o original)
    (.write o (.getBytes (str text) "ISO-8859-1"))))

(defn ^{:stratum 0} with-repo
  "(F repo original-config-bytes) on a new repository from `git init`."
  [f]
  (let [repo (fixtures/temp-dir!)]
    (try
      (fixtures/git! repo "init" "--quiet")
      (f repo (Files/readAllBytes (.toPath (File. (str repo) ".git/config"))))
      (finally (fixtures/delete-tree! repo)))))

(defn ^{:stratum 0} write-packed-refs!
  "REPO's `.git/packed-refs` as TEXT, each char of which is one byte
   (ISO-8859-1). A ref whose name is not valid UTF-8 cannot be a loose
   ref on a file system that keeps names in UTF-8, such as APFS."
  [repo text]
  (with-open [o (FileOutputStream. (File. (str repo) ".git/packed-refs"))]
    (.write o (.getBytes (str text) "ISO-8859-1"))))

(defn ^{:stratum 0} commit!
  "The id of a new commit of the empty tree in REPO, unsigned, with an
   identity of its own."
  [repo]
  (let [tree (str/trim (:out (fixtures/git! repo "mktree" :in "")))]
    (str/trim (:out (fixtures/git! repo "-c" "commit.gpgsign=false" "-c" "user.name=fixture"
                                   "-c" "user.email=fixture@invalid" "commit-tree" tree "-m" "seed")))))

(def ^{:stratum 0} stub-delegate
  "An executor whose environments need nothing: the guard's acquire and
   release steps wrap it."
  (reify proto/TaskExecutor
    (acquire-environment! [_ _task-id _config] (result/ok {:environment-id "env-bytes"}))
    (release-environment! [_ _environment-id] (result/ok {:released? true}))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} snapshot!
  "The guard's snapshot of REPO, read with the JVM's environment in a UTF-8
   locale."
  [repo]
  (shell/with-sh-env utf-8-environment
    (result/unwrap-or (guard/snapshot repo) nil)))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (with-repo (fn [repo _] (snapshot! repo)))
  :leave-this-here)
