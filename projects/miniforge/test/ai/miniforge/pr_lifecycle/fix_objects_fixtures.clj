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
(ns ai.miniforge.pr-lifecycle.fix-objects-fixtures
  "Git repositories with objects stored under an id that names other
   bytes, as a process that writes the git dir can make them: a loose
   object rewritten. Also a run of the fix loop that changes the
   repository between its steps."
  (:require
   [ai.miniforge.git-repo-fixtures :as fixtures :refer [git!]]
   [ai.miniforge.pr-lifecycle.fix-head :as fix-head]
   [ai.miniforge.pr-lifecycle.fix-loop :as fix]
   [ai.miniforge.pr-lifecycle.git-object :as git-object]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.fs :as fs]
   [babashka.process :as process]
   [clojure.string :as str])
  (:import
   (java.io ByteArrayInputStream ByteArrayOutputStream)
   (java.nio.charset StandardCharsets)
   (java.util.zip DeflaterOutputStream)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} token-name
  "The start of a line the secret gate flags, built in pieces so that this
   source does not match."
  (str "FAKE_TEST" "_TOKEN" "=" \"))

(def ^{:stratum 0} token-value
  "The value in a flagged line, which alone the gate does not flag."
  "not-a-real-token")

(def ^{:stratum 0} token-end
  "The end of a flagged line, after the value."
  "\"\n")

(defn ^{:stratum 0} text-bytes
  "The UTF-8 bytes of `text`."
  ^bytes [^String text]
  (.getBytes text StandardCharsets/UTF_8))

(defn ^{:stratum 0} modified
  "A `:code/files` entry: `path` changed to hold `content`."
  [path content]
  {:path path :content content :action :modify})

(defn ^{:stratum 0} parent-line
  "A commit header line naming `oid` as a parent."
  [oid]
  (str git-object/parent-keyword " " oid))

(defn ^{:stratum 0} file-entry
  "A [mode name id] entry for `tree-bytes`: a regular file `name` naming
   blob `oid`."
  [name oid]
  [git-object/regular-file-mode name oid])

(defn ^{:stratum 0} joined
  "The bytes of `parts` (strings or byte arrays), one after another."
  ^bytes [& parts]
  (let [out (ByteArrayOutputStream.)]
    (doseq [part parts]
      (.write out ^bytes (if (string? part) (.getBytes ^String part StandardCharsets/UTF_8) part)))
    (.toByteArray out)))

(defn ^{:stratum 0} deflated
  "`bs` compressed with zlib, as git stores objects."
  ^bytes [^bytes bs]
  (let [out (ByteArrayOutputStream.)]
    (with-open [z (DeflaterOutputStream. out)]
      (.write z bs))
    (.toByteArray out)))

(defn ^{:stratum 0} git-in!
  "Trimmed stdout of `git args` in `dir` with `input` (a string or bytes)
   on stdin."
  [dir input & args]
  (let [in (if (string? input) input (ByteArrayInputStream. input))]
    (str/trim (str (:out (apply process/sh {:dir (str dir) :env (release/local-git-env) :in in}
                                "git" args))))))

(defn ^{:stratum 0} after-first
  "`f`, then `(side-effect)` after its first call only; returns what `f`
   returned. Stands in for a fix-loop step, to change the repository
   right after it."
  [f side-effect]
  (let [done? (atom false)]
    (fn [& args]
      (let [result (apply f args)]
        (when (compare-and-set! done? false true)
          (side-effect))
        result))))

(defn ^{:stratum 0} repo!
  "A temp repository in `object-format` (`fixtures/sha1-format` or
   `fixtures/sha256-format`) with `files` (path to content) committed.
   Returns its path."
  [object-format files]
  (fixtures/repo! (fs/create-temp-dir {:prefix "fix-objects-"}) files object-format))

(defn ^{:stratum 0} id-bytes
  "The raw bytes of the hex id `oid`."
  ^bytes [oid]
  (byte-array (map #(unchecked-byte (Integer/parseInt (apply str %) 16)) (partition 2 oid))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} fake-credential
  "A line the secret gate flags: a quoted value assigned to a name ending
   in _TOKEN."
  (str token-name token-value token-end))

(defn ^{:stratum 1} forge-loose!
  "Store `content` (bytes) as an object of `type` under `oid` in `dir`'s
   loose objects, in place of what the id names, as a process that writes
   the git dir can."
  [dir oid type ^bytes content]
  (let [file (fs/path dir ".git" "objects" (subs oid 0 2) (subs oid 2))]
    (fs/delete-if-exists file)
    (fs/create-dirs (fs/parent file))
    (fs/write-bytes file (deflated (joined (str type " " (alength content) "\u0000") content)))))

(defn ^{:stratum 1} run-fix!
  "Run the fix loop once in `dir`, a checkout of `fixtures/branch`, with a
   generated fix of `files`. `after-check!` runs once the gates first pass
   the fix, and `after-read!` once `fix-head/commit-files` first returns:
   what a process that writes the worktree and the git dir can do between
   the steps. Returns the loop's result."
  [dir files after-check! after-read!]
  (with-redefs-fn
    {#'fix/generate-fix (constantly {:success true :artifact {:code/files files} :metrics {}})
     #'fix/check-fix (after-first fix/check-fix after-check!)
     #'fix-head/commit-files (after-first fix-head/commit-files after-read!)}
    #(fix/run-fix-loop {:task/id (random-uuid)} {:pr/id 1 :pr/branch fixtures/branch}
                       {:type :review-changes} (fn [& _]) {}
                       :worktree-path dir :max-attempts 1)))

(defn ^{:stratum 1} blob!
  "Store `content` as a blob in `dir`. Returns its id."
  [dir content]
  (git-in! dir content "hash-object" "-w" "--stdin"))

(defn ^{:stratum 1} tree-commit!
  "A commit on `parent` in `dir` whose top-level tree holds `entries`
   (path to blob id, mode 100644), built without touching the worktree.
   Returns its id."
  [dir parent entries]
  (let [tree (git-in! dir (apply str (for [[path oid] (sort entries)] (str git-object/regular-file-mode " " git-object/blob-type-name " " oid "\t" path "\n")))
                      "mktree")]
    (git! dir "commit-tree" tree "-p" parent "-m" "fix")))

(defn ^{:stratum 1} tree-bytes
  "The bytes of a tree object holding `entries`, [mode name id] each, in
   the order given."
  ^bytes [entries]
  (apply joined (mapcat (fn [[mode name oid]] [(str mode " " name "\u0000") (id-bytes oid)]) entries)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} fix-on-base!
  "A repository whose base holds README and fix.txt (`base\\n`), and a fix
   commit on it with `fixed` at fix.txt: {:dir :base :readme :fix-blob
   :commit}."
  [fixed]
  (let [dir      (repo! fixtures/sha1-format {"README" "readme\n" "fix.txt" "base\n"})
        base     (git! dir "rev-parse" "HEAD")
        readme   (git! dir "rev-parse" "HEAD:README")
        fix-blob (blob! dir fixed)
        commit   (tree-commit! dir base {"README" readme "fix.txt" fix-blob})]
    {:dir dir :base base :readme readme :fix-blob fix-blob :commit commit}))
