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
(ns staged-test
  "Pins which staged paths the pre-commit hook's lint and format steps
   check (`staged/files`) and which have unstaged changes
   (`staged/unstaged`), against a real index in a scratch repository
   under java.io.tmpdir, deleted afterwards."
  (:require [babashka.process :as p]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} ^:private delete-tree!
  "Recursively delete `f`, children before their parents."
  [f]
  (doseq [child (reverse (file-seq (io/file f)))]
    (.delete child)))

(defn ^{:stratum 0} ^:private hermetic-git-env
  "The process environment without any `GIT_*` variable, with both config
   scopes pointed at the empty file `empty-config` and a fixed identity.
   The hook exports `GIT_DIR` and `GIT_INDEX_FILE`, which would otherwise
   aim the scratch repo's git at the real repository."
  [empty-config]
  (let [cfg (str empty-config)]
    (->> (System/getenv)
         (remove (fn [[k _]] (str/starts-with? k "GIT_")))
         (into {})
         (merge {"GIT_CONFIG_GLOBAL"   cfg
                 "GIT_CONFIG_SYSTEM"   cfg
                 "GIT_AUTHOR_NAME"     "staged-test"
                 "GIT_AUTHOR_EMAIL"    "staged-test@example.invalid"
                 "GIT_COMMITTER_NAME"  "staged-test"
                 "GIT_COMMITTER_EMAIL" "staged-test@example.invalid"}))))

(defn ^{:stratum 0} ^:private probe
  "A bb program that prints what `expr`, a call into `staged`, lists for
   its own working directory, one path a line. `pr-str` keeps a Windows
   path's backslashes."
  [expr]
  (format "(load-file %s) (run! println %s)"
          (pr-str (.getAbsolutePath (io/file "tasks/staged.clj"))) expr))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} ^:private git!
  "Run git in `dir` under `hermetic-git-env`; throws on a non-zero exit."
  [dir empty-config & args]
  (let [{:keys [exit err] :as res}
        (apply p/sh {:dir dir :out :string :err :string
                     :env (hermetic-git-env empty-config)}
               "git" args)]
    (when-not (zero? exit)
      (throw (ex-info "git fixture command failed" {:args args :exit exit :err err})))
    res))

(defn ^{:stratum 1} ^:private listed-at
  "The set `expr`, a production zero-arity call into `staged`, lists in
   `dir`, run in its own bb process, since it answers for the repository
   its process runs in."
  [dir empty-config expr]
  (let [{:keys [out err exit]}
        (p/sh {:dir dir :out :string :err :string :env (hermetic-git-env empty-config)}
              "bb" "-e" (probe expr))]
    (when-not (zero? exit)
      (throw (ex-info "staged probe failed" {:expr expr :exit exit :err err})))
    (set (remove str/blank? (str/split-lines out)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-renamed-file-is-checked-under-its-new-name
  (testing "given renames with an edit, one to a non-ASCII name, and an added, a modified and a deleted file staged → the new names as they are, the added and the modified file, and not the old names or the deleted file"
    (let [tmp  (.toFile (java.nio.file.Files/createTempDirectory
                         "staged-files" (into-array java.nio.file.attribute.FileAttribute [])))
          cfg  (io/file tmp "gitconfig")
          repo (io/file tmp "repo")]
      (try
        (spit cfg "")
        (.mkdirs repo)
        (git! repo cfg "init" "-q" "-b" "main" ".")
        (doseq [[f body] {"old.clj" "(ns old)\n(def a 1)\n(def b 2)\n(def c 3)\n"
                          "two.clj" "(ns two)\n(def a 1)\n(def b 2)\n(def c 3)\n"
                          "kept.md" "kept\n" "gone.txt" "gone\n"}]
          (spit (io/file repo f) body))
        (git! repo cfg "add" "-A")
        (git! repo cfg "commit" "-qm" "base")
        (git! repo cfg "mv" "old.clj" "new.clj")
        (spit (io/file repo "new.clj") "(ns old)\n(def a 1)\n(def b 2)\n(def c 4)\n")
        (git! repo cfg "mv" "two.clj" "caf\u00e9.clj")
        (spit (io/file repo "caf\u00e9.clj") "(ns two)\n(def a 1)\n(def b 2)\n(def c 4)\n")
        (spit (io/file repo "kept.md") "kept, edited\n")
        (spit (io/file repo "added.md") "added\n")
        (git! repo cfg "rm" "-q" "gone.txt")
        (git! repo cfg "add" "-A")
        (is (= #{"new.clj" "caf\u00e9.clj" "kept.md" "added.md"} (listed-at repo cfg "(staged/files)")))
        (is (= #{} (listed-at repo cfg "(staged/unstaged)")))
        (testing "and a further unstaged edit to the non-ASCII name → listed as unstaged by the same name"
          (spit (io/file repo "caf\u00e9.clj") "(ns two)\n(def a 1)\n(def b 5)\n(def c 4)\n")
          (is (= #{"caf\u00e9.clj"} (listed-at repo cfg "(staged/unstaged)"))))
        (finally (delete-tree! tmp))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
