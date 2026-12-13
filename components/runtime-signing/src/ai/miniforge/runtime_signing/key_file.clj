;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.runtime-signing.key-file
  "Create-only runtime signing key file, readable only by its owner.

   The key directory is checked before anything is created in it. The key
   is written through the channel that creates its temporary file with
   owner-only permissions, and only if nothing had that name, then
   hard-linked into place, so an existing key is never replaced and the
   key bytes never reach a file another user made. `java.io.File` creation
   applies the process umask, which can leave a new file readable by other
   users. A parent of the key directory replaced between the check and
   the write is not detected.

   Only POSIX owner and mode bits are checked. An ACL that grants another
   user access to the key directory or file is not detected."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.file-durability.interface :as durability]
   [ai.miniforge.runtime-signing.key-material :as material]
   [ai.miniforge.runtime-signing.messages :as msg])
  (:import
   [java.io File]
   [java.nio.charset StandardCharsets]
   [java.nio ByteBuffer]
   [java.nio.channels FileChannel]
   [java.nio.file FileAlreadyExistsException Files LinkOption OpenOption Path
    StandardOpenOption]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} failure [message-key]
  (anomaly/anomaly :unavailable (msg/t message-key) {}))

(defn- ^{:stratum 0} link-into-place!
  "Link `tmp` to `path` unless a key is already there. `load-or-create!`
   forces the directory entry."
  [^Path path ^Path tmp]
  (try (Files/createLink path tmp)
       (catch FileAlreadyExistsException _ nil)))

(defn- ^{:stratum 0} write-new!
  "Create `path` owner-only, failing if anything already has that name,
   and write and force `content` through the same channel, so the bytes
   cannot land in a file someone else put there."
  [posix? ^Path path ^bytes content]
  (with-open [channel (FileChannel/open path #{StandardOpenOption/CREATE_NEW StandardOpenOption/WRITE}
                                        (material/owner-only posix? "rw-------"))]
    (let [buffer (ByteBuffer/wrap content)]
      (while (.hasRemaining buffer) (.write channel buffer))
      (.force channel true))))

(defn- ^{:stratum 0} read-no-follow
  "The file's whole text, opened without following a final symbolic link,
   or nil when it exceeds `material/max-key-file-bytes`."
  [^Path path]
  (with-open [channel (Files/newByteChannel
                       path (into-array OpenOption [StandardOpenOption/READ
                                                    LinkOption/NOFOLLOW_LINKS]))]
    (let [buffer (ByteBuffer/allocate (inc material/max-key-file-bytes))]
      (loop []
        (when (and (.hasRemaining buffer) (pos? (.read channel buffer)))
          (recur)))
      (when (.hasRemaining buffer)
        (String. (.array buffer) 0 (.position buffer) StandardCharsets/UTF_8)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} publish!
  "Write a fresh key beside `path` and link it into place, or refuse a key
   directory `owner` cannot keep to itself before anything is created in
   it. When another process linked its key first, that key stands."
  [posix? owner ^Path path]
  (let [dir (.getParent path)]
    (Files/createDirectories dir (material/owner-only posix? "rwx------"))
    (if-not (material/safe-directory? posix? owner dir)
      (failure :key/unsafe-directory)
      (let [tmp (.resolve dir (str ".runtime-signing-" (random-uuid) ".tmp"))]
        (try
          (write-new! posix? tmp (.getBytes ^String (material/fresh-key-text) StandardCharsets/UTF_8))
          (link-into-place! path tmp)
          (finally (Files/deleteIfExists tmp)))))))

(defn- ^{:stratum 1} read-key [posix? owner ^Path path]
  (let [dir (.getParent path)]
    (cond
      (not (material/safe-directory? posix? owner dir)) (failure :key/unsafe-directory)
      (Files/isSymbolicLink path) (failure :key/linked)
      ;; A FIFO or device would pass the other checks and block the read.
      (not (Files/isRegularFile path material/no-follow)) (failure :key/not-regular)
      (material/exposed? posix? owner path) (failure :key/exposed)
      :else (or (some-> (read-no-follow path) material/parse-key)
                (failure :key/malformed)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} load-or-create!
  "The key bytes in `file`, creating the file when absent, or an anomaly
   when the file is a link, readable by others, or malformed."
  [^File file]
  (try
    (let [path (.toAbsolutePath (.toPath file))
          posix? (material/posix-file-system? path)
          owner (when posix? (material/process-owner))
          published (when-not (Files/exists path material/no-follow)
                      (publish! posix? owner path))
          ;; Forced on every load, not only by the process that linked the
          ;; key: another process's link can be visible here before its
          ;; entry is durable, and a key used to sign must survive a crash.
          ;; Windows cannot open a directory to sync it, so there, as in
          ;; config's file writes, the entry is not forced.
          synced (when (and posix? (not (anomaly/anomaly? published)))
                   (durability/sync-ancestry! (.toFile (.getParent path))))]
      (cond
        (anomaly/anomaly? published) published
        (anomaly/anomaly? synced) (failure :key/unsynced)
        :else (read-key posix? owner path)))
    (catch Exception _ (failure :key/unreadable))))

(comment
  (load-or-create! (File. "/tmp/runtime-signing.key")))
