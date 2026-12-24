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
(ns ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.session-files
  "An OCI capsule's session files: a host directory per container, bind
   mounted read-only at `capsule-paths/session-mount`. The executor writes
   the files on the host; in the container nobody can change them, root
   included, since the mount is read-only and every capability is dropped.

   The directories live under one root per executor, made under
   java.io.tmpdir with a name of its own. The runtime must be able to
   bind-mount paths there (a Podman machine shares /var/folders and
   /private on macOS); if it cannot, acquire fails with the runtime's
   mount error naming the path."
  (:require
   [ai.miniforge.dag-executor.capsule-paths :as capsule-paths]
   [ai.miniforge.dag-executor.protocols.impl.runtime.messages :as messages]
   [ai.miniforge.dag-executor.result :as result]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.io File)
   (java.nio.file Files LinkOption Path)
   (java.nio.file.attribute FileAttribute PosixFilePermissions)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} no-follow
  "Link options that treat a symbolic link as itself, not its target."
  (into-array LinkOption [LinkOption/NOFOLLOW_LINKS]))

(defn ^{:stratum 0} set-mode!
  "Set `path`'s POSIX permissions to `mode` (\"rwxr-xr-x\"). A file system
   without POSIX permissions keeps its own."
  [^Path path mode]
  (try+
    (Files/setPosixFilePermissions path (PosixFilePermissions/fromString mode))
    (catch UnsupportedOperationException _ nil))
  path)

(def ^{:stratum 0} dir-lock
  "Held by each change to a session host directory: a claim, a write and a
   delete. A write made while release deletes the container's directory
   would otherwise put a directory in it after the delete listed it, so the
   delete would fail and leave the container's name claimed."
  (Object.))

(defn ^{:stratum 0} host-dir
  "The host directory of `container-name`'s session files under `root`."
  [root container-name]
  (str root "/" container-name))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} mounted-dir
  "`container-name`'s session host directory under `root`, when it exists:
   the container is plainly named and was acquired with a session mount."
  [root container-name]
  (when (and root (string? container-name)
             (re-matches capsule-paths/file-name-pattern container-name))
    (let [dir (host-dir root container-name)]
      (when (Files/isDirectory (.toPath (io/file dir)) no-follow)
        dir))))

(defn ^{:stratum 1} root!
  "A new root for an executor's session directories, readable by all and
   writable only by this user. Removed at JVM exit once release has emptied
   it."
  []
  (let [root (set-mode! (Files/createTempDirectory "miniforge-sessions-" (make-array FileAttribute 0))
                        "rwxr-xr-x")]
    (.deleteOnExit (.toFile ^Path root))
    (str root)))

(defn ^{:stratum 1} delete-tree!
  "Delete `path` and everything under it, without following links, holding
   `dir-lock`."
  [path]
  (let [dir? #(Files/isDirectory (.toPath ^File %) no-follow)]
    (locking dir-lock
      (doseq [^File f (reverse (tree-seq dir? #(.listFiles ^File %) (io/file path)))]
        (Files/deleteIfExists (.toPath f))))))

(defn ^{:stratum 1} with-session-mount
  "`env-config` with `container-name`'s session directory under `root`
   mounted read-only at `capsule-paths/session-mount`, and that host path as
   :session-host-dir for the security gate's mount allowlist. Unchanged when
   `root` is nil (an executor built without one)."
  [env-config root container-name]
  (if root
    (let [dir (host-dir root container-name)]
      (-> env-config
          (update :mounts (fnil conj []) {:host-path dir
                                          :container-path capsule-paths/session-mount
                                          :read-only? true})
          (assoc :session-host-dir dir)))
    env-config))

(defn ^{:stratum 1} create-dir!
  "The session directory `dir`, made when missing, readable by the capsule
   user. Its parent, the container's session host directory, is never made:
   when release has removed it, this throws NoSuchFileException and the
   write fails. Making it again would keep the container's name claimed
   (`claim-dir!`) until the JVM exits."
  [dir]
  (let [path (.toPath (io/file dir))]
    (set-mode! (if (Files/isDirectory path no-follow)
                 path
                 (Files/createDirectory path (make-array FileAttribute 0)))
               "rwxr-xr-x")))

(defn ^{:stratum 1} claim-dir!
  "Create a container's session host directory `dir`, readable by the
   capsule user. Throws FileAlreadyExistsException when it exists: a capsule
   of that name holds it, and its files are not this one's to mount or
   delete. Holds `dir-lock`."
  [dir]
  (locking dir-lock
    (set-mode! (Files/createDirectory (.toPath (io/file dir)) (make-array FileAttribute 0))
               "rwxr-xr-x")))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} write-files!
  "Write `files` to `session-id`'s directory in `container-name`'s session
   host directory under `root`, readable by all, holding `dir-lock`."
  [root container-name session-id files]
  (if-let [bad (capsule-paths/invalid-names session-id files)]
    (result/err :invalid-session-files
                (messages/t :executor/session-names-invalid {:names (str/join ", " (map pr-str bad))}))
    (locking dir-lock
      (if-let [base (mounted-dir root container-name)]
        (let [dir (create-dir! (str base "/" session-id))]
          (doseq [[file-name content] files]
            (let [path (.resolve ^Path dir ^String file-name)]
              (Files/deleteIfExists path)
              (spit (.toFile path) content)
              (set-mode! path "rw-r--r--")))
          (result/ok {:dir (capsule-paths/session-dir session-id)}))
        (result/err :no-session-mount
                    (messages/t :executor/session-mount-missing {:environment-id container-name}))))))

(defn ^{:stratum 2} remove-files!
  "Remove `session-id`'s directory from `container-name`'s session host
   directory under `root`."
  [root container-name session-id]
  (if-let [bad (capsule-paths/invalid-names session-id {})]
    (result/err :invalid-session-files
                (messages/t :executor/session-names-invalid {:names (str/join ", " (map pr-str bad))}))
    (do (some-> (mounted-dir root container-name) (str "/" session-id) delete-tree!)
        (result/ok {:removed? true}))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (with-session-mount {:workdir "/workspace"} "/tmp/miniforge-sessions-1" "miniforge-task-abc")
  :leave-this-here)
