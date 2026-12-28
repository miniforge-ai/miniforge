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
(ns ai.miniforge.ledger-store.disk
  "File mechanics of the durable ledger stores, each returning its result
   or a ledger-unavailable anomaly: a key's record and lock files, records
   in the `ledger-store.codec` EDN form, whole-record reads, publication forced to
   stable storage before it returns, by replacement or create-only, and a
   lock held against other threads and processes. A ledger export is one
   such file, written and read whole."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.file-durability.interface :as durability]
   [ai.miniforge.ledger-store.codec :as codec]
   [ai.miniforge.ledger-store.interface.protocol :as ledger]
   [ai.miniforge.ledger-store.printing :as printing]
   [ai.miniforge.ledger-store.refusal :as refusal]
   [malli.core :as m])
  (:import
   [java.io File]
   [java.nio.channels FileChannel]
   [java.nio ByteBuffer]
   [java.nio.charset CharacterCodingException CodingErrorAction StandardCharsets]
   [java.nio.file Files LinkOption NoSuchFileException Path StandardCopyOption StandardOpenOption]
   [java.nio.file.attribute FileAttribute]
   [java.security MessageDigest]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} record-suffix ".edn")

(def ^{:stratum 0} lock-suffix ".lock")

(def ^{:stratum 0} temp-prefix
  "Temporary files sit beside the records, so publishing one is a rename
   within a directory; their suffix keeps them out of `record-files`."
  ".ledger-")

(def ^{:stratum 0} temp-suffix ".tmp")

