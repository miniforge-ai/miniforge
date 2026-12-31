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
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-client.local-path :as local-path]
   [clojure.string :as str])
  (:import
   (java.io IOException)
   (java.nio ByteBuffer)
   (java.nio.channels FileChannel)
   (java.nio.file FileAlreadyExistsException Files LinkOption OpenOption Path StandardOpenOption)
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

(defn- ^{:stratum 0} original? [{:keys [file owner ^bytes bytes]}]
  (let [links (into-array LinkOption [LinkOption/NOFOLLOW_LINKS])]
    (and file (Files/isRegularFile file links) (= owner (Files/getOwner file links))
         (= 1 (Files/getAttribute file "unix:nlink" links))
         (= "rw-------" (PosixFilePermissions/toString (Files/getPosixFilePermissions file links)))
         (with-open [in (Files/newInputStream file (into-array OpenOption [LinkOption/NOFOLLOW_LINKS]))]
           (Arrays/equals bytes (.readNBytes in (inc (alength bytes))))))))

(defn- ^{:stratum 0} publish! [{:keys [^Path file ^bytes bytes]}]
  (let [options #{StandardOpenOption/CREATE_NEW StandardOpenOption/WRITE LinkOption/NOFOLLOW_LINKS}
        mode (PosixFilePermissions/asFileAttribute (PosixFilePermissions/fromString "rw-------"))]
    (try
      (with-open [out (FileChannel/open file options (into-array FileAttribute [mode]))]
        (let [data (ByteBuffer/wrap bytes)]
          (while (.hasRemaining data)
            (when (zero? (.write out data)) (throw (IOException.))))
          (.force out true)))
      (catch FileAlreadyExistsException _ nil))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} lookup! [settings pins id]
  (when (and (= pins (:pins settings)) (original? (binding-for settings id)))
    {:pins pins :operation id :action :sandbox/create}))

(defn- ^{:stratum 1} remember! [settings result]
  (let [id (parse-uuid (get-in result [:value "operationId"]))
        pending {:outcome :uncertain :operation-id id}]
    (try
      (let [record (binding-for settings id)]
        (when record (publish! record))
        (if (original? record) result pending))
      (catch IOException _ pending))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} invoke! [client! settings command]
  (let [result (client! (assoc settings :action-receipt! (partial lookup! settings)) command)]
    (if (and (= :create (first command)) (= :accepted (:outcome result)))
      (remember! settings result)
      result)))

(comment (original? nil))
