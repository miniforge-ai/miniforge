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
   [ai.miniforge.workflow.dag-landing-state :as landing-state]
   [babashka.fs :as fs]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} clear!
  "Remove what PATH, under ROOT, holds now when it is not STATE: a file, a
   link (not its target), or an empty directory. Nothing beyond a link,
   for a missing or unreadable path, for a path recorded as unreadable,
   whose state nothing can write back, or for a directory recorded as
   one, which keeps its place and gets its permissions back (`permit!`).
   An IOException, as for a directory with files in it, leaves the path
   as it is."
  [root [path state]]
  (let [now (landing-state/path-state root path)]
    (when-not (or (= state now)
                  (#{:absent :beyond-link :unreadable} (:kind now))
                  (= :unreadable (:kind state))
                  (= :dir (:kind state) (:kind now)))
      (try+ (fs/delete (fs/path root path))
            (catch java.io.IOException _ nil)))))

(defn ^{:stratum 0} permit!
  "Give PATH, under ROOT, the permissions STATE recorded for it as a
   directory, when it is a directory now with others. What PATH holds
   now is read only when STATE is a directory with permissions, so no
   file's bytes are read again."
  [root [path {:keys [kind permissions] :as state}]]
  (when (and (= :dir kind) permissions)
    (let [now (landing-state/path-state root path)]
      (when (and (= :dir (:kind now)) (not= state now))
        (try+ (fs/set-posix-file-permissions (fs/path root path) permissions)
              (catch java.io.IOException _ nil))))))

(defn ^{:stratum 0} restored?
  "True when PATH, under ROOT, holds STATE now and it could be read."
  [root [path state]]
  (let [now (landing-state/path-state root path)]
    (and (= state now) (not= :unreadable (:kind now)))))

(defn ^{:stratum 0} snapshot
  "The `dag-landing-state/path-state` of each of PATHS, relative to ROOT,
   and of each directory above one, by path."
  [root paths]
  (into {} (map (fn [path] [path (landing-state/path-state root path)]))
        (distinct (mapcat #(conj (landing-state/ancestors-of %) %) paths))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} restore!
  "Put SNAPSHOT, from `snapshot` under ROOT, back. First what each path
   holds that it did not is removed, deepest first, so a directory the
   landing made is empty when it goes (`clear!`). Then each missing path
   is written, shallowest first, so its directories are back before it
   (`dag-landing-state/write-state!`). Then each directory gets its
   recorded permissions, deepest first, once what is under it is back
   (`permit!`). Nothing is read or written through a link, and a path
   unreadable now or when it was recorded is left as it is. Returns the
   paths that do not hold their recorded state or could not be read,
   which may hold part of the landing; empty when every one came back.
   An interrupted apply leaves the thread's interrupt flag set, so the
   restore runs with it clear (`dag-landing-state/uninterrupted`)."
  [root snapshot]
  (landing-state/uninterrupted
   (fn []
     (let [deepest-first (sort-by (comp - landing-state/depth key) snapshot)]
       (run! #(clear! root %) deepest-first)
       (doseq [[path state] (sort-by (comp landing-state/depth key) snapshot)]
         (when (= :absent (:kind (landing-state/path-state root path)))
           (try+ (landing-state/write-state! (fs/path root path) state)
                 (catch java.io.IOException _ nil))))
       (run! #(permit! root %) deepest-first)
       (into [] (comp (remove #(restored? root %)) (map key)) (sort-by key snapshot))))))

(comment ::dag-landing-snapshot)
