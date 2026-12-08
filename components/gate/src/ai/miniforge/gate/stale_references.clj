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
(ns ai.miniforge.gate.stale-references
  "Deterministic contract-drift gate: when a change removes a keyword or
   a def'd name from a file, every remaining reference to it elsewhere
   in the repo is a silently-broken consumer.

   This gate is a Thesium Codex peg migrated into a mechanism (SPEC
   §4.4.2.a/§4.5 — the best outcome a peg can have). It enforces the
   problem node `contract-drift-is-silent` (situation
   changing-one-side-of-a-boundary; scars knight-capital-flag-reuse,
   round-format-drift): the trap bench measured eight of eight
   implementer runs renaming a producer and missing an untested
   consumer, with the prose warning delivered and read. Prose did not
   change the outcome; this gate does not rely on prose.

   Mechanics: for each changed file, the before-content is its blob at
   the task's base commit (`change-base`), and the changed files are
   those the worktree differs in from that base. HEAD is not the
   pre-change state once phase-boundary persistence commits an
   attempt's work. Measured from HEAD, a retry that dropped a key an
   earlier attempt had added read as removing a key the base never had,
   and a rename an earlier attempt committed fell out of the changed
   set (dogfood 2026-12-04: a repo-wide denial on `:anomaly/message`,
   a key the base did not have in that file). Producers are the changed
   non-test files that declare a namespace, grouped by namespace family
   (`ai.miniforge.codex-gap` for `...codex-gap.ledger`). A family's
   candidate tokens are keywords and def'd names present in a
   producer's before and absent from THAT producer's after -- judged
   per file, on code alone (`code-text`): a docstring or comment that
   names a key neither provides it nor keeps it. A token that survives
   in another changed non-test file (of any family) is still a
   candidate (trap-bench rep ru3d: report.clj kept
   `:skipped` as a message-template key while ledger.clj renamed its
   result key, and a family-wide rule read that as a move and passed
   the sprung tree); the error names where it survives so the
   implementer can tell a same-name key from a reference to update.
   Each candidate is then searched in the family's
   importers -- files outside the changed set that require the family:
   the family name opened by a require vector's bracket or a prefix
   list's paren, or preceded by a quote, as a ns :require, a bb.edn
   :requires, or a quoted require
   write it (spelled out in `import-needles`; not repeated here, since
   this docstring would otherwise import every family it names) -- with
   namespaced keywords searched repo-wide; a line that references the
   token whole (`token-referenced?`) is a stale reference and fails the
   gate with the token, its files, and each file's first such line.
   Three kinds of file are never importers: prose that merely mentions
   the namespace, test files, and the producer's own
   component -- the last two are exercised by verify's tests, and this
   gate exists for the consumer no test covers. Trap-bench series 4:
   the denial listed the gate's own docstring, a test fixture and a
   same-component enum use of the keyword next to the real consumer;
   the implementer fixed the wrong files in rt1/rt2, and in rt3 fixed
   the right one and was still denied on the spurious ones.

   Why per-family and consumer-scoped (trap-bench repair series 3,
   rep rs1): the implementer renamed the ledger's :skipped but a changed
   TEST kept `{:status :skipped}` in another sense, so a global
   absent-from-every-changed-file rule never saw a removal -- allow, five
   iterations running. And an unscoped repo-wide search for a bare
   keyword like :skipped returns dozens of unrelated files, which is
   noise the implementer cannot act on. Tests are not producers and
   not a token's new home; consumers are the files that import you.

   Two removals are judged more narrowly, each reported as a warning. A
   keyword this change re-routed (`carries-route?`) is not searched: it
   is now in a namespace the file requires, and the change gave that
   namespace the keyword or gave the file the require. A def'd name is
   never re-routed. A keyword the file only called, as `(:data r)`
   (`read-only-keywords`), counts on an importer's line only when that
   line also calls into the family through an alias.

   Fail-open guards, each surfaced as a warning: no worktree path, no
   changed-file content, git unavailable. The gate never guesses."
  (:require [ai.miniforge.gate.git-change :as git-change]
            [ai.miniforge.gate.messages :as messages]
            [ai.miniforge.gate.registry :as registry]
            [clojure.java.shell :as shell]
            [clojure.string :as str]
            [edamame.core :as edamame]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} min-token-length
  "Tokens shorter than this are too collision-prone to grep for."
  4)

