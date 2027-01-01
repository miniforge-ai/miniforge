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
(ns ai.miniforge.sandbox-client.accepted
  "Remember the action of an authenticated create acceptance across local commands.
   A receipt selects a verifier. It cannot establish successful completion."
  (:require
   [ai.miniforge.file-durability.interface :as disk]
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-client.local-path :as local-path]
   [clojure.string :as str])
  (:import
   (java.io IOException)
   (java.nio.file FileAlreadyExistsException Files LinkOption OpenOption Path)
   (java.nio.file.attribute FileAttribute PosixFilePermissions)
   (java.util Arrays)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} binding-for [{:keys [^Path path pins enrollment]} id]
  (let [links (into-array LinkOption [LinkOption/NOFOLLOW_LINKS])
        owner (signing/process-owner)
        dir (.getParent path)]
    (when (and (uuid? id) (local-path/private-directory? dir owner links)
               (Files/isRegularFile path links) (= owner (Files/getOwner path links)))
      (let [{:keys [tenant operator target]} pins
            data [:sandbox/create-v1 tenant operator target (:identity/caller enrollment) (str id)
                  (Files/getAttribute path "unix:dev" links) (Files/getAttribute path "unix:ino" links)]]
        {:file (.resolve dir (str "create-" id ".receipt")) :owner owner
         :bytes (.getBytes (str/join "\n" data) "UTF-8")}))))

(defn- ^{:stratum 0} matches? [{:keys [file owner ^bytes bytes]} count-links]
  (let [links (into-array LinkOption [LinkOption/NOFOLLOW_LINKS])]
    (and file (Files/isRegularFile file links) (= owner (Files/getOwner file links))
         (= count-links (Files/getAttribute file "unix:nlink" links))
         (= "rw-------" (PosixFilePermissions/toString (Files/getPosixFilePermissions file links)))
         (with-open [in (Files/newInputStream file (into-array OpenOption [LinkOption/NOFOLLOW_LINKS]))]
           (Arrays/equals bytes (.readNBytes in (inc (alength bytes))))))))

(defn- ^{:stratum 0} publish! [{:keys [^Path file bytes]}]
  (let [mode (PosixFilePermissions/asFileAttribute (PosixFilePermissions/fromString "rw-------"))
        tmp (.resolveSibling file (str (.getFileName file) "." (random-uuid) ".tmp"))]
    (Files/createFile tmp (into-array FileAttribute [mode]))
    (cleanup/finish!
     (fn []
       (when (= (.toFile tmp) (disk/write-temporary-bytes! (.toFile tmp) bytes))
         (try
           (Files/createLink file tmp)
           (catch FileAlreadyExistsException _ nil))))
     #(Files/deleteIfExists tmp))))

(defn- ^{:stratum 0} confirm! [{:keys [^Path file]}]
  (let [target (.toFile file)]
    (= target (disk/confirm! target))))

(defn- ^{:stratum 0} ready? [{:keys [^Path path]}]
  (let [dir (.getParent path)
        root (.toFile dir)]
    (and (Files/isWritable dir) (= root (disk/sync-ancestry! root)))))

(defn- ^{:stratum 0} finish-link! [^Path file]
  ;; A process can die between linking the completed file and unlinking
  ;; its staging name. Only that exact private sibling may be removed.
  (let [prefix (str (.getFileName file) ".")
        links (into-array LinkOption [LinkOption/NOFOLLOW_LINKS])]
    (with-open [entries (Files/newDirectoryStream (.getParent file) (str prefix "*.tmp"))]
      (doseq [^Path other entries
              :let [name (str (.getFileName other))
                    token (subs name (count prefix) (- (count name) 4))]
              :when (and (= 36 (count token)) (= token (str (parse-uuid token)))
                         (Files/isRegularFile other links) (Files/isSameFile file other))]
        (Files/deleteIfExists other)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} lookup! [settings pins id]
  (let [record (when (= pins (:pins settings)) (binding-for settings id))]
    (when (and (matches? record 1) (confirm! record))
      {:pins pins :operation id :action :sandbox/create})))

(defn- ^{:stratum 1} remember! [settings result]
  (let [id (parse-uuid (get-in result [:value "operationId"]))
        pending {:outcome :uncertain :operation-id id}]
    (try
      (let [record (binding-for settings id)]
        (when (and record (Files/notExists (:file record) (into-array LinkOption [LinkOption/NOFOLLOW_LINKS])))
          (publish! record))
        (when (matches? record 2) (finish-link! (:file record)))
        (if (and (matches? record 1) (confirm! record))
          result pending))
      (catch IOException _ pending))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} invoke! [client! settings command]
  (let [create? (= :create (first command))
        result (if (and create? (not (ready? settings)))
                 {:outcome :unavailable}
                 (client! (assoc settings :action-receipt! (partial lookup! settings)) command))]
    (if (and create? (= :accepted (:outcome result)))
      (remember! settings result)
      result)))

(comment (matches? nil 1))
