;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0
(ns ai.miniforge.semantic-analyzer.git-fixture
  "Temp directories and git repositories for repo-scan tests. Fixture git runs
   with no inherited GIT_* variable, no system or global config, no init
   template and no global excludes file, so only what a test writes decides
   which files are tracked or ignored."
  (:require
   [clojure.java.io :as io]
   [clojure.java.shell :as shell])
  (:import
   (java.nio.file Files FileVisitOption Path)
   (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} isolated-env
  "PATH plus isolation settings: HOME and XDG_CONFIG_HOME at `dir`, and no
   system or global config. Fixture git runs in it; a test binds it with
   `shell/with-sh-env` to give the code under test the same isolation."
  [dir]
  {"PATH"                (System/getenv "PATH")
   "HOME"                (str dir)
   "XDG_CONFIG_HOME"     (str dir)
   "GIT_CONFIG_NOSYSTEM" "1"
   "GIT_CONFIG_GLOBAL"   "/dev/null"})

(defn ^{:stratum 0} write!
  "Write `content` to `rel-path` under `dir`, creating parent directories."
  [dir rel-path content]
  (let [f (io/file dir rel-path)]
    (io/make-parents f)
    (spit f content)
    f))

(defn ^{:stratum 0} link!
  "Create a symlink at `rel-path` under `dir` whose target is `target`."
  [dir rel-path target]
  (Files/createSymbolicLink (.toPath (io/file dir rel-path))
                            (.toPath (io/file target))
                            (make-array FileAttribute 0)))

(defn- ^{:stratum 0} delete-tree!
  "Delete `dir` and everything under it, deleting symlinks without following
   them."
  [dir]
  (with-open [paths (Files/walk (.toPath (io/file dir)) (make-array FileVisitOption 0))]
    (doseq [^Path p (reverse (vec (iterator-seq (.iterator paths))))]
      (Files/delete p))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} git!
  "Run git with `args` in `dir`, in `isolated-env`. Options for `shell/sh`,
   such as `:in`, may follow the args. Throws when git exits non-zero."
  [dir & args]
  (let [result (apply shell/sh "git" (concat args [:dir dir :env (isolated-env dir)]))]
    (when-not (zero? (:exit result))
      (throw (ex-info "fixture git failed" {:args args :result result})))
    result))

(defn ^{:stratum 1} with-temp-dir
  "Call `f` with a fresh temp directory (a java.io.File), then delete it."
  [f]
  (let [dir (.toFile (Files/createTempDirectory "semantic-analyzer-test"
                                                (make-array FileAttribute 0)))]
    (try
      (f dir)
      (finally
        (delete-tree! dir)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} with-git-repo
  "Call `f` with a fresh, empty git repository (a java.io.File), then delete it."
  [f]
  (with-temp-dir
    (fn [dir]
      (git! dir "init" "-q" "--template=")
      (git! dir "config" "core.excludesFile" "/dev/null")
      (f dir))))
