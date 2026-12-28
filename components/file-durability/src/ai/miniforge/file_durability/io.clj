;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.io
  "Java filesystem primitives; public calls convert failures at the boundary."
  (:require [ai.miniforge.file-durability.ancestry :as ancestry]
            [ai.miniforge.file-durability.channel :as channel])
  (:import [java.io File]
           [java.nio ByteBuffer CharBuffer]
           [java.nio.charset StandardCharsets]
           [java.nio.file LinkOption StandardOpenOption]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} sync-file! [^File file]
  (with-open [channel (channel/open! file [StandardOpenOption/WRITE LinkOption/NOFOLLOW_LINKS])]
    (channel/force! channel)))

(defn ^{:stratum 0} write-new-text! [file ^String encoded]
  (let [buffer (.encode (.newEncoder StandardCharsets/UTF_8) (CharBuffer/wrap encoded))]
    (channel/write-buffer! file buffer [StandardOpenOption/CREATE_NEW StandardOpenOption/WRITE])))

(defn ^{:stratum 0} write-temporary-bytes! [file bytes]
  (channel/write-buffer! file (ByteBuffer/wrap bytes)
                         [StandardOpenOption/WRITE LinkOption/NOFOLLOW_LINKS]))

(defn ^{:stratum 0} sync-ancestry! [^File directory]
  (ancestry/sync! directory))

(defn ^{:stratum 0} publish-bytes!
  ([file bytes publish!] (publish-bytes! file bytes publish! ancestry/absolute-publication!))
  ([file bytes publish! confirm-ancestry!]
   (with-open [channel (channel/open! file [StandardOpenOption/WRITE StandardOpenOption/TRUNCATE_EXISTING LinkOption/NOFOLLOW_LINKS])]
     (channel/fill-and-force! channel (ByteBuffer/wrap bytes))
     (let [published (publish!)]
       (channel/force! channel)
       (confirm-ancestry! published)
       published))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} confirm!
  ([file] (confirm! file ancestry/absolute-publication!))
  ([file confirm-ancestry!]
   (sync-file! file)
   (confirm-ancestry! file)))

(comment (java.nio.file.Paths/get "." (make-array String 0)))
