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
(ns ai.miniforge.agent.curator-merge-resolution-scope-test
  "The :merge-resolution curator scans only its :scan-paths, the paths the
   merge left conflicted, for conflict markers."
  (:require
   [ai.miniforge.agent.curator :as sut]
   [ai.miniforge.response.interface :as response]
   [babashka.fs :as fs]
   [clojure.java.shell :as shell]
   [clojure.test :refer [deftest is testing use-fixtures]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:dynamic *worktree* nil)

(def ^{:stratum 0} ^:private conflict-marker-content
  (str "before\n"
       "<<<<<<< HEAD\n"
       "ours\n"
       "=======\n"
       "theirs\n"
       ">>>>>>> branch-b\n"
       "after\n"))

(def ^{:stratum 0} ^:private resolved-content
  "before\nresolved\nafter\n")

(def ^{:stratum 0} ^:private comment-banner
  "A comment whose `====` underline matches the conflict-marker pattern,
   as in components/web-dashboard/resources/public/js/htmx-ws.js."
  "/*\nWebSockets Extension\n============================\n*/\n")

(defn- ^{:stratum 0} temp-worktree-fixture [f]
  (let [worktree (str (fs/create-temp-dir {:prefix "curator-scope-test-"}))]
    (try
      (binding [*worktree* worktree] (f))
      (finally (fs/delete-tree worktree)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} write-file! [rel content]
  (let [path (fs/path *worktree* rel)]
    (fs/create-dirs (fs/parent path))
    (spit (str path) content)))

(defn- ^{:stratum 1} git! [& args]
  (let [r (apply shell/sh "git" "-C" *worktree* args)]
    (assert (zero? (:exit r)) (:err r))
    r))

(defn- ^{:stratum 1} curate-scoped [scan-paths]
  (sut/curate {:curator/kind :merge-resolution
               :worktree-path *worktree*
               :scan-paths scan-paths}))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} file-walk-scans-only-scan-paths-test
  (testing "given a non-git worktree, a marker-like banner outside
            :scan-paths and a resolved conflicted file → success"
    (write-file! "docs/banner.js" comment-banner)
    (write-file! "src/conflict.clj" resolved-content)
    (let [result (curate-scoped ["src/conflict.clj"])]
      (is (response/success? result))
      (is (true? (get-in result [:output :resolution/markers-cleared?]))))))

(deftest ^{:stratum 2} git-grep-takes-scan-paths-literally-test
  (testing "given `src/[id].clj` in :scan-paths → it names that file, not
            a glob that also matches `src/i.clj`; the banner is not scanned"
    (git! "init" "-q")
    (write-file! "docs/banner.js" comment-banner)
    (write-file! "src/[id].clj" conflict-marker-content)
    (write-file! "src/i.clj" conflict-marker-content)
    (git! "add" "-A")
    (let [result (curate-scoped ["src/[id].clj"])]
      (is (= :curator/markers-not-resolved
             (get-in result [:error :data :code])))
      (is (= ["src/[id].clj"]
             (get-in result [:error :data :conflicted-paths]))))))

(deftest ^{:stratum 2} git-grep-reports-paths-verbatim-test
  (testing "given a conflicted path git C-quotes by default → the
            curator reports the path itself, not git's quoted form"
    (git! "init" "-q")
    (write-file! "src/say \"hi\".clj" conflict-marker-content)
    (git! "add" "-A")
    (let [result (curate-scoped ["src/say \"hi\".clj"])]
      (is (= ["src/say \"hi\".clj"]
             (get-in result [:error :data :conflicted-paths]))))))

(deftest ^{:stratum 2} git-grep-keeps-whitespace-only-paths-test
  (testing "given markers in a file named by one space → the curator
            reports that path"
    (git! "init" "-q")
    (write-file! " " conflict-marker-content)
    (git! "add" "-A")
    (is (= [" "]
           (get-in (curate-scoped [" "]) [:error :data :conflicted-paths])))))

(use-fixtures :each temp-worktree-fixture)

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.agent.curator-merge-resolution-scope-test)

  :leave-this-here)
