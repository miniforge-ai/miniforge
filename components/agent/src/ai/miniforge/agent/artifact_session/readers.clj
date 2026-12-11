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
(ns ai.miniforge.agent.artifact-session.readers
  "Reading what an artifact session produced: the MCP artifact, worktree
   role artifacts, context misses and reads, and recorded peg answers, on
   the host and inside a capsule."
  (:require
   [ai.miniforge.agent.artifact-session.parsing :as parsing]
   [ai.miniforge.agent.file-artifacts :as file-artifacts]
   [babashka.fs :as fs]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.nio.file CopyOption Files LinkOption OpenOption Path StandardCopyOption)
   (java.nio.file.attribute BasicFileAttributes FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} collect-worktree-artifacts
  "Build the `:worktree-artifacts` map by probing every role file under
   `workdir`/.miniforge/ but those of the roles in `skip-roles`. Returns
   nil when `workdir` is absent so callers can distinguish 'no worktree
   was threaded through' from 'worktree had no role files'."
  [read-role-artifact workdir skip-roles]
  (when workdir
    (into {} (keep #(parsing/read-role-entry read-role-artifact %))
          (remove skip-roles parsing/worktree-roles))))

(defn ^{:stratum 0} role-file-stamps
  "The modification time and size of each `.miniforge/<role>.edn` under
   `workdir`, by role; a role with no file is left out. Taken when a
   session starts, so `stale-roles` can tell the role files the session
   writes from those an earlier session left in the same worktree."
  [workdir]
  (into {}
        (keep (fn [role]
                (let [f (parsing/worktree-artifact-file workdir role)]
                  (when (.isFile f)
                    [role [(.lastModified f) (.length f)]]))))
        parsing/worktree-roles))

(defn ^{:stratum 0} role-file-bytes
  "The bytes of each `.miniforge/<role>.edn` under `workdir`, by role; a
   role with no file is left out. Taken when a session starts, so
   `restore-role-files!` can put the role files back as they were. A
   link at `.miniforge/` or the role file is recorded as `{:link
   :target}`, its target unread, for the restore to put back."
  [workdir]
  (into {}
        (keep (fn [role]
                (let [f (parsing/worktree-artifact-file workdir role)]
                  (if-let [link (first (filter fs/sym-link? [(fs/parent f) f]))]
                    [role {:link (str link) :target (str (fs/read-link link))}]
                    (when (fs/regular-file? f)
                      [role (fs/read-all-bytes f)])))))
        parsing/worktree-roles))

(defn ^{:stratum 0} linked-entry
  "The first entry on the way from `workdir` down to `f` (`workdir`
   itself excluded) that is a symbolic link, or nil. Read without
   following links: a session can replace a role file or `.miniforge/`
   with a link that sends a write or a delete outside the worktree."
  [workdir f]
  (let [^Path root (fs/path workdir)
        ^Path rel  (fs/relativize root (fs/path f))]
    (some (fn [n]
            (let [entry (.resolve root (.subpath rel 0 n))]
              (when (Files/isSymbolicLink entry) entry)))
          (range 1 (inc (.getNameCount rel))))))

(defn ^{:stratum 0} path-identity
  "Where `dir` leads now, links followed: its real path and its file key
   (device and inode, where the file system has them), or nil when it
   cannot be read. `linked-entry` starts below a directory, so comparing
   this is how a directory swapped for a link, or replaced, is seen."
  [dir]
  (try+
   (let [real (.toRealPath ^Path (fs/path dir) (make-array LinkOption 0))
         attrs (Files/readAttributes real BasicFileAttributes (make-array LinkOption 0))]
     {:real (str real) :key (some-> (.fileKey ^BasicFileAttributes attrs) str)})
   (catch Exception _ nil)))

