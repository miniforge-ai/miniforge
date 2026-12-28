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
(ns ai.miniforge.pr-lifecycle.fix-objects-fixtures
  "Git repositories with objects stored under an id that names other
   bytes, as a process that writes the git dir can make them: a loose
   object rewritten, or a pack whose entry for base's blob holds other
   bytes and carries the fix blob as a delta on it. Also a run of the fix
   loop that changes the repository between its steps."
  (:require
   [ai.miniforge.git-repo-fixtures :as fixtures :refer [git!]]
   [ai.miniforge.pr-lifecycle.fix-head :as fix-head]
   [ai.miniforge.pr-lifecycle.fix-loop :as fix]
   [ai.miniforge.pr-lifecycle.git-object :as git-object]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.fs :as fs]
   [babashka.process :as process]
   [clojure.string :as str])
  (:import
   (java.io ByteArrayInputStream ByteArrayOutputStream)
   (java.nio ByteBuffer)
   (java.nio.charset StandardCharsets)
   (java.security MessageDigest)
   (java.util.zip CRC32 DeflaterOutputStream)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} token-name
  "The start of a line the secret gate flags, built in pieces so that this
   source does not match."
  (str "FAKE_TEST" "_TOKEN" "=" \"))

(def ^{:stratum 0} token-value
  "The value in a flagged line, which alone the gate does not flag."
  "not-a-real-token")

(def ^{:stratum 0} legacy-file-mode
  "A regular file's mode as old git wrote it, which git reads as
   `git-object/regular-file-mode`."
  "100664")

(def ^{:stratum 0} legacy-tree-mode
  "A tree's mode as some tools wrote it, which git reads as
   `git-object/tree-mode`."
  "040000")

(def ^{:stratum 0} overflowing-file-mode
  "A regular file's mode with 22 digits, which git reads as
   `git-object/regular-file-mode`: only its last 6 digits count. All 22
   overflow a long (the first digit alone is 8^21, or 2^63)."
  "1000000000000000100644")

(def ^{:stratum 0} base-name-byte
  "A byte that occurs in no UTF-8 text, ending the name of base's file in
   the case of a name that is not UTF-8."
  0xfe)

(def ^{:stratum 0} fix-name-byte
  "Another byte that occurs in no UTF-8 text, ending the name of the fix's
   file in that case: the two names differ only in this byte."
  0xff)

(def ^{:stratum 0} token-end
  "The end of a flagged line, after the value."
  "\"\n")

(def ^{:stratum 0} pack-header-bytes
  "The length of a pack's header (`PACK`, the version and the entry
   count, four bytes each), where its first entry starts."
  12)

(def ^{:stratum 0} pack-version
  "The pack format version the planted pack is written in."
  2)

(def ^{:stratum 0} index-version
  "The pack index format version the planted index is written in."
  2)

(def ^{:stratum 0} idx-magic
  "The first bytes of a version 2 pack index."
  [0xff 0x74 0x4f 0x63])

(def ^{:stratum 0} fanout-buckets
  "The entries of a pack index's fanout table: one per first id byte."
  256)

(def ^{:stratum 0} blob-entry-kind
  "The pack entry kind of a whole blob."
  3)

(def ^{:stratum 0} delta-entry-kind
  "The pack entry kind of a delta on an earlier entry of the same pack,
   named by its distance back."
  6)

(def ^{:stratum 0} first-size-bits
  "How many of an entry size's low bits a pack entry header's first byte
   holds, after the kind."
  4)

(def ^{:stratum 0} first-size-mask
  "The mask of an entry size's `first-size-bits` low bits."
  15)

(def ^{:stratum 0} more-size-bits
  "How many bits of an entry size each later header byte holds."
  7)

(def ^{:stratum 0} more-size-mask
  "The mask of `more-size-bits` bits."
  127)

(def ^{:stratum 0} more-bit
  "The high bit of a header byte: another byte follows. A distance back
   below it fits in one byte."
  128)

