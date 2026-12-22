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
(ns ai.miniforge.agent-environments.fixture-shop
  "fixture-shop, the test repository under test-resources/fixtures: the
   files of its base or of one variant, their sha256 digests and tree
   hash, and a writer that makes them a git repository with one commit
   whose SHA depends only on those files."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.subprocess.interface :as subprocess]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.string :as str])
  (:import
   (java.io File)
   (java.nio.charset StandardCharsets)
   (java.security MessageDigest)
   (java.util HexFormat)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} git-timeout-ms
  "Bound on one git command over a dozen small files."
  60000)

(def ^{:stratum 0} digest-prefix "sha256:")

(defn ^{:stratum 0} root
  "The fixture's directory on the test classpath."
  ^File []
  (.getParentFile (io/file (io/resource "fixtures/fixture-shop/fixture.edn"))))

(defn- ^{:stratum 0} tree-files
  "Every regular file under the directory `dir` as a map of `/`-separated
   relative path to text. A missing `dir` is a caller's mistake, such as a
   misspelt variant, so it throws rather than read as the base."
  [^File dir]
  (when-not (.isDirectory dir)
    (throw (IllegalArgumentException. (str "No fixture-shop directory: " dir))))
  (let [base (.toPath dir)]
    (into {}
          (comp (filter #(.isFile ^File %))
                (map (fn [^File file]
                       [(str/join "/" (.relativize base (.toPath file))) (slurp file :encoding "UTF-8")])))
          (file-seq dir))))

(defn- ^{:stratum 0} git-argv
  "git `args` under `env -i`: only PATH, no system or global config, and
   the fixed author and committer, so no user setting, hook or inherited
   GIT_* variable changes the commit."
  [{:commit/keys [name email date]} args]
  (into ["env" "-i" (str "PATH=" (System/getenv "PATH"))
         "GIT_CONFIG_NOSYSTEM=1" "GIT_CONFIG_GLOBAL=/dev/null"
         (str "GIT_AUTHOR_NAME=" name) (str "GIT_AUTHOR_EMAIL=" email) (str "GIT_AUTHOR_DATE=" date)
         (str "GIT_COMMITTER_NAME=" name) (str "GIT_COMMITTER_EMAIL=" email) (str "GIT_COMMITTER_DATE=" date)
         "git"]
        args))

(defn- ^{:stratum 0} sha256-hex
  "Lowercase hex sha256 of `text`'s UTF-8 bytes."
  [^String text]
  (.formatHex (HexFormat/of) (.digest (MessageDigest/getInstance "SHA-256") (.getBytes text StandardCharsets/UTF_8))))

(defn- ^{:stratum 0} git-commands
  "The git commands that make the commit; the last prints its SHA, then
   the tree's."
  [{:commit/keys [message]}]
  [["init" "--quiet" "--template=" "--initial-branch=main" "--object-format=sha1" "."]
   ["add" "--all"]
   ["commit" "--quiet" "--message" message]
   ["rev-parse" "HEAD" "HEAD^{tree}"]])

(defn- ^{:stratum 0} shas
  "The commit and tree SHAs `rev-parse HEAD HEAD^{tree}` printed."
  [out]
  (zipmap [:fixture/commit :fixture/git-tree] (str/split-lines (str/trim out))))

(defn- ^{:stratum 0} write-files!
  "Write each path's text as UTF-8 under `dir`."
  [dir contents]
  (doseq [[path text] contents]
    (io/make-parents (io/file dir path))
    (spit (io/file dir path) text :encoding "UTF-8")))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} descriptor
  "fixture.edn: the commit identity and the variants."
  []
  (edn/read-string (slurp (io/file (root) "fixture.edn"))))

(defn ^{:stratum 1} files
  "The base repository's files, or `variant`'s: the base with that
   variant's overlay laid over it. A sorted map of path to text."
  ([] (into (sorted-map) (tree-files (io/file (root) "base"))))
  ([variant] (into (files) (tree-files (io/file (root) "variants" (name variant))))))

(defn- ^{:stratum 1} git!
  "Run git `args` in `dir` under `commit`'s identity: its stdout, or a
   :fault anomaly when git does not exit 0."
  [dir commit args]
  (let [run (subprocess/run-bounded (git-argv commit args) {:dir (str dir) :timeout-ms git-timeout-ms})]
    (if (and (= :exited (:outcome run)) (zero? (:exit run)))
      (:out run)
      (anomaly/anomaly :fault "git failed while writing fixture-shop" {:git/args args :git/run run}))))

(defn ^{:stratum 1} digests
  "Each file's `sha256:<hex>`, by path."
  [files]
  (into (sorted-map) (update-vals files #(str digest-prefix (sha256-hex %)))))

(defn ^{:stratum 1} tree-hash
  "`sha256:<hex>` of the `sha256sum` lines of `digests` in path order,
   whatever order the map iterates in. In a written repository, `git
   ls-files | LC_ALL=C sort | xargs sha256sum | sha256sum` prints the same
   hex; string order and C byte order agree for the fixture's ASCII paths."
  [digests]
  (->> (sort-by key digests)
       (map (fn [[path digest]] (str (subs digest (count digest-prefix)) "  " path "\n")))
       (apply str)
       sha256-hex
       (str digest-prefix)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} write-repo!
  "Write the base, or `variant`, into `dir` and commit it as the only
   commit under the fixture's identity and date. Returns the files'
   digests and tree hash and the git tree and commit SHAs; a :conflict
   anomaly, writing nothing, when `dir` holds files; or git's :fault
   anomaly."
  ([dir] (write-repo! dir nil))
  ([dir variant]
   (let [commit (:fixture/commit (descriptor))
         contents (if variant (files variant) (files))
         out (if (seq (.list (io/file dir)))
               (anomaly/anomaly :conflict "fixture-shop target is not empty" {:fixture/dir (str dir)})
               (do (write-files! dir contents)
                   (reduce (fn [_ args]
                             (let [result (git! dir commit args)]
                               (cond-> result (anomaly/anomaly? result) reduced)))
                           nil
                           (git-commands commit))))]
     (if (anomaly/anomaly? out)
       out
       (assoc (shas out)
              :fixture/files (digests contents)
              :fixture/tree-hash (tree-hash (digests contents)))))))