(defn ^{:stratum 0} replace-file!
  "Write `content` (bytes) to `f` through a temp file in its directory,
   then move that over `f` atomically. The move replaces the entry `f`
   names, a link included, and never writes through it. A regular file
   there keeps its POSIX permissions, read without following a link, so a
   tracked 0755 file does not come back as the temp file's 0600."
  [f content]
  (let [^Path dir (fs/path (fs/create-dirs (fs/parent f)))
        nofollow (into-array LinkOption [LinkOption/NOFOLLOW_LINKS])
        perms (when (and (contains? (.supportedFileAttributeViews (.getFileSystem dir)) "posix")
                         (Files/isRegularFile (fs/path f) nofollow))
                (Files/getPosixFilePermissions (fs/path f) nofollow))
        tmp       (Files/createTempFile dir ".restore-" ".tmp" (make-array FileAttribute 0))]
    (try+
     (Files/write tmp ^bytes content (make-array OpenOption 0))
     (some->> perms (Files/setPosixFilePermissions tmp))
     (Files/move tmp (fs/path f) (into-array CopyOption [StandardCopyOption/REPLACE_EXISTING
                                                         StandardCopyOption/ATOMIC_MOVE]))
     (finally (Files/deleteIfExists tmp)))))

(defn ^{:stratum 0} read-capsule-artifact
  "Read artifact EDN from inside the capsule via executor.
   Applies parse-uuid-strings to match host read-artifact behavior."
  [session]
  (let [exec!    (:exec! session)
        result   (exec! (:executor session) (:environment-id session)
                        (str "cat " (file-artifacts/shell-quote (:artifact-path session))) {:workdir (:workdir session)})
        content  (get-in result [:data :stdout] "")]
    (when (seq content)
      (try
        (-> content
            clojure.edn/read-string
            parsing/parse-uuid-strings)
        (catch Exception _ nil)))))

(defn ^{:stratum 0} any-worktree-files-exist?
  "Check if any .miniforge/<role>.edn file exists under workdir without parsing.

   Used in host-mode sessions to distinguish 'truly no files' from 'files existed
   but all failed to parse'. A parse failure emits :warn/worktree-artifact-parse and
   returns nil from read-role-artifact, which causes collect-worktree-artifacts to
   yield an empty map indistinguishable from the no-files case. This function
   inspects the filesystem directly so run-session can suppress the redundant
   :warn/no-artifact-found message when files were present but malformed.

   Not used in capsule mode — the executor would require an additional exec call
   per role to check existence, which is deferred to a future iteration.
   The roles in `skip-roles` are not probed."
  [workdir skip-roles]
  (boolean
   (when workdir
     (some #(.exists (parsing/worktree-artifact-file workdir %))
           (remove skip-roles parsing/worktree-roles)))))

(defn ^{:stratum 0} emit-no-artifact-warning!
  "Emit `:warn/no-artifact-found` after an explicit worktree scan confirms
   both the MCP path and the worktree role files came up empty. Separate fn
   so `run-session` reads as a sequence of named steps and the diagnostic
   stays testable.

   AUDIT NOTE (2026-05-21): An audit of bases/cli/src, components/workflow/src,
   and components/phase-software-factory/src confirmed that no code re-renders
   this WARN at ERROR level in terminal output. The message is emitted to stderr
   via `emit-system-message!` at WARN severity and is passed through as-is by
   the CLI rendering pipeline (workflow_runner/display.clj applies no
   artifact-specific coloring or severity amplification). The plan phase
   delegates artifact handling entirely to `agent/invoke` → `with-session` →
   `run-session`; there is no redundant artifact-presence check at the phase
   layer.

   However, because this message goes to stderr it may be perceived as a
   terminal-level error by users even though it is diagnostic WARN output.
   If the cause is not actionable by the user (e.g. the agent simply used the
   Write-based worktree submission path instead of the MCP submit_artifact
   tool), callers SHOULD suppress this warning — see the `any-file-existed?`
   and `(seq worktree-artifacts)` guards in `run-session` for the suppression
   logic already in place."
  [session workdir]
  (parsing/emit-system-message! :warn/no-artifact-found
                        (:artifact-path session)
                        (str (or workdir "<no-workdir>") "/.miniforge/")
                        (str/join ", " (map name parsing/worktree-roles))))

(defn- ^{:stratum 0} parse-edn-file
  "Read and parse an EDN file with a transform, logging failures consistently."
  [f transform warning-key]
  (parsing/parse-edn-content (slurp f) transform warning-key (.getPath f)))

