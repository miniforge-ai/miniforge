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
(ns ai.miniforge.sandbox-client.receipt-store
  "Remember authenticated creates and independent action results across local commands.
   A receipt selects a verifier. It cannot establish successful completion."
  (:require
   [ai.miniforge.file-durability.interface :as disk]
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-client.local-path :as local-path]
   [clojure.string :as str])
  (:import
   (java.nio.file FileAlreadyExistsException Files LinkOption OpenOption Path)
   (java.nio.file.attribute FileAttribute PosixFilePermissions)
   (java.util Arrays)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} binding-for [{:keys [^Path path pins enrollment]} id]
  (let [links (into-array LinkOption [LinkOption/NOFOLLOW_LINKS])
        owner (signing/process-owner)
        dir (.getParent path)]
    (when (and (uuid? id) (local-path/private-directory? dir owner links)
               (Files/isRegularFile path links) (= owner (Files/getOwner path links)))
      (let [{:keys [tenant operator target]} pins
            data [tenant operator target (:identity/caller enrollment) (str id)
                  (Files/getAttribute path "unix:dev" links) (Files/getAttribute path "unix:ino" links)]]
        {:file (.resolve dir (str "create-" id ".receipt")) :owner owner
         :bytes (.getBytes (str/join "\n" (cons :sandbox/create-v1 data)) "UTF-8")
         :result {:file (.resolve dir (str "result-" id ".receipt")) :owner owner
                  :prefix (str (str/join "\n" (cons :sandbox/result-v1 data)) "\n")}}))))

(defn- ^{:stratum 0} private? [{:keys [file owner]} count-links]
  (let [links (into-array LinkOption [LinkOption/NOFOLLOW_LINKS])]
    (and file (Files/isRegularFile file links) (= owner (Files/getOwner file links))
         (= count-links (Files/getAttribute file "unix:nlink" links))
         (= "rw-------" (PosixFilePermissions/toString (Files/getPosixFilePermissions file links))))))

(defn- ^{:stratum 0} publish! [{:keys [^Path file bytes]}]
  (let [mode (PosixFilePermissions/asFileAttribute (PosixFilePermissions/fromString "rw-------"))
        tmp (.resolveSibling file (str (.getFileName file) "." (random-uuid) ".tmp"))]
    (Files/createFile tmp (into-array FileAttribute [mode]))
    (cleanup/finish!
     (fn []
       (when (= (.toFile tmp) (disk/write-temporary-bytes! (.toFile tmp) bytes))
         (try
           (local-path/link! file tmp)
           (catch FileAlreadyExistsException _ nil))))
     #(Files/deleteIfExists tmp))))

(defn- ^{:stratum 0} confirm! [{:keys [^Path file]}]
  (let [target (.toFile file)]
    (= target (disk/confirm! target))))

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

(defn ^{:stratum 0} encode [pins id receipt]
  (let [{:keys [operation action source target digest attempt request evidence verifier mapping-revision revision]} receipt
        ref? #(and (string? %) (= 36 (count %)) (= % (str (parse-uuid %))))]
    (when (and (map? receipt) (not (record? receipt)) (not (sorted? receipt))
               (= #{:pins :operation :action :source :target :digest :attempt :request :evidence :verifier
                    :mapping-revision :revision :status} (set (keys receipt)))
               (= pins (:pins receipt)) (= operation id) (= :passed (:status receipt))
               (every? uuid? [id attempt request evidence verifier])
               (every? ref? [source target]) (string? digest) (re-matches #"[0-9a-f]{64}" digest)
               (every? pos-int? [mapping-revision revision])
               (case action :sandbox/reset (= source target) :sandbox/clone (not= source target) false))
      (str/join "\n" [(name action) source target digest attempt request evidence verifier mapping-revision revision]))))

(defn- ^{:stratum 0} decode [pins id text]
  (let [parts (str/split text #"\n" -1)
        [action source target digest attempt request evidence verifier mapping revision] parts]
    (when (= 10 (count parts))
      {:pins pins :operation id :action (case action "clone" :sandbox/clone "reset" :sandbox/reset nil)
       :status :passed :source source :target target :digest digest :attempt (parse-uuid attempt)
       :request (parse-uuid request) :evidence (parse-uuid evidence) :verifier (parse-uuid verifier)
       :mapping-revision (parse-long mapping) :revision (parse-long revision)})))

(defn ^{:stratum 0} missing? [file]
  (Files/notExists file (into-array LinkOption [LinkOption/NOFOLLOW_LINKS])))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} matches? [{:keys [file ^bytes bytes] :as record} count-links]
  (and (private? record count-links)
       (with-open [in (Files/newInputStream file (into-array OpenOption [LinkOption/NOFOLLOW_LINKS]))]
         (Arrays/equals bytes (.readNBytes in (inc (alength bytes)))))))

(defn- ^{:stratum 1} observation! [{:keys [file prefix] :as record} pins id]
  (when (private? record 1)
    (with-open [in (Files/newInputStream file (into-array OpenOption [LinkOption/NOFOLLOW_LINKS]))]
      (let [data (.readNBytes in 2049)
            text (String. data "UTF-8")
            body (when (str/starts-with? text prefix) (subs text (count prefix)))
            receipt (when body (decode pins id body))]
        (when (and receipt (<= (alength data) 2048) (Arrays/equals data (.getBytes text "UTF-8"))
                   (= body (encode pins id receipt)) (confirm! record))
          receipt)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} persist! [record]
  (when (and record (missing? (:file record)))
    (publish! record))
  (when (matches? record 2) (finish-link! (:file record)))
  (and (matches? record 1) (confirm! record)))

(defn ^{:stratum 2} lookup! [settings pins id]
  (let [create (when (= pins (:pins settings)) (binding-for settings id))
        result (:result create)]
    (cond
      (and create (missing? (:file result)) (matches? create 1) (confirm! create))
      {:pins pins :operation id :action :sandbox/create}
      (and result (missing? (:file create))) (observation! result pins id))))

(comment (matches? nil 1))
