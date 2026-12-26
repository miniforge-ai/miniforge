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
(ns ai.miniforge.workflow.dag-landing-state
  "What a path a landing writes holds, read and written without following
   a link, for `dag-landing-snapshot`."
  (:require
   [babashka.fs :as fs]
   [clojure.string :as str])
  (:import
   (java.nio ByteBuffer)
   (java.nio.file StandardOpenOption)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} no-follow
  "Options that make a babashka.fs check read a link, not its target."
  {:nofollow-links true})

(defn ^{:stratum 0} ancestors-of
  "The directories above PATH, a path relative to the checkout in git's
   form, shallowest first: [\"a\" \"a/b\"] for \"a/b/c.txt\"."
  [path]
  (let [parts (str/split path #"/")]
    (mapv #(str/join "/" (subvec parts 0 %)) (range 1 (count parts)))))

(defn ^{:stratum 0} depth
  "How many names PATH, relative to the checkout in git's form, has."
  [path]
  (count (str/split path #"/")))

(defn ^{:stratum 0} write-state!
  "Put STATE, an `own-state`, at FILE, where nothing is now: a file with
   its bytes and permissions, a link, or a directory. Nothing for an
   absent or other state. Each throws an IOException when something is
   at FILE by then, a link included, so nothing is written through one."
  [file {:keys [kind bytes permissions target]}]
  (case kind
    :file (do (fs/write-bytes file (.array ^ByteBuffer bytes)
                              {StandardOpenOption/CREATE_NEW true StandardOpenOption/WRITE true})
              (some->> permissions (fs/set-posix-file-permissions file)))
    :link (fs/create-sym-link file target)
    :dir  (fs/create-dir file)
    nil))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} own-state
  "What FILE holds now, without following a link: `{:kind :file :bytes
   :permissions}`, `{:kind :link :target}`, `{:kind :dir}`, `{:kind
   :absent}`, or `{:kind :other}` for anything else. The bytes are a
   ByteBuffer, so two states with the same content are equal. Permissions
   are nil on Windows, which has none."
  [file]
  (cond
    (fs/sym-link? file)               {:kind :link :target (str (fs/read-link file))}
    (fs/regular-file? file no-follow) {:kind        :file
                                       :bytes       (ByteBuffer/wrap (fs/read-all-bytes file))
                                       :permissions (when-not (fs/windows?)
                                                      (fs/posix-file-permissions file no-follow))}
    (fs/directory? file no-follow)    {:kind :dir}
    (fs/exists? file no-follow)       {:kind :other}
    :else                             {:kind :absent}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} path-state
  "What PATH, relative to ROOT, holds now (`own-state`), read only through
   real directories: `{:kind :beyond-link}` when a directory above it in
   the checkout is a link, and `{:kind :absent}` when one is missing or is
   not a directory."
  [root path]
  (let [above (map #(own-state (fs/path root %)) (ancestors-of path))]
    (cond
      (some #(= :link (:kind %)) above)     {:kind :beyond-link}
      (not-every? #(= :dir (:kind %)) above) {:kind :absent}
      :else                                  (own-state (fs/path root path)))))

(comment ::dag-landing-state)