(defn ^{:stratum 0} read-capsule-worktree-artifact
  "Read a role artifact from <workdir>/.miniforge/<role>.edn inside a capsule.

  Returns the parsed artifact map or nil. Missing files and parse failures are
   treated as non-fatal, matching host-mode read-worktree-artifact behavior."
  [session role]
  (when (and session role)
    (let [path (.getPath (parsing/worktree-artifact-file (:workdir session) role))
          result ((:exec! session) (:executor session) (:environment-id session)
                  (str "cat " (file-artifacts/shell-quote path)) {:workdir (:workdir session)})
          content (get-in result [:data :stdout] "")]
      (when (seq content)
        (parsing/parse-edn-content content
                           (comp parsing/parse-uuid-strings edn/read-string)
                           :warn/capsule-worktree-artifact-parse
                           path)))))

(defn ^{:stratum 0} read-capsule-session-outputs
  "Read artifact.edn, context-misses.edn, context-reads.edn and
   answers.edn from a capsule session in a SINGLE executor round-trip.

   The four files are concatenated by one `cat` chain with
   `capsule-output-boundary` sentinel lines between them, then split back
   apart here. This is how capsule sessions surface `:context-misses` and
   `:context-reads` (Codex SPEC §7.4.2 recorded flows) without adding
   per-file executor round-trips — the batched read costs the same one
   exec call the artifact read already paid.

   Missing files contribute empty segments (`cat` failures are sent to
   /dev/null and the `;` chain continues), which parse to nil. Malformed
   segments emit the same parse WARNs as the host-mode readers.

   The artifact segment is deliberately LAST in the chain: its content is
   agent-authored and may contain arbitrary strings, and the bounded
   split keeps an embedded boundary occurrence inside that final segment
   rather than corrupting the earlier server-written segments — see
   `capsule-output-boundary` for the collision assumption.

   Returns: {:artifact <map-or-nil>
             :context-misses <vector-or-nil>
             :context-reads <vector-or-nil>
             :codex-answers <vector-or-nil>
             :codex-answer-log :absent|:recorded|:unreadable}"
  [session]
  (let [dir          (:dir session)
        misses-path  (str dir "/context-misses.edn")
        reads-path   (str dir "/context-reads.edn")
        answers-path (str dir "/answers.edn")
        sep          (str "; echo; echo " parsing/capsule-output-boundary "; ")
        cmd          (str "cat " (file-artifacts/shell-quote misses-path) " 2>/dev/null"
                          sep
                          "cat " (file-artifacts/shell-quote reads-path) " 2>/dev/null"
                          sep
                          ;; Presence marker before the cat: a
                          ;; present-but-empty answers.edn (write torn
                          ;; before any bytes landed) must read as
                          ;; :unreadable, not :absent — cat output alone
                          ;; cannot tell the two apart.
                          "test -f " (file-artifacts/shell-quote answers-path)
                          " && echo " parsing/capsule-answers-present-marker
                          "; cat " (file-artifacts/shell-quote answers-path) " 2>/dev/null"
                          sep
                          "cat " (file-artifacts/shell-quote (:artifact-path session)) " 2>/dev/null")
        result      ((:exec! session) (:executor session) (:environment-id session)
                     cmd {:workdir (:workdir session)})
        stdout      (get-in result [:data :stdout] "")
        ;; Full-line anchor: the echoed sentinel always stands alone on its
        ;; own line, so a boundary substring embedded mid-line in EDN
        ;; content never splits a segment.
        boundary-re (re-pattern (str "(?m)^"
                                     (java.util.regex.Pattern/quote parsing/capsule-output-boundary)
                                     "$"))
        [misses-part reads-part answers-part artifact-part]
        (mapv str/trim (str/split stdout boundary-re 4))
        {answers-present? :present? answers-content :content}
        (parsing/split-answers-segment answers-part)
        codex-answers (when (seq answers-content)
                        (parsing/parse-edn-content answers-content edn/read-string
                                           :warn/codex-answers-parse answers-path))]
    {:artifact       (when (seq artifact-part)
                       (parsing/parse-edn-content artifact-part
                                          (comp parsing/parse-uuid-strings edn/read-string)
                                          :warn/artifact-parse
                                          (:artifact-path session)))
     :context-misses (when (seq misses-part)
                       (parsing/parse-edn-content misses-part edn/read-string
                                          :warn/context-misses-parse misses-path))
     :context-reads  (when (seq reads-part)
                       (parsing/parse-edn-content reads-part edn/read-string
                                          :warn/context-reads-parse reads-path))
     :codex-answers  codex-answers
     ;; §7.7.2 lost-vs-unanswered: no file is a server that recorded no
     ;; answers; a present file that is empty or fails to parse is a
     ;; torn log.
     :codex-answer-log (parsing/answer-log-state answers-present? codex-answers)}))

