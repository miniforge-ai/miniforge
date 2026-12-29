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
(ns ai.miniforge.gate.git-change
  "What a change does to a file, read from git: the base, diff and
   changed-path helpers the :no-secrets, :syntax and policy-pack gates
   share.

   Every git call is built by `git-argv` (--literal-pathspecs, unquoted
   paths, no hooks, and for diff --no-textconv --no-ext-diff --text --no-color
   --inter-hunk-context=0) and run by `run`, where a nonzero exit, an
   executor error, the deadline, the capture limit or an interrupt reads
   as nil. Git runs where the checkout is: through :execution/execute-fn in
   :execution/capsule-workdir for governed runs, else on the host in
   :execution/worktree-path under `subprocess/run-bounded`, with
   :execution/git-env as its whole environment when the context gives one
   (otherwise it inherits this process's, where a GIT_DIR or GIT_WORK_TREE
   would point it at another checkout).

   The base is the first resolvable of the artifact's :code/base-refs and
   the context's :execution/task-base-refs (both the implement phase's
   resume-aware candidates), then the environment's base SHA. A candidate
   whose read ends without exiting ends the search with no base.

   A gate check wrapped by `failing-closed` denies when one of its calls
   gave no answer: it ended without exiting (the deadline, the capture
   limit, an interrupt), could not start, or exited outside the exits its
   caller reads as answers. The denial's error is marked
   :check/unfinished. It first reads where the checkout sits in its
   repository (`git rev-parse --show-prefix`), and a checkout below the
   repository's top is refused, naming the prefix. A cleanup command after
   the reads runs through `cleanup!`, under its own bound and outside that
   watch."
  (:require [ai.miniforge.gate.git-change-runner :as runner]
            [ai.miniforge.gate.git-change-watch :as watch]
            [ai.miniforge.gate.messages :as messages]
            [ai.miniforge.gate.shell-quote :as shell-quote]
            [ai.miniforge.gate.timeouts-config :as timeouts-config]
            [ai.miniforge.logging.interface :as log]
            [ai.miniforge.resource-cleanup.interface :as cleanup]
            [babashka.fs :as fs]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [slingshot.slingshot :refer [try+]])
  (:import (java.util Base64)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} regular-file-cat
  "A POSIX sh script printing $1 only when it is a regular file, following
   links. Anything else exits unopened: 3 when $1 is shown not to be one,
   4 when it cannot be. It is shown when its stat succeeds and finds
   something else (a directory, a FIFO, a device, or a link to one), or
   when it is not there: no link, and the nearest ancestor that is there
   is a directory the reader can search, or is not a directory. A link
   whose target does not resolve (dangling, a loop, or under a directory
   the reader cannot search, which `test` cannot tell apart) exits 4, as
   does a path whose nearest ancestor is such a link or a directory the
   reader cannot search. `test` cannot see why a stat failed, so a name a
   searchable directory refuses for another reason, such as an I/O error,
   reads as not there. A read that fails exits as cat does. A FIFO blocks
   its reader until a writer comes, and a device such as /dev/zero never
   ends. A relative $1 is read as ./$1, so a file named `-` is that file,
   not cat's standard input."
  (str "f=$1; case $f in /*) ;; *) f=./$f ;; esac; [ -f \"$f\" ] && exec cat -- \"$f\"; "
       "[ -e \"$f\" ] && exit 3; [ -L \"$f\" ] && exit 4; "
       "d=$f; while :; do case $d in */*) d=${d%/*}; d=${d:-/} ;; *) d=. ;; esac; "
       "[ -e \"$d\" ] || [ -L \"$d\" ] || [ \"$d\" = . ] || [ \"$d\" = / ] && break; done; "
       "[ -d \"$d\" ] && [ -x \"$d\" ] && exit 3; [ -e \"$d\" ] && [ ! -d \"$d\" ] && exit 3; exit 4"))