(def ^{:stratum 0} copy-from-base
  "A delta instruction: copy from the base, one byte of offset and one
   byte of size following."
  (bit-or 0x80 0x01 0x10))

(defn ^{:stratum 0} text-bytes
  "The UTF-8 bytes of `text`."
  ^bytes [^String text]
  (.getBytes text StandardCharsets/UTF_8))

(defn ^{:stratum 0} modified
  "A `:code/files` entry: `path` changed to hold `content`."
  [path content]
  {:path path :content content :action :modify})

(defn ^{:stratum 0} parent-line
  "A commit header line naming `oid` as a parent."
  [oid]
  (str git-object/parent-keyword " " oid))

(defn ^{:stratum 0} file-entry
  "A [mode name id] entry for `tree-bytes`: a regular file `name` naming
   blob `oid`."
  [name oid]
  [git-object/regular-file-mode name oid])

(defn ^{:stratum 0} joined
  "The bytes of `parts` (strings or byte arrays), one after another."
  ^bytes [& parts]
  (let [out (ByteArrayOutputStream.)]
    (doseq [part parts]
      (.write out ^bytes (if (string? part) (.getBytes ^String part StandardCharsets/UTF_8) part)))
    (.toByteArray out)))

(defn ^{:stratum 0} unsigned-bytes
  "The bytes of `ns`, each 0 to 255."
  ^bytes [ns]
  (byte-array (map unchecked-byte ns)))

(defn ^{:stratum 0} int-bytes
  "`n` as four big-endian bytes."
  ^bytes [n]
  (.array (.putInt (ByteBuffer/allocate 4) (unchecked-int n))))

(defn ^{:stratum 0} deflated
  "`bs` compressed with zlib, as git stores objects."
  ^bytes [^bytes bs]
  (let [out (ByteArrayOutputStream.)]
    (with-open [z (DeflaterOutputStream. out)]
      (.write z bs))
    (.toByteArray out)))

(defn ^{:stratum 0} sha1
  "The SHA-1 digest of `bs`."
  ^bytes [^bytes bs]
  (.digest (MessageDigest/getInstance "SHA-1") bs))

(defn ^{:stratum 0} crc
  "The CRC-32 of `bs`, as a pack index records it."
  [^bytes bs]
  (let [c (CRC32.)]
    (.update c bs)
    (.getValue c)))

(defn ^{:stratum 0} git-in!
  "Trimmed stdout of `git args` in `dir` with `input` (a string or bytes)
   on stdin."
  [dir input & args]
  (let [in (if (string? input) input (ByteArrayInputStream. input))]
    (str/trim (str (:out (apply process/sh {:dir (str dir) :env (release/local-git-env) :in in}
                                "git" args))))))

(defn ^{:stratum 0} after-first
  "`f`, then `(side-effect)` after its first call only; returns what `f`
   returned. Stands in for a fix-loop step, to change the repository
   right after it."
  [f side-effect]
  (let [done? (atom false)]
    (fn [& args]
      (let [result (apply f args)]
        (when (compare-and-set! done? false true)
          (side-effect))
        result))))

(defn ^{:stratum 0} repo!
  "A temp repository in `object-format` (`fixtures/sha1-format` or
   `fixtures/sha256-format`) with `files` (path to content) committed.
   Returns its path."
  [object-format files]
  (fixtures/repo! (fs/create-temp-dir {:prefix "fix-objects-"}) files object-format))

