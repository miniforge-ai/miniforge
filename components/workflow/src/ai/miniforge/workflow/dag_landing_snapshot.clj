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
(ns ai.miniforge.workflow.dag-landing-snapshot
  "What the paths a landing writes held before it, so that a landing
   stopped part-way can put them back (`dag-combined-output/land!`).
   `git apply --check` passing does not make the apply after it all or
   nothing: the run's deadline can end it, or a write can fail, after it
   has written some files. Putting them back runs in-process, with no git
   step, so the passed deadline does not stop it."
  (:require
   [babashka.fs :as fs]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.nio ByteBuffer)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} no-follow
  "Options that make a babashka.fs check read a link, not its target."
  {:nofollow-links true})

(defn ^{:stratum 0} restore-path!
  "Put STATE, a `path-state`, back at PATH, with a file's bytes and
   permissions. Whatever is there now is removed first: a file, a link,
   or an empty directory; a path the landing created goes. Throws an
   IOException when that fails, as for a directory with files in it."
  [path {:keys [kind bytes permissions target]}]
  (when-not (= :other kind)
    (fs/delete-if-exists path)
    (when-not (= :absent kind)
      (fs/create-dirs (fs/parent path)))
    (case kind
      :file   (do (fs/write-bytes path (.array ^ByteBuffer bytes))
                  (some->> permissions (fs/set-posix-file-permissions path)))
      :link   (fs/create-sym-link path target)
      :absent nil)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} path-state
  "What PATH holds now, without following a link: `{:kind :file :bytes
   :permissions}`, `{:kind :link :target}`, `{:kind :absent}`, or
   `{:kind :other}` for a directory or anything else, which a landing's
   patch does not write. The bytes are a ByteBuffer, so two states with
   the same content are equal. Permissions are nil on Windows, which has
   none."
  [path]
  (cond
    (fs/sym-link? path)              {:kind :link :target (str (fs/read-link path))}
    (fs/regular-file? path no-follow) {:kind        :file
                                       :bytes       (ByteBuffer/wrap (fs/read-all-bytes path))
                                       :permissions (when-not (fs/windows?)
                                                      (fs/posix-file-permissions path no-follow))}
    (fs/exists? path no-follow)      {:kind :other}
    :else                            {:kind :absent}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} snapshot
  "The `path-state` of each of PATHS, relative to ROOT, by path."
  [root paths]
  (into {} (map (fn [path] [path (path-state (fs/path root path))])) paths))

(defn ^{:stratum 2} restore!
  "Put SNAPSHOT, from `snapshot` under ROOT, back: each path that does not
   hold its recorded state now (`restore-path!`). Returns the paths that
   could not be put back, which may hold part of the landing; empty when
   every one came back. The paths that were absent go first, so a
   directory the landing made where a file was is empty again when that
   file comes back."
  [root snapshot]
  (into []
        (keep (fn [[path state]]
                (let [file (fs/path root path)]
                  (try+ (when-not (= state (path-state file))
                          (restore-path! file state))
                        nil
                        (catch java.io.IOException _ path)))))
        (sort-by (fn [[_ state]] (not= :absent (:kind state))) snapshot)))

(comment ::dag-landing-snapshot)
