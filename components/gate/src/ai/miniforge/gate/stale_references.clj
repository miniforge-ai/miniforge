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
   the family name opened by a require vector's bracket or preceded by
   a quote, as a ns :require, a bb.edn :requires, or a quoted require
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

   Fail-open guards, each surfaced as a warning: no worktree path, no
   changed-file content, git unavailable. The gate never guesses.

   This namespace is the token analysis and runs no git. The gate's git
   queries (`change-base` among them) are in `stale-references.repo`;
   `check-stale-references` and the gate's registration are in
   `stale-references.check`."
  (:require [clojure.string :as str]))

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
   opening of a require vector and a quoted symbol. Public for tests."
  [family]
  [(str "[" family) (str "'" family)])

(defn ^{:stratum 0} namespaced-keyword?
  "`:ledger/skipped` -- precise enough to search the whole repo for."
  [token]
  (let [s (str token)]
    (and (str/starts-with? s ":") (str/includes? s "/"))))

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

;------------------------------------------------------------------------------ Layer 1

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

(defn ^{:stratum 1} token-referenced?
  "Whether `line` refers to `token`, read as `token-present?` reads it.
   A def'd name also counts after an `alias-qualifier` (`p/read-ledger`),
   not as a keyword's name or a qualifier itself. Public for tests."
  [line token]
  (token-present? (cond-> (str line)
                    (not (str/starts-with? token ":")) (str/replace alias-qualifier "$1"))
                  token))

;------------------------------------------------------------------------------ Layer 2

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
