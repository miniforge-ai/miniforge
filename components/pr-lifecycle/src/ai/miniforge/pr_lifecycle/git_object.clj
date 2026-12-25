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
(ns ai.miniforge.pr-lifecycle.git-object
  "Git object bytes, as `git cat-file --batch` writes them, read with no
   git: an object's id, computed from its type and content; a batch
   record; a tree's entries; a commit's tree and parents; an object as a
   loose object file holds it. A 40-digit id is SHA-1's, a 64-digit one
   SHA-256's (`digest-algorithms`)."
  (:require
   [clojure.string :as str])
  (:import
   (java.io ByteArrayOutputStream)
   (java.nio.charset StandardCharsets)
   (java.security MessageDigest)
   (java.util Arrays)
   (java.util.zip DeflaterOutputStream)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} digest-algorithms
  "The hash an object id of each length (in hex digits) is."
  {40 "SHA-1" 64 "SHA-256"})

(def ^{:stratum 0} id-line
  "A commit header line naming an object: its keyword and a 40- or
   64-digit id in either case of hex. Git reads only its repository's own
   length; an id of the other length fails the read that follows."
  #"(tree|parent) ([0-9a-fA-F]{40}|[0-9a-fA-F]{64})")

(def ^{:stratum 0} lowercase-hex
  "A full object id as git prints it: lowercase hex digits only."
  #"[0-9a-f]+")

(def ^{:stratum 0} tree-mode
  "The mode git writes for a tree entry naming a tree."
  "40000")

(def ^{:stratum 0} regular-file-mode
  "The mode git writes for a regular file's tree entry."
  "100644")

(def ^{:stratum 0} executable-mode
  "The mode git writes for an executable file's tree entry."
  "100755")

(def ^{:stratum 0} symlink-mode
  "The mode git writes for a symbolic link's tree entry."
  "120000")

(def ^{:stratum 0} gitlink-mode
  "The mode git writes for a gitlink's (a submodule's) tree entry."
  "160000")

(def ^{:stratum 0} octal-digits
  "A tree entry mode as git parses it: octal digits."
  #"[0-7]+")

(def ^{:stratum 0} mode-digits-read
  "How many of a mode's last octal digits decide how git reads it. Git
   builds the mode digit by digit in a fixed-width integer, dropping the
   high bits, and reads the type and execute bits from the low 16 bits,
   which the last 6 digits (18 bits) hold. The digits before them change
   nothing git reads."
  6)

(def ^{:stratum 0} commit-type-name
  "The type git names a commit object by: in `git cat-file --batch`
   output, and in the header hashed into the commit's id."
  "commit")

(def ^{:stratum 0} tree-type-name
  "The type git names a tree object by, as `commit-type-name`; also the
   keyword of the commit header line that names the commit's tree."
  "tree")

(def ^{:stratum 0} blob-type-name
  "The type git names a blob (a file's content) by, as
   `commit-type-name`."
  "blob")

(def ^{:stratum 0} parent-keyword
  "The keyword of a commit header line that names a parent."
  "parent")

(def ^{:stratum 0} mode-type-mask
  "The bits of a mode that give its type."
  8r170000)

(def ^{:stratum 0} regular-type
  "The type bits of a regular file."
  8r100000)

(def ^{:stratum 0} symlink-type
  "The type bits of a symbolic link."
  8r120000)

(def ^{:stratum 0} tree-type
  "The type bits of a tree."
  8r40000)

(def ^{:stratum 0} owner-execute-bit
  "The owner's execute bit, which makes a regular file executable to git."
  8r100)

(def ^{:stratum 0} reserved-names
  "Tree entry names that name no file of their own."
  #{"" "." ".."})

(def ^{:stratum 0} newline-byte
  "The byte that ends a batch record's header line and the record."
  10)

(def ^{:stratum 0} space-byte
  "The byte that ends a tree entry's mode."
  32)

(def ^{:stratum 0} nul-byte
  "The byte that ends a tree entry's name."
  0)

(defn ^{:stratum 0} hex-text
  "`bs` as lowercase hex, two digits a byte."
  [^bytes bs]
  (format (str "%0" (* 2 (alength bs)) "x") (BigInteger. 1 bs)))

(defn ^{:stratum 0} utf8-text
  "`bs` decoded as UTF-8, or nil when `bs` is not valid UTF-8: the text
   encodes back to other bytes."
  [^bytes bs]
  (let [text (String. bs StandardCharsets/UTF_8)]
    (when (Arrays/equals bs (.getBytes text StandardCharsets/UTF_8))
      text)))

(defn ^{:stratum 0} object-header
  "The header git puts before the content of an object of `type` holding
   `content`, as it hashes and stores the object: `<type> <size>\\0`."
  [type ^bytes content]
  (.getBytes (str type " " (alength content) "\u0000") StandardCharsets/UTF_8))

(defn ^{:stratum 0} byte-index
  "The index of the first byte `b` in `bs` at or after `from`, or nil."
  [^bytes bs b from]
  (loop [i from]
    (cond
      (>= i (alength bs)) nil
      (= b (aget bs i))   i
      :else               (recur (inc i)))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} file-modes
  "The tree entry modes of a file: regular, executable and symbolic link."
  #{regular-file-mode executable-mode symlink-mode})

(defn ^{:stratum 1} canonical-mode
  "The mode git reads tree entry mode `mode` as (git's `canon_mode`): a
   regular file's as `regular-file-mode`, or `executable-mode` with the
   owner's execute bit; a symbolic link's or a tree's as git writes it;
   any other as `gitlink-mode`. Nil when `mode` is not octal. Old git
   wrote 100664 and 040000, which git reads as 100644 and 40000. Only the
   last `mode-digits-read` digits count: a longer mode reads as they
   do."
  [mode]
  (when-let [digits (re-matches octal-digits (str mode))]
    (let [read (subs digits (max 0 (- (count digits) mode-digits-read)))
          bits (Long/parseLong read 8)]
      (condp = (bit-and bits mode-type-mask)
        regular-type (if (zero? (bit-and bits owner-execute-bit)) regular-file-mode executable-mode)
        symlink-type symlink-mode
        tree-type    tree-mode
        gitlink-mode))))

(defn ^{:stratum 1} id-algorithm
  "The digest algorithm of `oid`, a full id in `lowercase-hex`, by its
   length (`digest-algorithms`); nil for anything else."
  [oid]
  (when (and (string? oid) (re-matches lowercase-hex oid))
    (get digest-algorithms (count oid))))

(defn ^{:stratum 1} object-id
  "The id of a git object of `type` holding `content`: `algorithm` over
   its `object-header` and then the content, with no copy of the two
   joined."
  [algorithm type ^bytes content]
  (let [digest (MessageDigest/getInstance algorithm)]
    (.update digest ^bytes (object-header type content))
    (hex-text (.digest digest content))))

(defn ^{:stratum 1} loose-object
  "The bytes of a loose object file holding a git object of `type` with
   `content`: its `object-header` and then the content, zlib-compressed,
   each written to the compressor as it is."
  [type ^bytes content]
  (let [out (ByteArrayOutputStream.)]
    (with-open [deflate (DeflaterOutputStream. out)]
      (.write deflate ^bytes (object-header type content))
      (.write deflate content))
    (.toByteArray out)))

(defn ^{:stratum 1} batch-record
  "{:type :content} of `out`, the bytes `git cat-file --batch` writes for
   one object: `<oid> <type> <size>\\n`, the content, `\\n`. Nil when
   `out` is anything else, such as `<oid> missing`."
  [^bytes out]
  (when-let [newline (byte-index out newline-byte 0)]
    (let [[_id type size] (str/split (String. out 0 (int newline) StandardCharsets/UTF_8) #" ")
          size  (some-> size parse-long)
          start (inc newline)]
      (when (and (nat-int? size)
                 (= (alength out) (+ start size 1))
                 (= newline-byte (aget out (dec (alength out)))))
        (let [content (Arrays/copyOfRange out (int start) (int (+ start size)))]
          {:type    type
           :content content})))))

(defn ^{:stratum 1} tree-entry
  "One entry of tree `content`, as `tree-records` gives it: its mode from
   `at` to the space at `space`, its name from there to the NUL at
   `nul`, and its raw id from there to `end`."
  [^bytes content at space nul end]
  (let [mode (String. content (int at) (int (- space at)) StandardCharsets/UTF_8)
        name (Arrays/copyOfRange content (int (inc space)) (int nul))
        text (utf8-text name)
        key  (String. name StandardCharsets/ISO_8859_1)
        oid  (hex-text (Arrays/copyOfRange content (int (inc nul)) (int end)))]
    {:mode mode
     :name text
     :key  key
     :oid  oid}))

(defn ^{:stratum 1} parent-ids
  "The ids on the `parent` lines at the start of `lines`, a commit's
   header lines after its tree line, lowercased."
  [lines]
  (->> lines
       (map (partial re-matches id-line))
       (take-while (comp #{parent-keyword} second))
       (mapv (comp str/lower-case last))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} tree-records
  "The entries of a tree object's `content` in order, as [{:mode :name
   :key :oid}]: each is `<mode> <name>\\0` and the raw id, `id-bytes`
   long. :key is the name's bytes, one char each (ISO-8859-1), to compare
   names by; :name is the name as UTF-8 text, nil when it is not valid
   UTF-8 (`utf8-text`). Nil when the content ends inside an entry, or
   there is no content."
  [^bytes content id-bytes]
  (when content
    (loop [at 0 entries []]
      (if (= at (alength content))
        entries
        (let [space (byte-index content space-byte at)
              nul   (when space (byte-index content nul-byte (inc space)))
              end   (when nul (+ nul 1 id-bytes))]
          (when (and end (<= end (alength content)))
            (recur end (conj entries (tree-entry content at space nul end)))))))))

(defn ^{:stratum 2} commit-links
  "{:tree :parents} of a commit object's `content`, as `git
   commit-tree` writes it: the tree on the first line, the parents on the
   lines right after it (`parent-ids`), ids lowercased. Nil when the
   first line names no tree. Git reads bytes `commit-tree` does not
   write otherwise: from a last line `parent <id>` with no newline it
   reads no parent, and it refuses a commit whose parent line after the
   first ends in a carriage return, where this reads the parents before
   that line."
  [^bytes content]
  (let [[first-line & more] (str/split (String. content StandardCharsets/UTF_8) #"\n")
        [_ tree-word tree]  (re-matches id-line (str first-line))]
    (when (= tree-type-name tree-word)
      (let [parents (parent-ids more)]
        {:tree    (str/lower-case tree)
         :parents parents}))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; The id of a two-byte blob, as `git hash-object` computes it
  (object-id "SHA-1" blob-type-name (.getBytes "ab" StandardCharsets/UTF_8))

  ;; One `git cat-file --batch` record: {:type "blob" :content <bytes>}
  (batch-record (.getBytes "x blob 2\nab\n" StandardCharsets/UTF_8))

  ;; A mode old git wrote, as git reads it
  (canonical-mode "100664")

  ;; A blob as `git hash-object -w` stores it under objects/<2>/<38>
  (loose-object blob-type-name (.getBytes "ab" StandardCharsets/UTF_8))

  :leave-this-here)
