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
(ns ai.miniforge.gate.no-secrets
  "The :no-secrets gate: fail when a change adds a secret-shaped line.

   The gate scans git objects only, never worktree files, so content and
   line numbers always come from the same bytes:

   1. Snapshot: with a temporary index seeded from HEAD, `git add -A`
      (the staging persistence uses) and `git write-tree` record what a
      commit would publish, clean filters applied.
   2. Each change between two trees -- task base to snapshot, and each
      commit since the base to its first parent, so a merge's own edits
      count -- is listed with `git diff-tree -r -z --no-renames`. Gitlinks
      (mode 160000) have no content here and are skipped. The new blob is
      read with `git cat-file blob`, and its added line numbers come from
      `git diff -U0 --inter-hunk-context=0` between the old and new blob.
   3. The shared secret patterns run over each new blob's whole content
      (a PEM block or a folded header spans lines); a match is reported
      when it touches an added line and exempt only when it lies wholly
      in unchanged lines. Artifact versions not yet written are diffed
      the same way against their path's base text (`git-change/base-text`).

   Git calls are built and run by `git-change` (its namespace docstring
   gives the argv defaults and where git runs), where a nonzero exit, an
   executor error, the deadline, the capture limit or an interrupt reads
   as nil. Findings beat unreadability: any secret found anywhere fails
   the gate with every finding; only when none is found and something
   could not be read is the result :worktree-uninspectable, marked
   :check/from-failed-read. The findings of an artifact version whose own
   base read or diff gave no answer under the check's watch were measured
   against nothing, so they may be text the base already holds: they go in
   a :secrets-detected error of their own, also marked. The registered gate
   wraps this check in `git-change/failing-closed`, which leaves marked
   errors out beside its unfinished denial; `gate/outgoing-secrets` calls
   it directly, with no artifact and no watch.

   The base is `git-change/base-or-head`: the first resolvable of
   `git-change/base-candidates`, then HEAD. With neither an executor nor a
   worktree path, only the artifact is scanned.

   Detection is redaction/pattern-secret-spans: the shared patterns,
   without the payment-card checksum that ordinary numbers in code pass."
  (:require [ai.miniforge.gate.git-change :as git-change :refer [git-argv run]]
            [ai.miniforge.gate.git-change-watch :as watch]
            [ai.miniforge.gate.messages :as msg]
            [ai.miniforge.redaction.interface :as redaction]
            [ai.miniforge.resource-cleanup.interface :as resource-cleanup]
            [babashka.fs :as fs]
            [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private scratch-prefix
  "Name prefix of the temp index file and directory the gate writes, so
   either is recognisable as its own if left behind."
  "mf-no-secrets-")

(defn ^{:stratum 0} raw-changes
  "Entries of `git diff-tree -r -z` raw output:
   {:path :old-mode :new-mode :old :new}. Public for tests."
  [out]
  (for [[meta path] (partition 2 (remove empty? (str/split (str out) #"\u0000")))
        :let [[old-mode new-mode old new] (str/split (subs meta 1) #" ")]]
    {:path path :old-mode old-mode :new-mode new-mode :old old :new new}))

(defn- ^{:stratum 0} every-line
  "The set of every line number of TEXT: a version that is new in full."
  [text]
  (set (range 1 (inc (count (str/split-lines (str text)))))))

(defn- ^{:stratum 0} findings
  "{:file :line} (and :commit, when given) for each secret-shaped match
   in CONTENT that touches an ADDED line number, reported at the first
   added line it covers."
  [path content added commit]
  (let [starts  (into [0] (keep-indexed (fn [i c] (when (= c \newline) (inc i)))) content)
        line-of (fn [offset] (count (take-while #(<= % offset) starts)))]
    (for [[start end] (redaction/pattern-secret-spans content)
          :let [hit (first (filter added (range (line-of start)
                                                (inc (line-of (max start (dec end)))))))]
          :when hit]
      (cond-> {:file path :line hit} commit (assoc :commit commit)))))

(defn- ^{:stratum 0} artifact-versions
  "{path [content ...]} for what the artifact itself carries: its
   :code/files entries, and :content / :artifact/content under
   :artifact/path (nil when absent)."
  [artifact]
  (let [content (or (:content artifact) (:artifact/content artifact))]
    (cond-> (reduce (fn [m {:keys [path content]}]
                      (cond-> m (string? content) (update path (fnil conj []) content)))
                    {} (:code/files artifact))
      (some? content) (update (:artifact/path artifact) (fnil conj [])
                              (if (string? content) content (pr-str content))))))

(defn- ^{:stratum 0} location-text
  "file:line, with the commit's full id for a line found in history. A
   short id can be 12 to 19 digits alone, which redaction reads as a
   payment card number and replaces; a full id, 40 or 64 characters, is
   longer than any card number, so a message that names it can be
   redacted whole and still name the commit."
  [{:keys [file line commit]}]
  (str (or file (msg/t :no-secrets/artifact-content)) ":" line
       (when commit (str " (" commit ")"))))

(defn- ^{:stratum 0} outgoing-commits
  "The commits between BASE and HEAD, oldest first, or nil when they
   cannot be listed."
  [ctx base]
  (some->> (run ctx (git-argv "rev-list" "--reverse" (str base "..HEAD")))
           str/split-lines
           (remove str/blank?)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} snapshot-tree
  "The tree a commit of the worktree would record: a copy of the real
   index (so force-staged ignored files and index flags carry over, as
   they do for persistence's `git add -A`), then `git add -A` into it and
   `git write-tree`. Nil when git cannot build it. The copy lives in the
   git dir and is removed, with the lock file a killed `git add` can leave
   beside it, and with a pending interrupt held off so that the removal
   still runs after one."
  [ctx]
  (when-let [git-dir (some-> (run ctx (git-argv "rev-parse" "--absolute-git-dir")) str/trim not-empty)]
    (let [index (str git-dir "/" scratch-prefix (random-uuid) ".index")
          real  (some-> (run ctx (git-argv "rev-parse" "--git-path" "index")) str/trim not-empty)
          with-index #(concat ["env" (str "GIT_INDEX_FILE=" index)] (apply git-argv %&))]
      (try
        (when (and real
                   (run ctx ["cp" "--" real index])
                   (run ctx (with-index "add" "-A")))
          (some-> (run ctx (with-index "write-tree")) str/trim not-empty))
        (finally
          (resource-cleanup/holding-interrupt
           (partial git-change/cleanup! ctx ["rm" "-f" "--" index (str index ".lock")])))))))

(defn- ^{:stratum 1} artifact-version-findings
  "{:findings [...] :from-failed-read? bool} for TEXT, the artifact's
   version of PATH, against PATH's blob at BASE (every line when there is
   no base blob), diffed on the host in the owner-only TMP.
   :from-failed-read? is true when BASE-FAILED?, the search for BASE gave
   no answer, or a read or the diff of this version gave no answer under
   CTX's watch (`watch/watched-within`): its lines are then measured
   against nothing, and its findings may be text the base already holds."
  [ctx base base-failed? path text tmp name]
  (let [[diff endings] (watch/watched-within ctx #(git-change/version-diff % base path text tmp name))]
    {:findings          (findings path text (if diff (set (map first (git-change/added-lines diff))) (every-line text)) nil)
     :from-failed-read? (boolean (or base-failed? (seq endings)))}))

(defn- ^{:stratum 1} detected
  "The :secrets-detected error for FOUND, findings that name their
   locations and never the matched value."
  [found]
  {:type      :secrets-detected
   :message   (str (msg/t :no-secrets/detected {:locations (str/join ", " (map location-text found))})
                   (when (some :commit found)
                     (str " " (msg/t :no-secrets/in-history))))
   :locations found})

(defn- ^{:stratum 1} changes-findings
  "{:findings [...] :unreadable? bool} for the changes between each
   [old-tree new-tree commit] in PAIRS, tagged with the commit when given."
  [ctx pairs]
  (reduce
   (fn [acc [old-tree new-tree commit]]
     (if-let [out (run ctx (git-argv "diff-tree" "-r" "-z" "--no-renames" old-tree new-tree))]
       (reduce (fn [acc {:keys [path old-mode new-mode old new]}]
                 (let [absent? #(re-matches #"0+" %)
                       skip?   (or (= "160000" new-mode) (absent? new))
                       content (when-not skip? (run ctx (git-argv "cat-file" "blob" new)))
                       added   (cond
                                 (nil? content) nil
                                 (or (absent? old) (= "160000" old-mode)) (every-line content)
                                 :else (some->> (run ctx (git-argv "diff" "-U0" old new))
                                                git-change/added-lines (map first) set))]
                   (cond
                     skip? acc
                     (nil? added) (assoc acc :unreadable? true)
                     :else (update acc :findings into (findings path content added commit)))))
               acc
               (raw-changes out))
       (assoc acc :unreadable? true)))
   {:findings [] :unreadable? false}
   pairs))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} check-no-secrets
  "Gate check (see ns docstring). Findings carry file and line (and the
   commit, for history), never the matched value: the result is logged
   and shown to the agent, so quoting the secret would copy it into both."
  [artifact ctx]
  (let [inspect?  (git-change/checkout? ctx)
        [base base-endings] (if inspect? (watch/watched-within ctx #(git-change/base-or-head artifact %)) [nil #{}])
        snapshot  (when base (snapshot-tree ctx))
        tmp       (git-change/scratch-dir scratch-prefix)
        parts     (try
                    (cond-> (vec (for [[i [path texts]] (map-indexed vector (artifact-versions artifact))
                                       [j text] (map-indexed vector texts)]
                                   (artifact-version-findings ctx base (seq base-endings) path text tmp (str i "-" j))))
                      inspect? (conj (let [commits (when base (outgoing-commits ctx base))]
                                       (cond-> (changes-findings
                                                ctx (concat (when snapshot [[base snapshot nil]])
                                                            (for [sha commits] [(str sha "^1") sha sha])))
                                         (or (nil? snapshot) (nil? commits)) (assoc :unreadable? true)))))
                    (finally (fs/delete-tree tmp)))
        found     (vec (distinct (mapcat :findings (remove :from-failed-read? parts))))
        failed    (vec (remove (set found) (distinct (mapcat :findings (filter :from-failed-read? parts)))))]
    (cond
      (or (seq found) (seq failed))
      {:passed? false
       :errors (cond-> []
                 (seq found)  (conj (detected found))
                 (seq failed) (conj (assoc (detected failed) :check/from-failed-read true)))}

      (some :unreadable? parts)
      {:passed? false
       :errors [{:type                   :worktree-uninspectable
                 :message                (msg/t :no-secrets/uninspectable {:path (git-change/checkout-path ctx)})
                 :check/from-failed-read true}]}

      :else {:passed? true})))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (check-no-secrets {:code/files [{:path "src/a.py"
                                   :content (str "api_key = '" "abcdefgh12" "'")}]} {})
  :leave-this-here)