(defn ^{:stratum 0} read-capsule-codex-answers
  "Read only answers.edn from a capsule session — the §7.7.2 answer
   channel for read-only agents (the reviewer), whose sessions skip the
   full four-file output read because they promote no artifact. One
   executor round-trip for the one file the session can still have
   produced.

   Returns {:answers <vector-or-nil> :answer-log :absent|:recorded|:unreadable}."
  [session]
  (let [path    (str (:dir session) "/answers.edn")
        ;; Presence marker before the cat — same reasoning as the
        ;; batched reader: a present-but-empty file is a torn log
        ;; (:unreadable), not a missing one (:absent).
        cmd     (str "test -f " (file-artifacts/shell-quote path)
                     " && echo " parsing/capsule-answers-present-marker
                     "; cat " (file-artifacts/shell-quote path) " 2>/dev/null")
        result  ((:exec! session) (:executor session) (:environment-id session)
                 cmd {:workdir (:workdir session)})
        {:keys [present? content]}
        (parsing/split-answers-segment (get-in result [:data :stdout] ""))
        answers (when (seq content)
                  (parsing/parse-edn-content content edn/read-string
                                     :warn/codex-answers-parse path))]
    {:answers    answers
     :answer-log (parsing/answer-log-state present? answers)}))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} restore-role-file!
  "Put the role file `f` back as `original` (bytes, or nil when there
   was none): delete it when the session created it, write `original`
   back when the session rewrote or deleted it, else leave it. A link
   `role-file-bytes` recorded is put back as it was, after whatever the
   session left at its path is deleted without following links."
  [f original]
  (try+
   (if-let [{:keys [link target]} (when (map? original) original)]
     (when-not (and (fs/sym-link? link) (= target (str (fs/read-link link))))
       (if (fs/directory? link {:nofollow-links true}) (fs/delete-tree link) (fs/delete-if-exists link))
       (fs/create-sym-link link target))
     (let [current (when (Files/isRegularFile (fs/path f) (into-array LinkOption [LinkOption/NOFOLLOW_LINKS]))
                     (fs/read-all-bytes f))]
       (cond
         (nil? original) (when current (fs/delete f))
         (not (java.util.Arrays/equals ^bytes original ^bytes current)) (replace-file! f original))))
   (catch Exception _ nil)))