(defn ^{:stratum 0} id-bytes
  "The raw bytes of the hex id `oid`."
  ^bytes [oid]
  (byte-array (map #(unchecked-byte (Integer/parseInt (apply str %) 16)) (partition 2 oid))))

(defn ^{:stratum 0} first-byte
  "The first byte of the hex id `oid`, 0 to 255."
  [oid]
  (Integer/parseInt (subs oid 0 2) 16))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} real-base
  "Base's settings.txt in the planted-pack case: the value alone."
  (str "prefix line\n" token-value "\nsuffix\n"))

(def ^{:stratum 1} fake-base
  "The bytes the planted pack stores under base's id: `real-base` with
   the value's line blanked, the same length."
  (str "prefix line\n" (apply str (repeat (inc (count token-value)) "\n")) "suffix\n"))

(def ^{:stratum 1} fake-credential
  "A line the secret gate flags: a quoted value assigned to a name ending
   in _TOKEN."
  (str token-name token-value token-end))

(defn ^{:stratum 1} entry-header
  "A pack entry's header: `kind` (`blob-entry-kind` or
   `delta-entry-kind`) and `size`, the size's low `first-size-bits` bits
   in the first byte and `more-size-bits` in each byte after, every byte
   but the last with `more-bit` set."
  ^bytes [kind size]
  (loop [c (bit-or (bit-shift-left kind first-size-bits) (bit-and size first-size-mask))
         n (bit-shift-right size first-size-bits)
         out []]
    (if (zero? n)
      (unsigned-bytes (conj out c))
      (recur (bit-and n more-size-mask) (bit-shift-right n more-size-bits) (conj out (bit-or c more-bit))))))

(defn ^{:stratum 1} delta-bytes
  "A delta on `source` that gives `inserted`, then `value` copied from
   where `source` holds it, then `tail` inserted."
  ^bytes [source inserted value tail]
  (let [sizes (unsigned-bytes [(count source) (count (str inserted value tail)) (count inserted)])
        copy  (unsigned-bytes [copy-from-base (str/index-of source value) (count value) (count tail)])]
    (joined sizes inserted copy tail)))