(def ^{:stratum 0} lock-stripes
  "Monitors this JVM's threads take before a key's file lock, which
   excludes other processes but throws when this JVM already holds it.
   Keys share a stripe by hash, so the monitors stay bounded however many
   keys are written; 64 keeps unrelated keys from queueing behind each
   other in all but heavy concurrent use."
  (vec (repeatedly 64 #(Object.))))

(def ^{:stratum 0} StoredRecord
  "What a record file must hold to be read; anything else is corrupt."
  [:map [:ledger/key vector?] [:ledger/entry [:maybe map?]] [:ledger/revision pos-int?]])

(defn- ^{:stratum 0} error-paths
  "Where an explained value departs from its schema, as plain data."
  [explained]
  (mapv :path (:errors explained)))

(defn ^{:stratum 0} key-name
  "The file name stem for key `k`: one key names the same files in every
   process, whatever printer settings the caller has bound."
  [k]
  (printing/plain-content-hash k))

(def ^{:stratum 0} LedgerKey
  "The keys `key-name` names alike exactly when they are equal, given they
   also read back as written. The content hash names 1N apart from 1, and a
   Date like the Instant for its moment, a float like a double it does not
   equal, a keyword printed with a space like two keywords."
  [:vector [:or :uuid :string :keyword :int]])

(defn- ^{:stratum 0} read-text
  "The UTF-8 text of `file`, or nil only when it does not exist. Malformed
   UTF-8 throws to the I/O boundary rather than reading as replacement
   characters, as does any other failure to read it."
  [^File file]
  (try
    (let [decoder (-> StandardCharsets/UTF_8 .newDecoder
                      (.onMalformedInput CodingErrorAction/REPORT)
                      (.onUnmappableCharacter CodingErrorAction/REPORT))]
      (str (.decode decoder (ByteBuffer/wrap (Files/readAllBytes (.toPath file))))))
    (catch NoSuchFileException _ nil)))

(defn ^{:stratum 0} missing?
  "Whether `file` is known not to exist. False when the lookup fails or a
   file stands where one of its directories should, so a store that cannot
   be reached is never taken for an empty one. (Java 25 calls a path under
   a file missing; Java 21 does not.) The stores remove a record only to
   undo a key's first write, and replace one in a single move. A missing
   record therefore means that no acknowledged write exists, and a read can
   say so without the key's lock."
  [^File file]
  (let [parent (.getParentFile file)]
    (and (Files/notExists (.toPath file) (into-array LinkOption []))
         (or (nil? parent) (.isDirectory parent) (recur parent)))))

(defn- ^{:stratum 0} directory-files
  "The files in `dir`, or none only when it does not exist; a directory
   that cannot be listed throws to the I/O boundary."
  [^File dir]
  (try
    (with-open [stream (Files/newDirectoryStream (.toPath dir))]
      (mapv (fn [^Path path] (.toFile path)) stream))
    (catch NoSuchFileException _ [])))

(defn- ^{:stratum 0} unavailable
  [operation ^File file detail]
  (refusal/reason-anomaly :anomalies.agent-environment/ledger-unavailable
                          {:ledger/operation operation :ledger/path (.getPath file) :ledger/detail detail}))

(defn ^{:stratum 0} misplaced
  "The refusal for the record in `file`, which does not hold key `k`."
  [k ^File file]
  (refusal/reason-anomaly :anomalies.agent-environment/ledger-unavailable
                          {:ledger/key k :ledger/operation :decode
                           :ledger/detail :ledger/misplaced-record :ledger/path (.getPath file)}))

(defn- ^{:stratum 0} lossless-bytes
  "`value` encoded, or nil when the encoding does not read back as `value`
   alone. A value with no UTF-8 form throws to the I/O boundary."
  [value]
  (let [bytes (codec/encode value)]
    (when (= [value] (codec/read-values (String. bytes StandardCharsets/UTF_8)))
      bytes)))

(defn- ^{:stratum 0} unsettled
  "The refusal for key `k` once a write to it failed and its undo failed
   too, so this store cannot tell which record the key holds; else nil.
   `unsettled-keys` belongs to one open store: a store opened later reads
   whatever the disk holds, as it would after a crash."
  [unsettled-keys k]
  (when (contains? @unsettled-keys k)
    (refusal/reason-anomaly :anomalies.agent-environment/ledger-unavailable
                            {:ledger/key k :ledger/detail :ledger/undo-failed})))

(defn- ^{:stratum 0} noting-unsettled!
  "`result`, a write's result for key `k`, after adding `k` to
   `unsettled-keys` when the write's undo failed."
  [unsettled-keys k result]
  (when (get-in result [:anomaly/data :ledger/undo]) (swap! unsettled-keys conj k))
  result)

(defn- ^{:stratum 0} refusal-after-undo
  "`failed`, a write's refusal, once the write was undone with result
   `undo`: unchanged when the undo held, else carrying the undo's anomaly
   data as `:ledger/undo`, since a read may then return the failed write."
  [failed undo]
  (cond-> failed
    (anomaly/anomaly? undo) (assoc-in [:anomaly/data :ledger/undo] (:anomaly/data undo))))

(defn- ^{:stratum 0} move-into-place!
  ^File [^File tmp ^File target]
  (Files/move (.toPath tmp) (.toPath target)
              (into-array StandardCopyOption [StandardCopyOption/ATOMIC_MOVE StandardCopyOption/REPLACE_EXISTING]))
  target)

(defn- ^{:stratum 0} link-into-place!
  "Link `tmp` as `target`, failing when `target` exists, so a file
   published this way is never replaced."
  ^File [^File tmp ^File target]
  (Files/createLink (.toPath target) (.toPath tmp))
  target)

(defn ^{:stratum 0} bytes-digest
  "The SHA-256 of `bytes`, as 64 lowercase hex digits: every byte counts,
   so no two different encodings share one."
  [^bytes bytes]
  (format "%064x" (BigInteger. 1 (.digest (MessageDigest/getInstance "SHA-256") bytes))))

(defn- ^{:stratum 0} locked-call
  "Hold `lock-file`'s file lock, blocking until it is free, while `thunk` runs."
  [^File lock-file thunk]
  (.mkdirs (.getParentFile lock-file))
  (with-open [channel (FileChannel/open (.toPath lock-file)
                                        (into-array StandardOpenOption [StandardOpenOption/CREATE StandardOpenOption/WRITE]))]
    (.lock channel)
    (thunk)))

;------------------------------------------------------------------------------ Layer 1

;; Plain try: this component has no slingshot dependency (rule 211, exemption 1).
(defn ^{:stratum 1} nameable-key?
  "True for a key `key-name` names apart from every unequal key: a
   `LedgerKey` that encodes and reads back as itself. A string holding an
   unpaired surrogate has no UTF-8 form, and the content hash reads it as `?`."
  [k]
  (try
    (and (m/validate LedgerKey k) (some? (lossless-bytes k)))
    (catch Exception _ false)))

(defn- ^{:stratum 1} mismatch
  [^File target record decoded]
  (cond
    (anomaly/anomaly? decoded) decoded
    (not= record decoded) (unavailable :encode target :ledger/round-trip-mismatch)
    :else nil))

(defn- ^{:stratum 1} withdrawn!
  "Remove `file` and force its directory: nil once that is durable, else
   the refusal. A file that cannot be removed throws to the I/O boundary."
  [^File file]
  (Files/deleteIfExists (.toPath file))
  (let [synced (durability/sync-ancestry! (.getParentFile file))]
    (when (anomaly/anomaly? synced) (unavailable :withdraw file (:anomaly/message synced)))))

(defn ^{:stratum 1} settled
  "`thunk`'s result, a read or write of key `k` made holding its lock,
   unless `k` is unsettled; `k` is noted when the thunk was a write whose
   undo failed. Both happen under the lock, so a caller queued behind that
   write is refused rather than reading it."
  [unsettled-keys k thunk]
  (or (unsettled unsettled-keys k) (noting-unsettled! unsettled-keys k (thunk))))

(defn ^{:stratum 1} settled-listing
  "`listing`, read under each key's lock, unless a key is unsettled once it
   is done: then that key's refusal. A key's write can fail while the
   listing waits for its lock, so this is checked after listing."
  [unsettled-keys listing]
  (or (some (partial unsettled unsettled-keys) @unsettled-keys) listing))

(defn- ^{:stratum 1} with-io-failure
  "Run `thunk` at the store's file I/O boundary: a thrown exception becomes
   the ledger being unavailable, naming `operation` and `file`."
  [operation ^File file thunk]
  (try
    (thunk)
    (catch Exception e
      (unavailable operation file (ex-message e)))))

(defn- ^{:stratum 1} moved-noting!
  "`move-into-place!` of `tmp` as `target`, setting `moving?` first: a move
   that throws may still have replaced `target`, but one never attempted
   has not."
  ^File [moving? ^File tmp ^File target]
  (vreset! moving? true)
  (move-into-place! tmp target))

(defn- ^{:stratum 1} linked-noting!
  "`link-into-place!` of `tmp` as `target`, setting `placed?` once the link
   holds: from then on a failed publish has left `target` behind."
  ^File [placed? ^File tmp ^File target]
  (let [linked (link-into-place! tmp target)]
    (vreset! placed? true)
    linked))

(defn- ^{:stratum 1} written-via-temp!
  "Publish `bytes` as `target` through a fresh temporary file, placed by
   `place!` of the temporary and `target`; the temporary is removed
   whether or not it was placed."
  [^File dir ^File target bytes record place!]
  (.mkdirs dir)
  (let [tmp (.toFile (Files/createTempFile (.toPath dir) temp-prefix temp-suffix (into-array FileAttribute [])))]
    (try
      (let [published (durability/publish-bytes! tmp bytes (partial place! tmp target))]
        (if (anomaly/anomaly? published) (unavailable :write target (:anomaly/message published)) record))
      (finally (.delete tmp)))))

(defn ^{:stratum 1} confirm-file!
  "Force `file`, already in place, and its directory ancestry to stable
   storage as a publish does: nil once it is durable, else the refusal."
  [^File file]
  (let [confirmed (durability/confirm! file)]
    (when (anomaly/anomaly? confirmed)
      (unavailable :confirm file (:anomaly/message confirmed)))))

(defn ^{:stratum 1} record-file ^File [dir k] (File. ^File dir (str (key-name k) record-suffix)))

(defn- ^{:stratum 1} lock-file ^File [dir k] (File. ^File dir (str (key-name k) lock-suffix)))

(defn- ^{:stratum 1} lock-beside
  "The lock file of the key whose record file is `record-file`."
  ^File [^File record-file]
  (let [record-name (.getName record-file)]
    (File. (.getParentFile record-file)
           (str (subs record-name 0 (- (count record-name) (count record-suffix))) lock-suffix))))

(defn- ^{:stratum 1} monitor-for
  "The stripe for a lock file, chosen by its key-hash name so every path
   alias of one directory picks the same monitor."
  [^File file]
  (nth lock-stripes (mod (hash (.getName file)) (count lock-stripes))))

(defn- ^{:stratum 1} record-file?
  [^File file]
  (.endsWith (.getName file) record-suffix))

(defn- ^{:stratum 1} record-text [file]
  (try
    (read-text file)
    (catch CharacterCodingException _ (unavailable :decode file :ledger/invalid-utf8))))

(defn- ^{:stratum 1} decode
  "The one record `text` holds, or the store's anomaly: trailing content, a
   value that is not a `StoredRecord`, or a record for another key than the
   file's name is corrupt."
  [^File file text]
  (let [[record :as values] (codec/read-values text)
        explained (m/explain StoredRecord record)
        misplaced? (and (nil? explained) (not= (.getName file) (str (key-name (:ledger/key record)) record-suffix)))]
    (cond
      (next values) (unavailable :decode file :ledger/trailing-content)
      explained (unavailable :decode file (error-paths explained))
      misplaced? (unavailable :decode file :ledger/misplaced-record)
      :else record)))

(defn- ^{:stratum 1} document
  "The one value the text read from `file` holds, or the anomaly for a
   missing file or text that is not exactly one EDN value."
  [^File file text]
  (let [values (some-> text codec/read-values)]
    (cond
      (nil? text) (unavailable :read file :ledger/missing-file)
      (not= 1 (count values)) (unavailable :decode file :ledger/not-one-value)
      :else (first values))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} key-refusal
  "nil for a key a durable store can name, else the refusal: `key-name`
   would give an equal key another file, or an unequal key the same one."
  [k]
  (when-not (nameable-key? k)
    (refusal/reason-anomaly :anomalies.agent-environment/invalid-input
                            {:ledger/key k :ledger/detail :ledger/unnameable-key})))

(defn ^{:stratum 2} record-files
  "Every record file under `dir`; none before the first write, and the
   store's anomaly when the directory cannot be listed."
  [^File dir]
  (with-io-failure :list dir #(filterv record-file? (directory-files dir))))

(defn ^{:stratum 2} round-trip-failure
  "Nil when `record` encodes to bytes that decode back to an equal record
   for `target`, else the store's refusal: an acknowledged write must read
   back as written, so a value with no EDN form, or one EDN reads back as
   another type, is refused before anything is written."
  [^File target record]
  (with-io-failure :encode target #(mismatch target record (decode target (String. (codec/encode record) StandardCharsets/UTF_8)))))

(defn ^{:stratum 2} publish!
  "Write `record` as `target` in place of `previous`, forced to stable
   storage with its directory entry before `record` is returned. A record
   that cannot be encoded losslessly is refused before anything is
   written. A write that fails once it has tried to put `record` in place
   writes `previous` back first, or removes `target` when `previous` is
   the absent record: under the key's lock, no read sees the failed write.
   When that fails too, the refusal says so (`refusal-after-undo`). A write
   that fails earlier, as on a full disk, has nothing to undo."
  [^File dir ^File target record previous]
  (let [moving? (volatile! false)
        write (fn [value place!] (with-io-failure :write target #(written-via-temp! dir target (codec/encode value) value place!)))
        published (write record (partial moved-noting! moving?))]
    (cond
      (not (and (anomaly/anomaly? published) @moving?)) published
      (:ledger/revision previous) (refusal-after-undo published (write previous move-into-place!))
      :else (refusal-after-undo published (with-io-failure :withdraw target (partial withdrawn! target))))))

(defn ^{:stratum 2} write-document!
  "Write `value` alone as `file`, forced to stable storage with its
   directory entry before `value` is returned. A value that does not read
   back as written is refused before anything is written."
  [^File file value]
  (let [target (.getAbsoluteFile file)]
    (with-io-failure :write target
      #(if-let [bytes (lossless-bytes value)]
         (written-via-temp! (.getParentFile target) target bytes value move-into-place!)
         (unavailable :encode target :ledger/round-trip-mismatch)))))

(defn ^{:stratum 2} publish-new!
  "Write `value` alone as `file`, which must not exist yet, forced to
   stable storage with its directory entry before the SHA-256 of the bytes
   written is returned. An existing `file` is never replaced: the write is
   refused instead, as is a value that does not read back as written. A
   publish that fails once its link holds removes `file` again, whatever a
   later lookup says, and only then: a file it did not link stays. When
   the removal fails too, the refusal says so (`refusal-after-undo`)."
  [^File file value]
  (let [target (.getAbsoluteFile file)
        placed? (volatile! false)
        encoded (with-io-failure :encode target
                  #(or (lossless-bytes value) (unavailable :encode target :ledger/round-trip-mismatch)))
        published (if (anomaly/anomaly? encoded)
                    encoded
                    (with-io-failure :write target
                      #(written-via-temp! (.getParentFile target) target encoded (bytes-digest encoded)
                                          (partial linked-noting! placed?))))]
    (if (and (anomaly/anomaly? published) @placed?)
      (refusal-after-undo published (with-io-failure :withdraw target (partial withdrawn! target)))
      published)))

(defn ^{:stratum 2} directory-entries
  "Every entry directly under `dir`; none when `dir` does not exist, and
   the store's anomaly when it cannot be listed."
  [^File dir]
  (with-io-failure :list dir #(directory-files dir)))

(defn ^{:stratum 2} read-document
  "The one EDN value `file` holds, or the anomaly when it is missing,
   unreadable, or holds anything else."
  [^File file]
  (with-io-failure :read file #(document file (read-text file))))

(defn ^{:stratum 2} read-digested
  "`{:ledger/document v :ledger/digest d :ledger/text t}`: the one EDN
   value `file` holds, the SHA-256 of its bytes, and its text; or the
   anomaly `read-document` returns."
  [^File file]
  (with-io-failure :read file
    #(let [text (read-text file)]
       (anomaly/let-ok [value (document file text)]
         {:ledger/document value
          :ledger/digest (bytes-digest (.getBytes ^String text StandardCharsets/UTF_8))
          :ledger/text text}))))

(defn ^{:stratum 2} publish-text-new!
  "Write `text` as new `file` as `publish-new!` writes a value, returning
   the SHA-256 of its UTF-8 bytes; text with no UTF-8 form is refused."
  [^File file text]
  (let [target (.getAbsoluteFile file)]
    (with-io-failure :write target
      #(let [bytes (codec/utf8-bytes text)]
         (written-via-temp! (.getParentFile target) target bytes (bytes-digest bytes) link-into-place!)))))

(defn ^{:stratum 2} with-lock
  "Run `thunk` holding key `k`'s lock in `dir` against every other reader
   and writer, in this process or another; returns its result or the
   lock's anomaly. Reads of a key that has a file hold it too, so a write
   that fails after its file is in place is undone before anyone reads it.
   Taking the lock leaves the key's lock file behind, so a read of a key
   with no file does not (`missing?`)."
  [dir k thunk]
  (let [file (lock-file dir k)
        monitor (monitor-for file)]
    (locking monitor
      (with-io-failure :lock file (partial locked-call file thunk)))))

(defn ^{:stratum 2} with-record-lock
  "`with-lock` for the key whose record file is `record-file`."
  [^File record-file thunk]
  (let [file (lock-beside record-file)
        monitor (monitor-for file)]
    (locking monitor
      (with-io-failure :lock file (partial locked-call file thunk)))))

(defn ^{:stratum 2} read-record
  "The record in `file`, or the store's absent value when there is none.
   Records are only renamed into place, so a read sees a whole one.
   Report corrupt contents as :decode and failed file access as :read."
  [^File file]
  (anomaly/let-ok [text (with-io-failure :read file (partial record-text file))]
    (if text (with-io-failure :decode file (partial decode file text)) ledger/absent)))