(defn ^{:stratum 1} stale-roles
  "Roles whose role file under `workdir` is as it was before the session:
   the stamp `role-file-stamps` recorded (`stamps`) and the bytes
   `role-file-bytes` recorded (`originals`) both unchanged. An earlier
   session wrote it and this one did not rewrite it, so it is not this
   session's result; a rewrite that keeps the size and the time but not
   the bytes is. Empty when no role file was there before."
  [workdir stamps originals]
  (if (seq stamps)
    (let [now (role-file-stamps workdir)
          now-bytes (role-file-bytes workdir)]
      (into #{}
            (filter #(and (= (get stamps %) (get now %))
                          (= (seq (get originals %)) (seq (get now-bytes %)))))
            (keys stamps)))
    #{}))

(defn ^{:stratum 1} read-worktree-artifact
  "Read a role artifact from <workdir>/.miniforge/<role>.edn if present.

   Container-promotion pattern: an agent submits its phase artifact by
   writing a file into the worktree, and the runtime reads that file
   after the LLM invocation. This lives alongside the MCP-based
   artifact path (`read-artifact`) — the caller decides precedence.

   Arguments:
   - workdir — absolute path to the worktree (may be nil)
   - role    — keyword or string naming the artifact (e.g. :plan → plan.edn)

   Returns: parsed artifact map with UUID types, or nil (missing,
   unreadable, or parse failure — all logged to stderr, never thrown)."
  [workdir role]
  (when (and workdir role)
    (let [f (parsing/worktree-artifact-file workdir role)]
      (when (.exists f)
        (parse-edn-file f
                        (comp parsing/parse-uuid-strings edn/read-string)
                        :warn/worktree-artifact-parse)))))

(defn ^{:stratum 1} read-artifact
  "Read the artifact EDN file from a session directory.

   The MCP artifact is now an optional submission channel. A missing file
   is not an error on its own — the worktree-promoted path
   (.miniforge/<role>.edn) is the primary channel and is checked separately
   by run-session. Returns nil silently when the file is absent so callers
   (result-boundary/normalize-llm-result) can handle nil gracefully.

   Arguments:
   - session - Session map from create-session!

   Returns:
   - Parsed artifact map with proper UUID types, or nil if not found.
     Parse failures (malformed EDN) are still logged via :warn/artifact-parse."
  [session]
  (let [f (io/file (:artifact-path session))]
    (when (.exists f)
      (parse-edn-file f
                      (comp parsing/parse-uuid-strings edn/read-string)
                      :warn/artifact-parse))))

(defn ^{:stratum 1} read-context-misses
  "Read context cache misses from the session directory.

   The MCP server writes context-misses.edn on exit with records of
   every cache miss (files the agent needed but weren't pre-loaded).

   Returns: vector of miss records, or nil if no misses file."
  [session]
  (let [path (str (:dir session) "/context-misses.edn")
        f (io/file path)]
    (when (.exists f)
      (parse-edn-file f edn/read-string :warn/context-misses-parse))))

(defn ^{:stratum 1} read-context-reads
  "Read recorded context_read resolutions from the session directory.

   The MCP server writes context-reads.edn on exit with a record of every
   context_read the agent made, hit or miss — the recorded flows that make
   'did this agent consult its pinned codex landings' an answerable
   question (Codex SPEC §7.4.2).

   Reads the host-local session directory, same as `read-context-misses`.
   Capsule sessions surface the same file through
   `read-capsule-session-outputs`, which batches it into the artifact
   read's single executor round-trip.

   Returns: vector of read records, or nil if no reads file."
  [session]
  (let [path (str (:dir session) "/context-reads.edn")
        f (io/file path)]
    (when (.exists f)
      (parse-edn-file f edn/read-string :warn/context-reads-parse))))

(defn ^{:stratum 1} read-codex-answers
  "Read recorded answer_peg calls from the session directory — the
   explicit half of the Codex §7.7 answer channel (SPEC §7.7.2). The MCP
   server writes answers.edn on exit; no answers means no file.

   Returns {:answers <vector-or-nil> :answer-log :absent|:recorded|:unreadable}
   — the marker keeps a torn log (observations LOST) distinct from a
   session that answered nothing. Capsule sessions surface the same
   channel through `read-capsule-session-outputs` /
   `read-capsule-codex-answers`."
  [session]
  (let [path (str (:dir session) "/answers.edn")
        f (io/file path)
        exists? (.exists f)
        answers (when exists?
                  (parse-edn-file f edn/read-string :warn/codex-answers-parse))]
    {:answers    answers
     :answer-log (parsing/answer-log-state exists? answers)}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} restore-role-files!
  "Put each `.miniforge/<role>.edn` under `workdir` back as `originals`
   (`role-file-bytes` before the session) has it (`restore-role-file!`).
   Run once the session's role files are read: in a repo that does not
   ignore `.miniforge/`, a role file left behind is a change that no fix
   commits. A link on a role file's path (`linked-entry`) other than one
   `originals` recorded is left alone: neither the write nor the delete
   may follow a link out of the worktree. Returns the links left."
  [workdir originals]
  (into []
        (comp (keep (fn [role]
                      (let [f (parsing/worktree-artifact-file workdir role)
                            original (get originals role)
                            linked (linked-entry workdir f)]
                        (if (and linked (not= (str linked) (:link original)))
                          (str linked)
                          (do (restore-role-file! f original)
                              nil)))))
              (distinct))
        parsing/worktree-roles))

(defn ^{:stratum 2} role-reader-for-mode
  "Return a 1-arg fn from role keyword to parsed worktree artifact, picked
   by execution mode. Capsule mode reads through the executor; host mode
   reads directly from `workdir`; an unknown mode yields a no-op reader."
  [mode session workdir]
  (case mode
    :capsule #(read-capsule-worktree-artifact session %)
    :host    #(read-worktree-artifact workdir %)
    (constantly nil)))