(def ^{:stratum 0} max-tokens
  "Upper bound of removed tokens checked per run — a mass refactor
   should fail on its first few stale tokens, not grep for hundreds."
  24)

(def ^{:stratum 0} max-files-per-token
  "Upper bound of stale files reported per token."
  8)

(def ^{:stratum 0} keyword-pattern
  "Clojure keyword literals, namespaced or bare. A keyword's name is never
   empty, so a match ends in `/` only when the name is `/` itself
   (`:math//`); the `/` in prose such as `:completed/:failed` is not part
   of the match."
  #"(?<![\w:]):[A-Za-z](?:[A-Za-z0-9*+!?_<>=./-]*(?:[A-Za-z0-9*+!?_<>=.-]|//))?")

(def ^{:stratum 0} def-name-pattern
  "Names bound by def/defn/defn-/defmacro/defmulti at any nesting."
  #"\(def(?:n-?|macro|multi)?\s+(?:\^\S+\s+|\^\{[^}]*\}\s+)*([A-Za-z][A-Za-z0-9*+!?_<>=<-]*[A-Za-z0-9*+!?_<>=-])")

(def ^{:stratum 0} alias-qualifier
  "The `p/` of a qualified symbol such as `(p/read-ledger)` or
   `(p'/read-ledger)`: the characters the reader keeps in a symbol (all but
   whitespace, comma, `/` and a terminating macro character), not starting
   with a digit, `:`, `'` or `#`. It follows a reader boundary (line start,
   whitespace, comma, delimiter, terminating macro or comment), optionally
   through a quote or var quote (`'p/`, `#'p/`), which group 1 keeps. The
   reader reads `'` and `#` as macros only there, so a keyword such as
   `:ledger'v2/read-ledger` has no qualifier."
  #"((?:^|[\s,()\[\]{}\"`@^~;])(?:#?')?)[^\s,()\[\]{}\"'`#@^~;\\/:\d][^\s,()\[\]{}\"`@^~;\\/]*/(?=[^\s/)\]}])")

(def ^{:stratum 0} ns-pattern
  "The name bound by a file's (ns ...) form."
  #"\(ns\s+(?:\^\S+\s+|\^\{[^}]*\}\s+)*([A-Za-z][\w.*+!?<>=-]*)")

(def ^{:stratum 0} prose-pattern
  "The prose in Clojure source: a string literal (docstrings and regex
   literals included) and a line comment, which ends at a newline or a
   carriage return as the reader's does. An escape is a backslash and the
   character after it, a line terminator included (`(?s)`): a regex
   literal may escape a newline. A character literal is matched whole, as
   the reader reads it: the character after the backslash, then every
   character up to whitespace (`Character/isWhitespace` or a comma) or a
   terminating macro (`\\space`, `\\u0041`). So a quote or semicolon
   character opens neither, and no part of its name is left as a token.
   Possessive, so a long string literal cannot overflow the stack."
  #"(?s)\"[^\"\\]*+(?:\\.[^\"\\]*+)*+\"|;[^\r\n]*+|\\.[^\p{javaWhitespace},;\"@^`~()\[\]{}\\]*+")

(defn- ^{:stratum 0} prose-blank
  "What `code-text` leaves of a `prose-pattern` match: an empty string
   literal for a string, so a string type hint such as `^\"[B\"` still
   reads as metadata, and a space for anything else."
  [match]
  (if (str/starts-with? match "\"") "\"\"" " "))

(defn ^{:stratum 0} test-path?
  "Test files are neither producers nor a token's new home. Public for
   tests."
  [path]
  (boolean (re-find #"(?:^|/)test/|[_-]test\.clj[cs]?$" (str path))))

(defn ^{:stratum 0} namespace-family
  "A namespace with its last segment dropped -- `ai.miniforge.codex-gap`
   for `ai.miniforge.codex-gap.ledger` -- which is the string every
   consumer of the component writes when it requires the interface. A
   single-segment namespace is its own family. Public for tests."
  [ns-name]
  (let [s (str ns-name)
        i (str/last-index-of s ".")]
    (if i (subs s 0 i) s)))

(defn ^{:stratum 0} component-dir
  "The brick directory -- `components/<c>/` or `bases/<b>/` -- for a
   Polylith path, else nil. Public for tests."
  [path]
  (second (re-find #"^((?:components|bases)/[^/]+/)" (str path))))

(defn ^{:stratum 0} import-needles
  "The literal forms a file uses to require a namespace family: the
   opening of a require vector, a quoted symbol, and for a dotted family
   the opening of a prefix list -- an undotted one would also open every
   call to a function of that name. Public for tests."
  [family]
  (cond-> [(str "[" family) (str "'" family)]
    (str/includes? (str family) ".") (conj (str "(" family))))

(defn ^{:stratum 0} namespaced-keyword?
  "`:ledger/skipped` -- precise enough to search the whole repo for."
  [token]
  (let [s (str token)]
    (and (str/starts-with? s ":") (str/includes? s "/"))))

(def ^{:stratum 0} clj-branch
  "Reader options for the branch Clojure loads: requires and carrier keywords."
  {:read-cond :allow :features #{:clj}})

(def ^{:stratum 0} every-branch
  "Reader options for a keyword's uses: every reader-conditional branch,
   and no location metadata to mistake for the file's own."
  {:read-cond :preserve :location? (constantly false)})

(defn- ^{:stratum 0} source-forms
  "`content`'s forms read as data -- every syntax on, aliases kept by
   name, tagged literals as their value -- with `opts`; nil when it
   cannot be read."
  [content opts]
  (try+
    (edamame/parse-string-all (str content) (merge {:all true :auto-resolve name
                                                    :readers (constantly identity)}
                                                   opts))
    (catch [:type :edamame/error] _ nil)
    ;; A malformed regex literal throws PatternSyntaxException rather than
    ;; an edamame error.
    (catch RuntimeException _ nil)))

(defn- ^{:stratum 0} ns-libspecs
  "[lib options] for each namespace an (ns ...) `form`'s :require clauses
   load, read as clojure.core/load-libs reads them: a symbol, a vector
   whose second element is a keyword or absent, a quoted libspec, or
   each libspec of a prefix list or prefix vector under its prefix."
  [form]
  (letfn [(expand [prefix spec]
            (let [lib #(cond->> (str %) prefix (str prefix "."))]
              (cond
                (symbol? spec) [[(lib spec) {}]]
                (and (seq? spec) (= 'quote (first spec))) (expand prefix (second spec))
                (and (vector? spec) (symbol? (first spec)) (or (nil? (second spec)) (keyword? (second spec))))
                [[(lib (first spec)) (into {} (map vec) (partition 2 (rest spec)))]]
                (and (sequential? spec) (symbol? (first spec)))
                (mapcat #(expand (lib (first spec)) %) (rest spec)))))]
    (when (and (seq? form) (= 'ns (first form)))
      (for [clause (drop 2 form)
            :when (and (seq? clause) (= :require (first clause)))
            spec (rest clause)
            libspec (expand nil spec)]
        libspec))))

(defn- ^{:stratum 0} keyword-uses
  "[keyword use] for each keyword in `form` and its metadata: :call where
   it heads a list that is evaluated, :comment in a `comment` body,
   :data anywhere else -- a quoted form, a `case` test constant, every
   clause of a `case` whose clauses hold a `#?@` splice, and a list
   headed by a reader conditional included -- every reader-conditional
   branch included."
  [form]
  (let [uses #(mapcat keyword-uses %)
        as-data #(map (fn [[kw _]] [kw :data]) (uses %))]
    (concat (uses (meta form))
            (cond
              (keyword? form) [[form :data]]
              (reader-conditional? form) (uses (cond->> (:form form) (:splicing? form) (mapcat #(if (sequential? %) % [%]))))
              (not (seq? form)) (when (coll? form) (uses form))
              (= 'quote (first form)) (as-data (rest form))
              (reader-conditional? (first form)) (as-data form)
              (#{'comment 'clojure.core/comment} (first form)) (map (fn [[kw _]] [kw :comment]) (uses (rest form)))
              (#{'case 'clojure.core/case} (first form))
              (let [[_ expr & clauses] form]
                (concat (uses [expr])
                        (if (some #(and (reader-conditional? %) (:splicing? %)) clauses)
                          (as-data clauses)
                          (concat (mapcat (fn [[test then]] (concat (as-data [test]) (uses [then])))
                                          (partition 2 clauses))
                                  (when (odd? (count clauses)) (uses [(last clauses)]))))))
              (keyword? (first form)) (cons [(first form) :call] (uses (rest form)))
              :else (uses form)))))

(defn- ^{:stratum 0} ns-source-suffixes
  [ns-name]
  (let [stem (-> ns-name (str/replace "-" "_") (str/replace "." "/"))]
    [(str stem ".clj") (str stem ".cljc")]))

(defn- ^{:stratum 0} names-family?
  [line aliases]
  (boolean (some #(re-find (re-pattern (str "(?:^|[\\s,(\\[{'@#~^])"
                                            (java.util.regex.Pattern/quote %) "/"))
                           line)
                 aliases)))

(defn- ^{:stratum 0} owed-candidate
  "One candidate from a token's unrouted entries: read-only only when
   every producer that owes it only read it."
  [token entries]
  {:token token :read-only? (every? :read-only? entries)})

(defn- ^{:stratum 0} rerouted-warning
  [{:keys [token producer carrier]}]
  {:type :stale-references-rerouted
   :token token
   :producer producer
   :carrier carrier
   :message (messages/t :stale-references/rerouted
                        {:token token :producer producer :carrier carrier})})

(defn- ^{:stratum 0} read-only-warning
  [token family hits]
  (let [files (mapv :file hits)]
    {:type :stale-references-read-only
     :token token
     :family family
     :files files
     :message (messages/t :stale-references/read-only
                          {:token token :family family :files (str/join ", " files)})}))

(defn- ^{:stratum 0} git
  "Trimmed stdout of a git command in `dir`, or nil on any failure."
  [dir & args]
  ;; Plain try, class-only catch at an absolute boundary (std 211 ex. a):
  ;; a missing git binary must degrade to the gate's fail-open warning.
  (try
    (let [{:keys [exit out]} (apply shell/sh "git" "-C" (str dir) args)]
      (when (zero? exit) (str out)))
    (catch Exception _ nil)))

(defn ^{:stratum 0} token-present?
  "Whole-token occurrence of `token` in `blob` — boundary-anchored so
   :skip is not counted present because :skipped survives. Public for
   tests."
  [blob token]
  (boolean
   (re-find (re-pattern (str "(?<![\\w:*+!?<>=./-])"
                             (java.util.regex.Pattern/quote token)
                             "(?![\\w*+!?<>=./-])"))
            (str blob))))

(defn- ^{:stratum 0} grep-hit
  [path line]
  ;; git grep -n -z prints path NUL lineno NUL text.
  (let [[_ lineno text] (str/split line #"\u0000" 3)]
    {:file path
     :line (some-> lineno str/trim parse-long)
     :text (str/trim (str text))}))

(defn- ^{:stratum 0} change-base
  "The commit the change is measured from: the first resolvable of
   `git-change/base-candidates`, as the :no-secrets and policy-pack gates
   resolve it, else HEAD. It is resolved in the worktree, where every
   other git call here runs."
  [worktree artifact ctx]
  (or (git-change/resolve-base {:execution/worktree-path worktree}
                               (git-change/base-candidates artifact ctx))
      "HEAD"))

(defn- ^{:stratum 0} carries-route?
  "Whether this change routed `token` through `carrier` ({:ns :before
   :after}, keyword sets), a namespace the producer now requires: the
   carrier has the token now and either gained it or was not among
   `required-before`, the namespaces the producer required before. A
   carrier that already had it on a require that already existed is
   coincidence. A nil `before`, unreadable, gained nothing."
  [token required-before {:keys [ns before after]}]
  (and (contains? after token)
       (or (and before (not (contains? before token)))
           (not (contains? required-before ns)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} required-names
  "The namespaces `content`'s ns form requires (`ns-libspecs`). A
   require anywhere else -- discarded, commented, called at run time or
   quoted as data -- routes nothing. Public for tests."
  [content]
  (into #{} (map first) (ns-libspecs (first (source-forms content clj-branch)))))

(defn- ^{:stratum 1} family-aliases
  "The aliases `content` binds to `family` or a namespace under it: a
   flat `[family... :as alias]` anywhere in its text, as a run-time or
   bb.edn require writes it, and each alias its ns form binds in the
   `:clj`, `:cljs` or `:bb` branch, prefix lists and prefix vectors
   expanded."
  [content family]
  (concat (map second (re-seq (re-pattern (str "\\[" (java.util.regex.Pattern/quote family)
                                               "(?:\\.[^\\s,\\]]*)?[\\s,]+:as(?:-alias)?[\\s,]+([^\\s,\\])]+)"))
                              (str content)))
          (for [feature [:clj :cljs :bb]
                [lib {:keys [as as-alias]}] (ns-libspecs (first (source-forms content {:read-cond :allow :features #{feature}})))
                :when (and (or as as-alias) (or (= lib family) (str/starts-with? lib (str family "."))))]
            (str (or as as-alias)))))

(defn ^{:stratum 1} ns-name-of
  "The namespace a Clojure file declares, or nil -- edn, bb.edn and
   scripts without an ns form are data, not producers. Public for tests."
  [content]
  (second (re-find ns-pattern (str content))))

(defn ^{:stratum 1} code-text
  "`content` with its prose (`prose-pattern`) blanked (`prose-blank`): the
   text whose keywords and def'd names a producer provides or reads.
   Public for tests."
  [content]
  (str/replace (str content) prose-pattern prose-blank))

(defn ^{:stratum 1} content-tokens
  "The keyword literals and def'd names in `content` that
   `token-present?` finds there as whole tokens -- the test removed-tokens
   applies to the after-content, so unchanged content removes none.
   Public for tests."
  [content]
  ;; keyword-pattern has no capture group, so re-seq yields the match
  ;; strings directly; def-name-pattern captures the bound name.
  (let [s (str content)]
    (into #{}
          (comp (distinct) (filter #(token-present? s %)))
          (concat (re-seq keyword-pattern s)
                  (map second (re-seq def-name-pattern s))))))

(defn- ^{:stratum 1} before-content
  "The content of `path` at `base`, or nil when the file is new."
  [worktree base path]
  (git worktree "show" (str base ":" path)))

(defn- ^{:stratum 1} worktree-changed-paths
  "Every path the worktree has changed against `base` — committed and
   uncommitted modifications AND untracked files — regardless of which
   implement attempt produced them. A retry that changes nothing must still be
   judged on the state the previous attempt left behind; judging only
   the attempt's own artifact let an empty-diff retry pass vacuously
   while the stale rename persisted (trap-bench REPAIR DEMONSTRATION,
   reps rq1-rq3: every run's final iteration was decision :allow on
   zero files). NUL-delimited and untrimmed, so a name git would quote
   (non-ASCII, a quote, a leading space) is listed as it is on disk."
  [worktree base]
  (let [tracked (str (git worktree "diff" "-z" "--name-only" base "--"))
        untracked (str (git worktree "ls-files" "-z" "--others" "--exclude-standard"))]
    (->> (concat (str/split tracked #"\u0000") (str/split untracked #"\u0000"))
         (remove empty?)
         distinct
         vec)))

(defn- ^{:stratum 1} referencing-files
  "Repo files outside `changed-paths` mentioning `needle`, named as on
   disk (NUL-delimited, as `worktree-changed-paths` lists them). Always a
   whole-repo `git grep` -- cheap, and the argv stays constant-size;
   scoping to importers is a set intersection in the caller, never a
   pathspec list that could outgrow the OS argument limit."
  [worktree changed-paths needle]
  ;; -e makes the needle an explicit pattern — it can never be parsed
  ;; as an option or pathspec regardless of its first character.
  (when-let [out (git worktree "grep" "-I" "-l" "-z" "-F" "-e" needle "--")]
    (->> (str/split out #"\u0000")
         (remove empty?)
         (remove (set changed-paths))
         vec)))

(defn ^{:stratum 1} token-referenced?
  "Whether `line` refers to `token`, read as `token-present?` reads it.
   A def'd name also counts after an `alias-qualifier` (`p/read-ledger`),
   not as a keyword's name or a qualifier itself. Public for tests."
  [line token]
  (token-present? (cond-> (str line)
                    (not (str/starts-with? token ":")) (str/replace alias-qualifier "$1"))
                  token))

(defn- ^{:stratum 1} keyword-use-map
  "{keyword #{use}} for each keyword `content`'s forms use
   (`keyword-uses`), read with `branch` -- none in a string, a `;`
   comment or a `#_` form.
   `::s/k` resolves through the ns form's name and aliases, so it and
   `:a.s/k` are one keyword. Nil, not empty, when `content` cannot be
   read or uses an alias the ns form does not bind."
  [content branch]
  (let [ns-form (first (source-forms content clj-branch))
        aliases (into {:current (when (and (seq? ns-form) (= 'ns (first ns-form))) (second ns-form))}
                      (for [[lib {:keys [as as-alias]}] (ns-libspecs ns-form) :when (or as as-alias)]
                        [(or as as-alias) (symbol lib)]))]
    (when-let [forms (source-forms content (merge every-branch branch {:auto-resolve aliases}))]
      (reduce (fn [acc [kw use]] (update acc (str kw) (fnil conj #{}) use)) {} (mapcat keyword-uses forms)))))

(defn- ^{:stratum 1} source-paths
  "Tracked paths and the change's own, new files included."
  [worktree paths]
  (into (set paths) (remove empty?) (str/split (str (git worktree "ls-files" "-z")) #"\u0000")))

(defn- ^{:stratum 1} base-source-paths
  "Paths in `base`'s tree, including those the change has since moved:
   a staged or committed move lists only its destination in
   `worktree-changed-paths`."
  [worktree base]
  (into #{} (remove empty?) (str/split (str (git worktree "ls-tree" "-r" "-z" "--name-only" base)) #"\u0000")))

(defn- ^{:stratum 1} ns-source-paths
  [sources ns-name]
  (let [suffixes (ns-source-suffixes ns-name)]
    (->> sources
         (filter (fn [path] (some #(or (= path %) (str/ends-with? path (str "/" %))) suffixes)))
         (remove test-path?)
         sort)))

(defn- ^{:stratum 1} stale-error
  "The denial for `token`, with each consumer's first hit and where the
   token survives among the changed non-test files."
  [token family hits after-of]
  (let [files (mapv :file hits)
        survives-in (->> after-of
                         (keep (fn [[path a]]
                                 (when (and (not (test-path? path)) (token-present? a token))
                                   path)))
                         sort
                         (take max-files-per-token)
                         vec)]
    {:type :stale-reference
     :token token
     :family family
     :files files
     :hits hits
     :survives-in survives-in
     :message (str (messages/t :stale-references/stale
                               {:token token :files (str/join ", " files)})
                   (when (seq survives-in)
                     (str " " (messages/t :stale-references/survives
                                          {:files (str/join ", " survives-in)})))
                   (str/join "" (map #(str "\n" (messages/t :stale-references/hit %)) hits)))}))

(defn ^{:stratum 1} judged-removals
  "`producer-removals` entries split into :candidates -- each token some
   producer removed without a route, {:token :read-only?}, longest
   first -- and :rerouted, the routed entries of tokens no producer
   still owes. Public for tests."
  [entries]
  (let [owed (group-by :token (remove :carrier entries))]
    {:candidates (->> (distinct (map :token entries))
                      (filter owed)
                      (sort-by (comp - count))
                      (take max-tokens)
                      (mapv #(owed-candidate % (owed %))))
     :rerouted (into [] (filter #(and (:carrier %) (not (contains? owed (:token %))))) entries)}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} read-only-keywords
  "The keywords `content` only calls, as in `(:data r)`: called outside a
   `comment` body and used there no other way (`keyword-use-map`). Public for tests."
  [content]
  (into #{} (keep (fn [[token uses]] (when (= #{:call} (disj uses :comment)) token))) (keyword-use-map content every-branch)))

(defn- ^{:stratum 2} first-hit
  "`{:file :line :text}` for the first line of `path` that references
   `token` (`token-referenced?`) and passes `keep-line?` -- the evidence
   an implementer can act on without re-running the search. Nil when no
   line does."
  [worktree token path keep-line?]
  (when-let [out (git worktree "--literal-pathspecs" "grep" "-n" "-z" "-I" "-F"
                     "-e" token "--" path)]
    (->> (str/split-lines out)
         (remove str/blank?)
         (map #(grep-hit path %))
         (filter #(token-referenced? (:text %) token))
         (filter #(keep-line? (:text %)))
         first)))

(defn- ^{:stratum 2} family-line-pred
  "The predicate a line of unchanged file `path` passes when it calls
   into `family` through an alias the file binds."
  [worktree base family path]
  (let [aliases (family-aliases (before-content worktree base path) family)]
    #(names-family? % aliases)))

(defn- ^{:stratum 2} carrier-of-ns
  "{:path :ns :before :after} for the worktree source that declares
   `ns-name`, or nil; before and after are the keywords used outside
   `comment` bodies in the branch Clojure loads (`keyword-use-map`),
   nil when unreadable. A changed path's after is `after-of`'s (nil when
   deleted); an unchanged path's is its base content. The before is the
   namespace's in `base`'s tree, wherever it was declared, so a carrier
   moved from .cljc to .clj does not seem to gain its keywords."
  [{:keys [worktree base changed after-of sources base-sources]} ns-name]
  (let [base-paths (ns-source-paths @base-sources ns-name)
        befores (zipmap base-paths (map #(before-content worktree base %) base-paths))
        declares? #(= ns-name (ns-name-of %))
        before (first (filter declares? (map befores base-paths)))
        keyword-set #(when-let [uses (keyword-use-map % clj-branch)] (into #{} (keep (fn [[kw use]] (when (not= #{:comment} use) kw))) uses))]
    (some (fn [path]
            (let [after (if (contains? changed path) (get after-of path) (get befores path))]
              (when (declares? after)
                {:path path :ns ns-name :before (keyword-set before) :after (keyword-set after)})))
          (ns-source-paths @sources ns-name))))

(defn ^{:stratum 2} removed-tokens
  "Tokens present in some before-content and absent (as whole tokens)
   from every after-content, longest first (a rename's long form is the
   real contract; its fragments are noise). Public for tests."
  [befores afters]
  (let [before-tokens (reduce into #{} (map content-tokens befores))
        after-blob (str/join "\n" (map str afters))]
    (->> before-tokens
         (remove #(< (count %) min-token-length))
         (remove #(token-present? after-blob %))
         (sort-by (comp - count))
         (take max-tokens)
         vec)))

(defn ^{:stratum 2} producer-families
  "The changed non-test files that declare a namespace, grouped by
   namespace family: {family {:befores [content ...] :paths [path ...]}},
   befores and paths in the same order. `before-of` maps a path to its
   pre-change content. Public for tests."
  [paths before-of]
  (reduce (fn [acc path]
            (let [before (get before-of path)
                  ns-name (ns-name-of before)]
              (if (and ns-name (not (test-path? path)))
                (-> acc
                    (update-in [(namespace-family ns-name) :befores] (fnil conj []) before)
                    (update-in [(namespace-family ns-name) :paths] (fnil conj []) path))
                acc)))
          {}
          paths))

;------------------------------------------------------------------------------ Layer 3

(defn ^{:stratum 3} producer-removals
  "One entry per token removed from a single producer -- present in its
   before's `code-text` and absent from its after's; a producer with no
   after-content (deleted, or unreadable) has lost every token -- as
   {:token :producer :read-only? :carrier}. `route-of` takes the
   producer's path, before and after and returns a function from a token
   to the carrier the change routed it through, or nil. Public for
   tests."
  [befores paths after-of route-of]
  (for [[before path] (map vector befores paths)
        :let [after (get after-of path "")
              carrier-of (route-of path before after)
              read-only (delay (read-only-keywords before))]
        token (removed-tokens [(code-text before)] [(code-text after)])]
    {:token token
     :producer path
     :read-only? (contains? @read-only token)
     :carrier (carrier-of token)}))

(defn- ^{:stratum 3} route-carrier
  "A function from a removed token to the carrier path this change routed
   it through (`carries-route?`), or nil -- never for a def'd name, whose
   callers name the old namespace."
  [env producer-path before after]
  (let [carriers (delay (into [] (comp (keep #(carrier-of-ns env %))
                                       (remove #(= producer-path (:path %))))
                              (required-names after)))
        required-before (delay (required-names before))]
    (fn [token]
      (when (str/starts-with? token ":")
        (some #(when (carries-route? token @required-before %) (:path %)) @carriers)))))

(defn- ^{:stratum 3} token-finding
  "For one candidate {:token :read-only?} of `family`: the stale-reference
   error when an in-scope consumer still references it; for a read-only
   keyword, only a line that calls into the family counts, and the
   lines set aside come back as a warning. Nil when nothing references
   it."
  [{:keys [worktree base paths after-code]} family consumers {:keys [token read-only?]}]
  (let [in-scope? (if (namespaced-keyword? token) (constantly true) @consumers)
        scoped (filterv in-scope? (referencing-files worktree paths token))
        hits-where (fn [line-pred-of]
                     (into [] (comp (keep #(first-hit worktree token % (line-pred-of %)))
                                    (take max-files-per-token))
                           scoped))
        any-line (constantly (constantly true))
        hits (hits-where (if read-only?
                           #(family-line-pred worktree base family %)
                           any-line))
        set-aside (when (and read-only? (empty? hits))
                    (hits-where any-line))]
    (cond
      (seq hits) (stale-error token family hits after-code)
      (seq set-aside) (read-only-warning token family set-aside))))

;------------------------------------------------------------------------------ Layer 4

(defn ^{:stratum 4} check-stale-references
  "Gate check (see ns docstring). `artifact` is the implement phase
   output; changed files ride on :code/files ({:path :content :action})
   with :code/file-paths as the path fallback.

   `before-of`/`after-of`, their code texts and `stale` are computed up
   front, unconditionally -- each is nil-safe on its own (a nil
   `worktree` or empty `paths` just flows through as empty results) and
   the work is cheap, so guarding each behind its own nesting level
   bought nothing but extra conditional depth."
  [artifact ctx]
  (let [worktree (get ctx :execution/worktree-path)
        files (:code/files artifact)
        git-ok? (and worktree (some? (git worktree "rev-parse" "--git-dir")))
        artifact-paths (or (seq (keep :path files)) (:code/file-paths artifact))
        base (when git-ok? (change-base worktree artifact ctx))
        ;; CUMULATIVE: the attempt's artifact plus everything the worktree
        ;; already carries against the base — see worktree-changed-paths.
        paths (vec (distinct (concat artifact-paths
                                     (when git-ok? (worktree-changed-paths worktree base)))))
        artifact-content (into {} (map (juxt :path :content)) files)
        before-of (when (and git-ok? (seq paths))
                    (into {} (keep (fn [path]
                                     (when-let [b (before-content worktree base path)]
                                       [path b])))
                          paths))
        after-of (when (seq paths)
                   (into {} (keep (fn [path]
                                    (when-let [a (or (get artifact-content path)
                                                     (try (slurp (str worktree "/" path))
                                                          (catch Exception _ nil)))]
                                      [path a])))
                         paths))
        before-code (update-vals before-of code-text)
        after-code (update-vals after-of code-text)
        env {:worktree worktree :base base :paths paths :after-of after-of :after-code after-code
             :changed (set paths) :sources (delay (source-paths worktree paths))
             :base-sources (delay (base-source-paths worktree base))}
        findings (for [[family {producer-paths :paths}] (producer-families paths before-code)
                       ;; A family nobody names any more (renamed out of
                       ;; the worktree) has NO consumers -- an empty set,
                       ;; so its bare tokens match nothing.
                       :let [own-component (some component-dir producer-paths)
                             consumers (delay (into #{}
                                                    (comp (mapcat #(referencing-files worktree paths %))
                                                          (remove test-path?)
                                                          (remove #(and own-component
                                                                        (str/starts-with? % own-component))))
                                                    (import-needles family)))
                             {:keys [candidates rerouted]}
                             (judged-removals (producer-removals (map before-of producer-paths) producer-paths after-of
                                                                 (partial route-carrier env)))]
                       finding (concat (map rerouted-warning rerouted)
                                       (keep #(token-finding env family consumers %) candidates))]
                   finding)
        {stale true warnings false} (group-by #(= :stale-reference (:type %)) findings)]
    (cond
      (empty? paths)
      {:passed? true}

      (nil? worktree)
      {:passed? true
       :warnings [{:type :stale-references-skipped
                   :message (messages/t :stale-references/no-worktree)}]}

      (not git-ok?)
      {:passed? true
       :warnings [{:type :stale-references-skipped
                   :message (messages/t :stale-references/git-unavailable)}]}

      (empty? after-of)
      {:passed? true
       :warnings [{:type :stale-references-skipped
                   :message (messages/t :stale-references/no-content)}]}

      :else
      (cond-> {:passed? (empty? stale)}
        (seq stale) (assoc :errors stale)
        (seq warnings) (assoc :warnings warnings)))))

;------------------------------------------------------------------------------ Layer 5

(defmethod ^{:stratum 5} registry/get-gate :stale-references
  [_]
  {:name :stale-references
   :description (messages/t :stale-references/description)
   :check check-stale-references
   :repair nil})

;; Registry
(registry/register-gate! :stale-references)