(defn ^{:stratum 1} index-bytes
  "A version 2 pack index of `entries`, [id offset crc] each, sorted by
   id, for the pack whose checksum is `sum`."
  ^bytes [entries ^bytes sum]
  (let [fanout (for [b (range fanout-buckets)] (count (filter #(<= (first-byte (first %)) b) entries)))]
    (apply joined (unsigned-bytes idx-magic) (int-bytes index-version)
           (concat (map int-bytes fanout)
                   (map (comp id-bytes first) entries)
                   (map (comp int-bytes last) entries)
                   (map (comp int-bytes second) entries)
                   [sum]))))

(defn ^{:stratum 1} forge-loose!
  "Store `content` (bytes) as an object of `type` under `oid` in `dir`'s
   loose objects, in place of what the id names, as a process that writes
   the git dir can."
  [dir oid type ^bytes content]
  (let [file (fs/path dir ".git" "objects" (subs oid 0 2) (subs oid 2))]
    (fs/delete-if-exists file)
    (fs/create-dirs (fs/parent file))
    (fs/write-bytes file (deflated (joined (str type " " (alength content) "\u0000") content)))))

(defn ^{:stratum 1} tree!
  "Store `content` (bytes) as a tree in `dir` as it is, without git's
   checks of a tree's entries. Returns its id."
  [dir ^bytes content]
  (git-in! dir content "hash-object" "-t" git-object/tree-type-name "-w" "--literally" "--stdin"))

(defn ^{:stratum 1} run-fix!
  "Run the fix loop once in `dir`, a checkout of `fixtures/branch`, with a
   generated fix of `files`. `after-check!` runs once the gates first pass
   the fix, and `after-read!` once `fix-head/commit-files` first returns:
   what a process that writes the worktree and the git dir can do between
   the steps. Returns the loop's result."
  [dir files after-check! after-read!]
  (with-redefs-fn
    {#'fix/generate-fix (constantly {:success true :artifact {:code/files files} :metrics {}})
     #'fix/check-fix (after-first fix/check-fix after-check!)
     #'fix-head/commit-files (after-first fix-head/commit-files after-read!)}
    #(fix/run-fix-loop {:task/id (random-uuid)} {:pr/id 1 :pr/branch fixtures/branch}
                       {:type :review-changes} (fn [& _]) {}
                       :worktree-path dir :max-attempts 1)))

(defn ^{:stratum 1} tag!
  "Store a tag of `oid`, an object of `type`, in `dir`, as `git mktag`
   writes it. Returns its id."
  [dir oid type]
  (git-in! dir (str "object " oid "\ntype " type "\ntag t\ntagger t <t@example.com> 0 +0000\n\nt\n") "mktag"))

(defn ^{:stratum 1} blob!
  "Store `content` as a blob in `dir`. Returns its id."
  [dir content]
  (git-in! dir content "hash-object" "-w" "--stdin"))

(defn ^{:stratum 1} tree-commit!
  "A commit on `parent` in `dir` whose top-level tree holds `entries`
   (path to blob id, mode 100644), built without touching the worktree.
   Returns its id."
  [dir parent entries]
  (let [tree (git-in! dir (apply str (for [[path oid] (sort entries)] (str git-object/regular-file-mode " " git-object/blob-type-name " " oid "\t" path "\n")))
                      "mktree")]
    (git! dir "commit-tree" tree "-p" parent "-m" "fix")))

(defn ^{:stratum 1} tree-bytes
  "The bytes of a tree object holding `entries`, [mode name id] each, in
   the order given."
  ^bytes [entries]
  (apply joined (mapcat (fn [[mode name oid]] [(str mode " " name "\u0000") (id-bytes oid)]) entries)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} tree-with-byte-name
  "The bytes of a tree holding `entries` ([mode name id] each, as
   `tree-bytes`), then a file named `a` and the byte `b`, naming blob
   `oid`."
  ^bytes [entries b oid]
  (joined (tree-bytes entries) git-object/regular-file-mode " a" (unsigned-bytes [b]) "\u0000" (id-bytes oid)))

(defn ^{:stratum 2} fix-on-base!
  "A repository whose base holds README and fix.txt (`base\\n`), and a fix
   commit on it with `fixed` at fix.txt: {:dir :base :readme :fix-blob
   :commit}."
  [fixed]
  (let [dir      (repo! fixtures/sha1-format {"README" "readme\n" "fix.txt" "base\n"})
        base     (git! dir "rev-parse" "HEAD")
        readme   (git! dir "rev-parse" "HEAD:README")
        fix-blob (blob! dir fixed)
        commit   (tree-commit! dir base {"README" readme "fix.txt" fix-blob})]
    {:dir dir :base base :readme readme :fix-blob fix-blob :commit commit}))

(defn ^{:stratum 2} plant-pack!
  "Write a pack into `dir` holding `fake-base` under `base-id`, the id of
   `real-base`, and a blob as a delta on that entry: inserted
   `token-name`, then `token-value`'s length copied from where
   `real-base` holds it, then `token-end`. Applied to `real-base`, as the
   remote applies it, the delta
   gives `fake-credential`; applied to the planted entry, a line with no
   value. Returns the id of `fake-credential`."
  [dir base-id]
  (let [delta    (delta-bytes real-base token-name token-value token-end)
        fix-id   (git-in! dir fake-credential "hash-object" "--stdin")
        base-ent (joined (entry-header blob-entry-kind (count fake-base)) (deflated (text-bytes fake-base)))
        offset   (+ pack-header-bytes (alength base-ent))
        back     (- offset pack-header-bytes)
        fix-ent  (joined (entry-header delta-entry-kind (alength delta)) (unsigned-bytes [back]) (deflated delta))
        ents     [base-ent fix-ent]
        body     (apply joined "PACK" (int-bytes pack-version) (int-bytes (count ents)) ents)
        sum      (sha1 body)
        entries  (sort-by first [[base-id pack-header-bytes (crc base-ent)] [fix-id offset (crc fix-ent)]])
        index    (index-bytes entries sum)
        stem     (fs/path dir ".git" "objects" "pack" (str "pack-" (git-object/hex-text sum)))]
    (assert (< back more-bit) "a one-byte distance back")
    (fs/write-bytes (str stem ".pack") (joined body sum))
    (fs/write-bytes (str stem ".idx") (joined index (sha1 index)))
    fix-id))
