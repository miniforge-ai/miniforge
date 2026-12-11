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
(ns ai.miniforge.compliance-scanner.symlink-test
  "A file reached through a symbolic link is not scanned: the link can
   point outside the repo. The fixture repo commits a regular
   file, a root-level `linked.clj -> ../outside.clj`, and `sub/inner.clj`,
   whose directory the working tree then replaces with a link to a
   directory outside the repo. Each of the three files holds a violation."
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [ai.miniforge.compliance-scanner.interface :as scanner]
            [ai.miniforge.compliance-scanner.scan :as scan])
  (:import [java.nio.file FileVisitOption Files Path]
           [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private source
  "(ns x)\n(defn t [m] (or (:timeout m) 5000))\n")

(def ^{:stratum 0} ^:private every-file-pack
  "The Dewey-210 fixture rule with no `:file-globs`, so it covers every
   path, root-level ones included."
  (-> (edn/read-string (slurp (io/resource "test-fixtures/clojure-210-pack.edn")))
      (update-in [:pack/rules 0 :rule/applies-to] dissoc :file-globs)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} with-fixture
  "Call `f` with `{:repo <path> :outside [<Path> ...]}`, the outside paths
   being the two files the links reach. Git runs with no host config or
   inherited GIT_* variable. The tree is deleted without following links."
  [f]
  (let [no-attrs (make-array FileAttribute 0)
        base     (Files/createTempDirectory "cs-symlink" no-attrs)
        repo     (.resolve base "repo")
        outside  [(.resolve base "outside.clj") (.resolve base "outside-dir/inner.clj")]
        env      {"PATH" (System/getenv "PATH") "HOME" (str base) "XDG_CONFIG_HOME" (str base)
                  "GIT_CONFIG_NOSYSTEM" "1" "GIT_CONFIG_GLOBAL" "/dev/null"}
        git-in   #(apply shell/sh "git" "-c" "user.email=t@t" "-c" "user.name=T"
                         (concat %& [:dir (str repo) :env env]))]
    (try
      (doseq [p (into outside [(.resolve repo "regular.clj") (.resolve repo "sub/inner.clj")])]
        (Files/createDirectories (.getParent ^Path p) no-attrs)
        (spit (.toFile ^Path p) source))
      (Files/createSymbolicLink (.resolve repo "linked.clj") (.toPath (io/file "../outside.clj")) no-attrs)
      (git-in "init" "-q" "--template=")
      (git-in "commit" "-q" "--allow-empty" "-m" "base")
      (git-in "add" ".")
      (git-in "commit" "-q" "-m" "files")
      (Files/delete (.resolve repo "sub/inner.clj"))
      (Files/delete (.resolve repo "sub"))
      (Files/createSymbolicLink (.resolve repo "sub") (.toPath (io/file "../outside-dir")) no-attrs)
      (f {:repo (str repo) :outside outside})
      (finally
        (with-open [paths (Files/walk base (make-array FileVisitOption 0))]
          (run! #(Files/deleteIfExists %) (reverse (vec (iterator-seq (.iterator paths))))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} linked-files-are-skipped-not-scanned-test
  (with-fixture
    (fn [{:keys [repo]}]
      (let [skipped [{:path "linked.clj" :reason :symlink} {:path "sub/inner.clj" :reason :symlink}]]
        (testing "scan-repo reads only the regular file and lists both linked ones"
          (let [result (scan/scan-repo repo repo {:rules #{:std/clojure} :pack every-file-pack})]
            (is (= #{"regular.clj"} (set (map :file (:violations result)))))
            (is (= skipped (:files-skipped result)))
            (is (= 1 (:files-scanned result)) "a skipped file is not counted as scanned")))
        (testing "pr-review carries the same list"
          (let [result (scanner/pr-review repo repo {:base-ref "HEAD~1" :rules #{:std/clojure}
                                                     :pack every-file-pack})]
            (is (= #{"regular.clj"} (set (map :file (:pr-review/classified result)))))
            (is (= skipped (:pr-review/files-skipped result)))))))))