(def ^{:stratum 0} answer-exits
  "The exits of a read run by `answer-argv` that are answers: 0, and 3
   for its command's exit 1, which git grep, rev-parse --verify --quiet
   and merge-base give when they find nothing. An executor can report a
   failure of its own as exit 1, so a bare 1 is not an answer."
  #{0 3})

(defn ^{:stratum 0} answer-argv
  "ARGV run by sh, which exits as ARGV does except for 1, given as 3, and
   3, given as 2 (`answer-exits`)."
  [argv]
  (into ["sh" "-c" "\"$@\"; e=$?; case $e in 1) exit 3;; 3) exit 2;; esac; exit $e" "sh"] argv))

(defn ^{:stratum 0} checkout-file-script
  "A POSIX sh script running READ, a command given the file as its last
   argument, on $1, a path relative to the working directory, only when it
   resolves (`realpath`, links followed) to a regular file under that
   directory; anything else exits nonzero unopened. `./` keeps a name that
   starts with `-` from being read as an option (busybox `realpath` takes
   no `--`). `$(...)` drops trailing line breaks, which would cut a
   resolved name ending in one down to another file's; the `x` sentinel
   keeps them, `${f%?x}` drops only `realpath`'s own, and a resolved path
   with a line break left is refused (exit 4). READ is a parameter, so a
   script built with another read keeps every check."
  [read]
  (str "root=$(realpath .) && f=$(realpath \"./$1\" && printf x) && f=${f%?x} && "
       "case \"$f\" in *\"\n\"*) exit 4 ;; \"$root\"/*) test -f \"$f\" && exec " read " \"$f\" ;; *) exit 3 ;; esac"))

(def ^{:stratum 0} base64-head
  "A read for `checkout-file-script`: at most $2 bytes of the file, written
   in base64. The executors hand stdout back decoded as UTF-8, where a
   malformed byte becomes U+FFFD; base64 keeps the bytes as read. It exits
   0 only when head and base64 both do: POSIX sh has no pipefail, so
   head's status comes back as `s`, and a head that failed partway never
   reads as a whole, shorter file."
  (str "sh -c 'exec 4>&1; s=$( { { head -c \"$0\" \"$1\"; echo $? >&3; } | base64 >&4; } 3>&1 )"
       " && [ \"$s\" = 0 ]' \"$2\""))

(defn ^{:stratum 0} decode-base64
  "The bytes `out`, `base64-head`'s output, encodes, or nil when, its line
   breaks removed, it is not strict base64: any other character refuses it."
  [^String out]
  (try+
    (.decode (Base64/getDecoder) ^String (str/replace out #"[\r\n]" ""))
    (catch IllegalArgumentException _ nil)))

(def ^{:stratum 0} capsule-read-timeout-ms
  "How long `capsule-file-head` lets one read run in the capsule, from
   config/gate/timeouts.edn (`timeouts-config`). Without a deadline a FIFO
   swapped in by a process the agent left running would hold the phase or
   gate until the executor's own bound."
  (:gate/capsule-read-timeout-ms timeouts-config/timeouts))

(defn- ^{:stratum 0} capsule-exec
  "The result of COMMAND run through a governed CTX's :execution/execute-fn
   in :execution/capsule-workdir (the executor's default when absent),
   within TIMEOUT-MS; nil when it throws. An Error or an interrupt
   propagates, even one the exception carries as its cause, as the exec
   fns wrap it (`cleanup/fatal-cause`); an interrupt with the thread's flag
   set again. So does an interrupt the exec fn returns as a result with
   the flag set, as the runtime's command transport does, rather than a
   read that found nothing."
  [ctx command timeout-ms]
  (let [wd (get ctx :execution/capsule-workdir)
        r  (try+
             ((get ctx :execution/execute-fn) (get ctx :execution/executor) (get ctx :execution/environment-id)
                                              command
                                              (cond-> {:timeout-ms timeout-ms} wd (assoc :workdir wd)))
             ;; Object, not Exception: try+ hands a thrown ex-info's data map to
             ;; the selectors, which an Exception selector does not match.
             (catch Object _
               (when-let [fatal (cleanup/fatal-cause (:throwable &throw-context))]
                 (cleanup/propagate! fatal))
               nil))]
    (when (.isInterrupted (Thread/currentThread))
      (cleanup/propagate! (InterruptedException.)))
    r))

(defn- ^{:stratum 0} completed-stdout
  "An executor result's stdout when the command ran and exited 0, else nil."
  [result]
  (when (and (:ok? result) (= 0 (get-in result [:data :exit-code])))
    (get-in result [:data :stdout] "")))

(defn ^{:stratum 0} relative-path?
  "True when PATH is a non-blank string naming a file under the checkout:
   not absolute and with no `..` segment. A line break passes, as git
   allows one in a name: for a read that passes the name as one argument
   and lists names NUL-delimited."
  [path]
  (and (string? path)
       (not (str/blank? path))
       (not (str/starts-with? path "/"))
       (not-any? #{".."} (str/split path #"/"))))

(defn ^{:stratum 0} listed-name
  "PATH as `git ls-tree` prints the name of what it lists: with its empty
   and `.` segments dropped, so `./src/a.clj`, `src//a.clj` and
   `src/./a.clj` are each src/a.clj."
  [path]
  (str/join "/" (remove #{"" "."} (str/split path #"/"))))

(defn ^{:stratum 0} checkout?
  "True when CTX names a checkout to read: an executor (a governed run) or
   a worktree path (a local run)."
  [ctx]
  (boolean (or (get ctx :execution/execute-fn) (get ctx :execution/worktree-path))))

(defn ^{:stratum 0} checkout-path
  "Where CTX's checkout is, as a message names it: the capsule workdir of a
   governed run, else the worktree path."
  [ctx]
  (str (or (get ctx :execution/capsule-workdir) (get ctx :execution/worktree-path))))

(defn ^{:stratum 0} run
  "Run ARGV where CTX's checkout is and return its stdout, or nil when it
   cannot be run, is still running at :gate/git-timeout-ms
   (config/gate/timeouts.edn), outgrows subprocess's capture limit, or
   exits outside OK-EXITS (default 0). A call that ends any of these ways
   gives no answer, and is noted in a context `failing-closed` gives
   (`watch/noted`). Through :execution/execute-fn in
   :execution/capsule-workdir (the executor's default when absent) for
   governed runs; otherwise on the host under `subprocess/run-bounded`, in
   :execution/worktree-path when present, with :execution/git-env (a map)
   as the whole environment when present. On an interrupted thread it
   starts nothing and returns nil. An interrupt while the call waits ends
   it and returns nil too, unless the command had already exited, when
   its output can still come back. Either way the thread's interrupt flag
   stays set, so the next call starts nothing."
  ([ctx argv] (run ctx argv #{0}))
  ([ctx argv ok-exits]
   (let [r (watch/noted ctx (runner/attempt ctx argv (:gate/git-timeout-ms timeouts-config/timeouts)) ok-exits)]
     (when (contains? ok-exits (:exit r))
       (str (:out r))))))

(defn- ^{:stratum 0} cleanup-ending
  "How R, a cleanup command's result from `runner/attempt`, ended, as the
   cleanup-failed message names it. Nil R, an executor that threw, reads
   as not started."
  [r]
  (let [outcome (get r :outcome :not-started)
        bound   (:gate/cleanup-timeout-ms timeouts-config/timeouts)]
    (cond
      (= :exited outcome)                           (messages/t :git-change/exited {:exit (get r :exit)})
      (contains? watch/unfinished-outcomes outcome) (watch/reason bound outcome)
      :else                                         (messages/t :git-change/not-started))))

(defn ^{:stratum 0} watch-only
  "CTX with only what `failing-closed` added to it: the context for a call
   that runs in this process's directory but still counts for the check."
  [ctx]
  (watch/watch-of ctx))

(defn ^{:stratum 0} unfinished-denial
  "The denial of a check whose calls gave no answer, ending with ENDINGS
   (`watch/ending`): one error of TYPE whose MESSAGE-KEY text names the
   reasons. The text is also its :check/unfinished, so no phase asks the
   implementer to fix it."
  [type message-key endings]
  (let [reasons (map (partial watch/reason (:gate/git-timeout-ms timeouts-config/timeouts)) (sort-by str endings))
        text    (messages/t message-key {:reasons (str/join "; " reasons)})]
    {:passed? false
     :errors  [{:type type :message text :check/unfinished text}]}))

(defn ^{:stratum 0} below-top-denial
  "The denial of a check whose checkout, at PATH, is PREFIX below its
   repository's top: one :checkout-below-top error naming the checkout
   and the prefix, its text also its :check/unfinished."
  [path prefix]
  (let [text (messages/t :git-change/below-top {:path path :prefix prefix})]
    {:passed? false
     :errors  [{:type :checkout-below-top :message text :check/unfinished text}]}))

(defn ^{:stratum 0} marked-per-run
  "CHECK's result for ARTIFACT on CTX with every error marked
   :check/from-failed-read when one of the run's watched calls gave no
   answer (`watch/unfinished?`): for a check that marks its
   errors per run, not per read."
  [check artifact ctx]
  (cond-> (check artifact ctx)
    (watch/unfinished? ctx) (update :errors (partial mapv #(assoc % :check/from-failed-read true)))))

(defn ^{:stratum 0} git-argv
  "The argv for `git SUB ARGS` with the safe defaults every call gets."
  [sub & args]
  ;; --no-replace-objects: a push sends the original objects, so the scan
  ;; must not read through a local refs/replace substitute.
  ;; core.hooksPath=/dev/null: the checkout's config can name hooks, and
  ;; `git add` runs post-index-change; no hook exists below /dev/null.
  ;; core.fsmonitor=false: the config can also name an fsmonitor hook.
  ;; protocol.ext.allow=never: an ext:: remote runs a shell command.
  (concat ["git" "--no-replace-objects" "--literal-pathspecs" "-c" "core.quotePath=false"
           "-c" "core.hooksPath=/dev/null" "-c" "core.fsmonitor=false"
           "-c" "protocol.ext.allow=never" sub]
          (when (= "diff" sub)
            ["--no-textconv" "--no-ext-diff" "--text" "--no-color" "--inter-hunk-context=0"])
          args))

(defn ^{:stratum 0} added-lines
  "[line-number text] for each line a zero-context unified diff adds,
   numbered in the new version."
  [diff]
  (loop [[line & more] (str/split-lines (str diff)) n nil acc []]
    (cond
      (nil? line) acc
      (str/starts-with? line "@@") (recur more (some-> (re-find #"\+(\d+)" line) second parse-long) acc)
      (and n (str/starts-with? line "+")) (recur more (inc n) (conj acc [n (subs line 1)]))
      ;; A context line still occupies a line of the new version.
      (and n (str/starts-with? line " ")) (recur more (inc n) acc)
      :else (recur more n acc))))

(def ^{:stratum 0} ^:private hunk-header
  "A unified diff's hunk header, `@@ -a[,r] +s[,n] @@`. Its groups are r,
   the lines the hunk removes; s, where it starts in the new version; and
   n, the lines it adds. Git leaves out a count of one."
  #"^@@ -\d+(?:,(\d+))? \+(\d+)(?:,(\d+))? @@")

(defn- ^{:stratum 0} hunk-touched-lines
  "The new version's lines one hunk touches, from its `hunk-header`
   groups: the lines it adds and, when it removes more lines than it
   adds, the lines on either side of them, since a removed line with none
   in its place leaves no line of its own. A hunk that adds nothing names
   the line just before its removal, so that line and the next are its
   sides."
  [[_ removed start added]]
  (let [start   (parse-long start)
        added   (if added (parse-long added) 1)
        removed (if removed (parse-long removed) 1)
        sides   (if (zero? added) [start (inc start)] [(dec start) (+ start added)])]
    (cond-> (range start (+ start added))
      (> removed added) (concat sides))))

(defn ^{:stratum 0} scratch-dir
  "A fresh temp directory named from PREFIX that only its owner can enter,
   created with that mode in one step: the base and artifact copies
   written into it can hold the very credentials a gate looks for."
  [prefix]
  (fs/file (fs/create-temp-dir {:prefix prefix
                                :posix-file-permissions "rwx------"})))

(defn ^{:stratum 0} base-candidates
  "Refs to try, in order, for the commit the change is measured from. HEAD
   is not among them: once the implement phase commits, HEAD holds the
   change itself, so a caller that falls back to it says so."
  [artifact ctx]
  (concat (:code/base-refs artifact)
          (:execution/task-base-refs ctx)
          (some-> (get-in ctx [:execution/environment-metadata :base-sha]) vector)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} checkout-relative-path?
  "True when PATH is `relative-path?` and holds no line break."
  [path]
  (and (relative-path? path)
       (not (re-find #"[\r\n]" path))))

(defn ^{:stratum 1} touched-lines
  "The set of the new version's line numbers a zero-context unified DIFF
   touches (see `hunk-touched-lines`). A line of the new version not in
   the set stands in the old version too, and no hunk next to it removes
   more lines than it adds."
  [diff]
  (into #{}
        (comp (keep (partial re-find hunk-header)) (mapcat hunk-touched-lines) (filter pos?))
        (str/split-lines (str diff))))

(defn ^{:stratum 1} resolve-base
  "The commit the first resolvable candidate names, or nil. A range
   `A...B` (a resumed workspace) resolves to the merge base of A and B,
   once each side names a commit. Each read runs by `answer-argv` and is
   noted as `run` notes one, git's exit 1 being an answer: no such
   commit, or no merge base. One that gives no answer (`watch/ending`)
   ends the search with nil, so no later candidate, another commit,
   becomes the base."
  [ctx candidates]
  (reduce (fn [_ ref]
            (let [[a b] (str/split ref #"\.\.\." 2)
                  answer (fn [argv]
                           (let [r (watch/noted ctx (runner/attempt ctx (answer-argv argv)
                                                                    (:gate/git-timeout-ms timeouts-config/timeouts))
                                                answer-exits)]
                             (if (watch/ending r answer-exits)
                               ::stopped
                               (when (= 0 (:exit r)) (not-empty (str/trim (str (:out r))))))))
                  commit #(answer (git-argv "rev-parse" "--verify" "--quiet" (str % "^{commit}")))
                  sha    (if b
                           (let [from (commit a)
                                 to   (when (string? from) (commit b))]
                             (cond
                               (some #{::stopped} [from to]) ::stopped
                               (string? to)                  (answer (git-argv "merge-base" from to))))
                           (commit ref))]
              (cond
                (= ::stopped sha) (reduced nil)
                sha               (reduced sha))))
          nil
          (filter #(and (string? %) (not (str/blank? %))) candidates)))

(defn ^{:stratum 1} changed-paths
  "The paths CTX's checkout changes against BASE and still holds: tracked
   files whose content differs from BASE's, committed or not, and untracked
   files git does not ignore, each once. Nil when git cannot list either."
  [ctx base]
  (let [tracked   (run ctx (git-argv "diff" "-z" "--name-only" "--no-renames" "--diff-filter=d" base "--"))
        untracked (run ctx (git-argv "ls-files" "-z" "--others" "--exclude-standard"))]
    (when (and tracked untracked)
      (->> (concat (str/split tracked #"\u0000") (str/split untracked #"\u0000"))
           (remove empty?)
           distinct
           vec))))

(defn ^{:stratum 1} file-read
  "{:text :failed?} for PATH in CTX's checkout. :text is its content when
   PATH is a regular file (following links), else nil. Shown not to be
   one (`regular-file-cat`'s exit 3) is an answer, :failed? false; a path
   that cannot be shown either way and a read that fails are :failed?
   true, and noted as `run` notes one (`watch/noted`)."
  [ctx path]
  (let [answers #{0 3}
        r       (watch/noted ctx (runner/attempt ctx ["sh" "-c" regular-file-cat "sh" path]
                                                 (:gate/git-timeout-ms timeouts-config/timeouts))
                             answers)]
    {:text    (when (= 0 (:exit r)) (str (:out r)))
     :failed? (some? (watch/ending r answers))}))

(defn ^{:stratum 1} base-text
  "PATH's content at BASE, or nil when BASE has no blob at PATH or git
   cannot read it. `git ls-tree -z` lists PATH first and prints nothing
   for a path BASE does not hold, so a new file is an answer, not a
   failed read; only a blob listed under PATH's `listed-name` is read, by
   that name. Nil, with no git run, for a path that is not
   `relative-path?`. A CTX holding
   :execution/base-texts (path -> text), the base contents its caller
   read and checked itself, is answered from that map alone, nil for a
   path it does not hold: git shows whatever is stored under an id,
   which need not be what the id names."
  [ctx base path]
  (when (and base path)
    (if (contains? ctx :execution/base-texts)
      (get-in ctx [:execution/base-texts path])
      (when-let [listed (when (relative-path? path)
                          (some #(let [[meta listed] (str/split % #"\t" 2)]
                                   (when (and (= (listed-name path) listed) (str/includes? meta " blob ")) listed))
                                (some-> (run ctx (git-argv "ls-tree" "-z" base "--" path)) (str/split #"\u0000"))))]
        (run ctx (git-argv "cat-file" "blob" (str base ":" listed)))))))

(defn ^{:stratum 1} cleanup!
  "Run ARGV, a cleanup command such as a removal, where CTX's checkout is,
   as `run` does, but under :gate/cleanup-timeout-ms
   (config/gate/timeouts.edn) and outside any `failing-closed` watch, so
   how it ends never changes a gate's verdict. Any ending but exit 0 is
   logged as a cleanup failure on CTX's :execution/logger. Returns nil."
  [ctx argv]
  (let [r (runner/attempt ctx argv (:gate/cleanup-timeout-ms timeouts-config/timeouts))]
    (when-not (= 0 (get r :exit))
      (log/warn (get ctx :execution/logger) :gate :gate/cleanup-failed
                {:message (messages/t :git-change/cleanup-failed {:command (str/join " " argv)
                                                                  :ending  (cleanup-ending r)})
                 :data    {:argv argv :outcome (get r :outcome) :exit (get r :exit)}}))
    nil))

(defn ^{:stratum 1} checked
  "CHECK's result for ARTIFACT on CTX, or, when a call `run` made for it
   gave no answer, `unfinished-denial` of TYPE and MESSAGE-KEY with
   the result's errors that a completed read found: those without
   :check/from-failed-read, which a check sets on an error a failed or
   unfinished read made. When CTX names a checkout, CHECK runs only once
   `git rev-parse --show-prefix` gives an empty prefix there: a prefix
   gives `below-top-denial`, and a read with no answer the unfinished
   denial, never an empty prefix."
  [check type message-key artifact ctx]
  (let [[result outcomes]
        (watch/watched ctx (fn [ctx]
                             (let [prefix (if (checkout? ctx)
                                            (some-> (run ctx (git-argv "rev-parse" "--show-prefix")) str/trim-newline)
                                            "")]
                               (cond
                                 (nil? prefix)  {:passed? false :errors []}
                                 (seq prefix)   (below-top-denial (checkout-path ctx) prefix)
                                 :else          (check artifact ctx)))))]
    (if (seq outcomes)
      (update (unfinished-denial type message-key outcomes) :errors into
              (remove :check/from-failed-read) (get result :errors))
      result)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} file-text
  "PATH's content in CTX's checkout, or nil when PATH is not a regular file
   (following links) or cannot be read (`file-read`)."
  [ctx path]
  (:text (file-read ctx path)))

(defn ^{:stratum 2} capsule-file-head
  "At most MAX-BYTES plus one byte of PATH in a governed CTX's capsule
   checkout: `checkout-file-script` with `head -c`, run through
   :execution/execute-fn in :execution/capsule-workdir (the executor's
   default when absent). Only a regular file that resolves inside the
   checkout is read, and a large file never reaches the host whole; the
   byte past the cap tells a caller a file it must cut from one that fits.
   Nil, with nothing run, for a path that is not `checkout-relative-path?`;
   nil when the read fails, exits nonzero, outlasts
   `capsule-read-timeout-ms` or throws. Unlike `run`, an Error or an
   interrupt propagates, even as an exception's cause (`capsule-exec`)."
  [ctx path max-bytes]
  (when (checkout-relative-path? path)
    (let [script (checkout-file-script "head -c \"$2\"")]
      (completed-stdout
       (capsule-exec ctx (shell-quote/command-line ["sh" "-c" script "sh" path (str (inc max-bytes))])
                     capsule-read-timeout-ms)))))

(defn ^{:stratum 2} capsule-file-bytes
  "`capsule-file-head`'s read of PATH as the bytes it holds: at most
   MAX-BYTES plus one, sent as `base64-head` writes them, so a caller
   counts the bytes read, not their decoded text. Nil when
   `capsule-file-head` would be, or when the output, its line breaks
   removed, is not strict base64: any other character refuses it. Base64
   is a third longer, so a read past the exec's capture limit fails too."
  [ctx path max-bytes]
  (when (checkout-relative-path? path)
    (some-> (completed-stdout
             (capsule-exec ctx (shell-quote/command-line ["sh" "-c" (checkout-file-script base64-head)
                                                          "sh" path (str (inc max-bytes))])
                           capsule-read-timeout-ms))
            decode-base64)))

(defn ^{:stratum 2} failing-closed
  "CHECK as a gate check (fn [artifact ctx]) that is `checked`: a check
   that could not read what it checks has not passed."
  [check type message-key]
  (partial checked check type message-key))

(defn ^{:stratum 2} base-or-head
  "The commit a gate that reads CTX's checkout measures it from: the first
   resolvable of `base-candidates`, then HEAD, so a run with no resolvable
   base still has its uncommitted and untracked changes read. Nil when not
   even HEAD resolves, or a candidate's read gives no answer."
  [artifact ctx]
  (resolve-base ctx (concat (base-candidates artifact ctx) ["HEAD"])))

(defn ^{:stratum 2} base-diff
  "CTX's checkout's diff of PATHS against the change's base, the first
   resolvable of `base-candidates`, for the files that base already had:
   `--diff-filter=M` leaves out a file the change created, which is all
   the change's. Run where the checkout is. Nil when CTX names no
   checkout, no base resolves (`resolve-base`), git cannot diff, or no
   such file changed."
  [artifact ctx paths]
  (when-let [base (and (seq paths) (checkout? ctx) (resolve-base ctx (base-candidates artifact ctx)))]
    (some-> (run ctx (apply git-argv "diff" "--diff-filter=M" base "--" paths))
            str/trim-newline
            not-empty)))

(defn ^{:stratum 2} version-diff
  "The zero-context diff of TEXT, the artifact's version of PATH, against
   PATH's blob at BASE (against nothing when there is no base blob), or
   nil when git cannot diff them. Both versions are written under DIR as
   NAME and NAME-base and diffed on the host, with CTX's
   :execution/git-env when it has one, under CTX's watch (`watch-only`):
   a diff that gives no answer is noted as `run` notes one."
  [ctx base path text dir name]
  (let [shown (base-text ctx base path)
        old   (if shown (doto (io/file dir (str name "-base")) (spit shown)) (io/file "/dev/null"))
        new   (doto (io/file dir name) (spit text))]
    (run (merge (watch-only ctx) (select-keys ctx [:execution/git-env]))
         (git-argv "diff" "--no-index" "-U0" "--" (str old) (str new)) #{0 1})))
