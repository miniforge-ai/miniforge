;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.boundary.record-file
  "Bounded bytes and durable publication on paths relative to the held cwd."
  (:require [ai.miniforge.file-durability.ancestry :as ancestry]
            [ai.miniforge.file-durability.boundary :as boundary]
            [ai.miniforge.file-durability.boundary.directory-policy :as policy]
            [ai.miniforge.file-durability.boundary.root-access :as access]
            [ai.miniforge.file-durability.boundary.root-identity :as identity]
            [ai.miniforge.file-durability.io :as durable]
            [ai.miniforge.resource-cleanup.interface :as cleanup]
            [babashka.fs :as fs])
  (:import [java.io File]
           [java.nio.file CopyOption Files LinkOption OpenOption StandardCopyOption StandardOpenOption]
           [java.nio.file.attribute FileAttribute PosixFilePermissions]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} temporary-prefix
  "Unpublished UUID siblings never match the authoritative leaf."
  ".authority-")

(def ^{:stratum 0 :private true} temporary-suffix
  "The suffix identifies interrupted writes without admitting them as records."
  ".tmp")

(def ^{:stratum 0 :private true} no-links (into-array LinkOption [LinkOption/NOFOLLOW_LINKS]))

(def ^{:stratum 0 :private true} read-options
  (into-array OpenOption [StandardOpenOption/READ LinkOption/NOFOLLOW_LINKS]))

(def ^{:stratum 0} private-file-attributes
  (into-array FileAttribute [(PosixFilePermissions/asFileAttribute
                              (PosixFilePermissions/fromString "rw-------"))]))

(defn ^{:stratum 0} protected! [^File file]
  (let [path (.toPath file)
        observed (identity/read-identity path)]
    (when-not (and (policy/protected-regular-file? path)
                   (= 1 (:nlink (fs/read-attributes path "unix:nlink" {:nofollow-links true})))
                   (access/checked! observed path))
      (boundary/refuse-directory! path))
    file))

(defn- ^{:stratum 0} publish! [^File temporary ^File target replace?]
  (if replace?
    (Files/move (.toPath temporary) (.toPath target)
                (into-array CopyOption [StandardCopyOption/ATOMIC_MOVE StandardCopyOption/REPLACE_EXISTING]))
    (Files/createLink (.toPath target) (.toPath temporary)))
  target)

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} absent? [^File file] (Files/notExists (.toPath file) no-links))

(defn- ^{:stratum 1} temporary! [^File target]
  (.toFile (Files/createTempFile (.toPath (.getParentFile target))
                                 temporary-prefix temporary-suffix private-file-attributes)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} read! [file limit-bytes]
  (when-not (absent? file)
    (protected! file)
    (with-open [stream (Files/newInputStream (.toPath ^File file) read-options)]
      (let [bytes (.readNBytes stream (inc limit-bytes))]
        (when (> (alength bytes) limit-bytes) (boundary/refuse-directory! file))
        (durable/confirm! file ancestry/relative-publication!)
        bytes))))

(defn ^{:stratum 2} write! [target bytes replace?]
  (let [temporary (temporary! target)]
    (cleanup/finish! (partial durable/publish-bytes! temporary bytes
                              (partial publish! temporary target replace?) ancestry/relative-publication!)
                     (fn [] (Files/deleteIfExists (.toPath ^File temporary))))
    (protected! target)
    (durable/confirm! target ancestry/relative-publication!)
    bytes))

(comment (absent? (File. "./runs/absent")))
