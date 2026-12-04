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
(ns resource-collisions
  "Fail when two resources directories on the development classpath
   ship a file at the same relative path.

   `io/resource` returns the first copy on the classpath and hides the
   rest. Two bricks that ship the same path therefore read one copy
   between them in any project that has both, chosen by classpath order,
   and nothing reports it. The root deps.edn's :dev alias lists every
   brick's resources directory, so a collision between any two bricks
   shows up there.

   Only files git tracks count, so local scratch files cannot fail the
   check. `allowed-duplicates` lists the deliberate duplicates, each
   pinned to the exact directories that ship it."
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} allowed-duplicates
  "Relative resource path -> the exact set of resources directories that
   may ship it. A further directory shipping the path is a collision; a
   pinned directory that stops shipping it makes the entry stale."
  {;; Merged on purpose: workflow/state_profile.clj reads every copy
   ;; through getResources, so each workflow pack adds its profiles.
   "config/workflow/state-profiles/registry.edn"
   #{"components/workflow-financial-etl/resources"
     "components/workflow-software-factory/resources"}

   ;; The same patterns, kept in sync by hand (failure-classifier's
   ;; external.edn says so). Either copy serves while they agree.
   "error-patterns/backend-setup.edn"
   #{"components/agent-runtime/resources"
     "components/failure-classifier/resources"}
   "error-patterns/external.edn"
   #{"components/agent-runtime/resources"
     "components/failure-classifier/resources"}})

(def ^{:stratum 0} resources-dir-name
  "The name Polylith bricks give the directory that holds their classpath
   resources; the check reads every classpath entry with this name."
  "resources")

(defn ^{:stratum 0} root-of
  "The root in `roots` that repo-relative `file` lies under, or nil."
  [roots file]
  (some #(when (str/starts-with? file (str % "/")) %) roots))

(defn ^{:stratum 0} findings
  "Paths shipped by more than one root that `allowed` does not pin to
   exactly those roots, then `allowed` entries that are no longer
   duplicates, each sorted by path."
  [shipped allowed]
  (concat
   (sort-by :path
            (for [[path roots] shipped
                  :when (and (< 1 (count roots))
                             (not= roots (get allowed path)))]
              {:finding :collision :path path :roots roots}))
   (sort-by :path
            (for [[path roots] allowed
                  :when (< (count (get shipped path)) 2)]
              {:finding :stale-allowance :path path :roots roots}))))

(defn ^{:stratum 0} finding-line
  "The report line for one finding."
  [{:keys [finding path roots]}]
  (let [dirs (str/join ", " (sort roots))]
    (case finding
      :collision
      (str "✗ " path " is shipped by " dirs ". io/resource returns only the first copy on the "
           "classpath. Rename one, or, if every copy is read on purpose, pin the path in "
           "allowed-duplicates in tasks/resource_collisions.clj.")
      :stale-allowance
      (str "✗ allowed-duplicates pins " path " to " dirs ", but it is no longer shipped by "
           "more than one of them. Remove the entry from tasks/resource_collisions.clj."))))

(defn- ^{:stratum 0} ls-files
  "The `git ls-files -z` result for `roots` in `repo-root`."
  [repo-root roots]
  (apply shell/sh "git" "-C" (str repo-root) "ls-files" "-z" "--" roots))

(defn- ^{:stratum 0} fail!
  "Print `line` and return the failing exit code."
  [line]
  (println line)
  1)

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} resource-roots
  "The resources directories that `deps-edn`'s :paths and :dev alias put
   on the classpath, written as git lists them: no leading ./ and no
   trailing /, which would otherwise match no tracked file."
  [deps-edn]
  (->> (concat (:paths deps-edn) (get-in deps-edn [:aliases :dev :extra-paths]))
       (map #(str/replace % #"^\./|/+$" ""))
       (filter #(= resources-dir-name (last (str/split % #"/"))))
       distinct
       vec))

(defn ^{:stratum 1} shipped-paths
  "Relative resource path -> the set of `roots` that ship it, from
   repo-relative `files`. Files outside every root are ignored."
  [roots files]
  (reduce (fn [shipped file]
            (if-let [root (root-of roots file)]
              (update shipped (subs file (inc (count root))) (fnil conj #{}) root)
              shipped))
          {}
          files))

(defn- ^{:stratum 1} tracked-files
  "{:files [...]}: the files git tracks under `roots`, or {:error line}
   when there is no root to list (git would then list the whole repo) or
   git fails."
  [repo-root roots]
  (let [{:keys [exit out err]} (when (seq roots) (ls-files repo-root roots))]
    (cond
      (empty? roots) {:error "✗ no resources directory in deps.edn :paths or the :dev alias"}
      (zero? exit)   {:files (remove str/blank? (str/split out #"\u0000"))}
      :else          {:error (str "✗ git ls-files failed: " err)})))

(defn- ^{:stratum 1} report!
  "Print each of `found`, or the clean summary when there are none, and
   return the exit code."
  [found root-count]
  (run! (comp println finding-line) found)
  (if (seq found)
    1
    (do (println "✓ no resource path is shipped by two of" root-count
                 "resources directories, beyond allowed-duplicates")
        0)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} check-all!
  "Print each finding against `allowed` and return a process exit code:
   0 when there are none, 1 otherwise, or when the dev alias lists no
   resources directory or git cannot list the files."
  [{:keys [repo-root deps-edn-path allowed]
    :or   {repo-root "." deps-edn-path "deps.edn" allowed allowed-duplicates}}]
  (let [roots (resource-roots (edn/read-string (slurp (io/file repo-root deps-edn-path))))
        {:keys [files error]} (tracked-files repo-root roots)]
    (if error
      (fail! error)
      (report! (findings (shipped-paths roots files) allowed) (count roots)))))

(comment
  (check-all! {}))
