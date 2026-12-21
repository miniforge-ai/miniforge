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
(ns ai.miniforge.policy-pack.glob
  "Glob-pattern matching for rule path scope.

   Split out of `registry.support` (rule 210): glob translation is its own
   concern, four namespaces reach it, and keeping the regex builder as a
   separate var there would have pushed that file to four layers.

   The syntax is the one `meta/rule-format` documents for a rule's `globs`
   and `excludeGlobs`:

   | Pattern   | Matches                                              |
   |-----------|------------------------------------------------------|
   | `*`       | any run of characters within one path segment        |
   | `?`       | exactly one character within one path segment        |
   | `**`      | any run of characters, crossing segment boundaries   |
   | `**/`     | zero or more leading segments                        |
   | `{a,b}`   | either alternative (no nesting)                      |
   | `[abc]`   | one of the listed characters; `[!abc]` negates        |
   | `\\x`     | the character `x` itself (outside a class)           |

   No wildcard crosses a segment boundary. `*`, `?` and a character
   class — negated or not — all stop at `/`; only `**` and `**/` cross.

   Inside a class, every character is a literal: `&` does not form Java's
   intersection operator, so a class cannot silently match nothing. A
   class containing the separator is rejected rather than rewritten, so
   it cannot quietly become a different pattern.

   A pattern that does not compile, such as an unclosed or nested `{`
   group, a trailing `\\`, a class containing `/` or a class with a `-`
   that starts no range, such as `[a-b-c]`, matches no path. In
   `excludeGlobs` that silently scans the files it names, so a rule
   carrying one is refused: the rule schema and the `.mdc` compiler test
   each pattern with `valid?` when the rule loads, and the callers that
   apply a rule's path scope test it again before they do.

   One deliberate difference from `java.nio.file.PathMatcher`: `**/x`
   matches a root-level `x` here, because `**/` stands for *zero* or more
   segments. PathMatcher requires the separator and so excludes the root,
   which silently drops every root-level file from a `**/*.clj` rule. The
   zero-segment reading is the one authors mean, and `rule-format` states
   it.

   Layer 0: glob->regex (the translator)
   Layer 1: pattern->matcher (memoized compile)
   Layer 2: matches?, valid?"
  (:require
   [ai.miniforge.policy-pack.glob.char-class :as char-class]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} glob->regex
  "Translate a glob pattern to an anchored regex string.

   One left-to-right pass. A `{a,b}` group is emitted inline as
   `(?:a|b)` with a depth flag rather than by recursing, since the syntax
   does not nest; every other character is either a glob metacharacter or
   regex-quoted.

   Arguments:
   - pattern - Glob pattern, '/'-delimited

   Returns:
   - Anchored regex string.

   Throws:
   - IllegalArgumentException when a character class contains '/' or a
     '-' that starts no range, which are malformed rather than meaningful.
     `pattern->matcher` catches it and the pattern matches nothing."
  [pattern]
  (let [n (count pattern)]
    (loop [i 0, in-group? false, out (StringBuilder. "^")]
      (if (>= i n)
        (str (.append out "$"))
        (let [c    (.charAt pattern i)
              next (when (< (inc i) n) (.charAt pattern (inc i)))]
          (cond
            ;; `\` makes the next character literal, as in PathMatcher.
            ;; A trailing `\` escapes nothing, so the pattern is malformed.
            (= c \\)
            (if next
              (let [cp (.codePointAt pattern (inc i))]
                (recur (+ i 1 (Character/charCount cp)) in-group?
                       (.append out (java.util.regex.Pattern/quote (String. (Character/toChars cp))))))
              (throw (IllegalArgumentException. (str "glob ends with an escape: " pattern))))

            ;; `**/` is zero or more segments; bare `**` crosses them
            (and (= c \*) (= next \*))
            (if (and (< (+ i 2) n) (= (.charAt pattern (+ i 2)) \/))
              (recur (+ i 3) in-group? (.append out "(.*/)?"))
              (recur (+ i 2) in-group? (.append out ".*")))

            (= c \*) (recur (inc i) in-group? (.append out "[^/]*"))
            (= c \?) (recur (inc i) in-group? (.append out "[^/]"))

            (= c \{) (recur (inc i) true (.append out "(?:"))
            ;; Outside a group `}` is a literal, as under PathMatcher; a
            ;; bare `)` would unbalance the regex and drop the rule.
            (and (= c \}) in-group?) (recur (inc i) false (.append out ")"))
            (and (= c \,) in-group?) (recur (inc i) in-group? (.append out "|"))

            ;; A character class passes through, with `!` negation
            ;; translated. `char-class/span` decides where it ends, the
            ;; same answer the `.mdc` inline-array splitter uses.
            (= c \[)
            (let [{:keys [negated? body-start end]} (char-class/span pattern i)]
              (if end
                (let [body (subs pattern body-start end)]
                  ;; A class containing the separator is a malformed glob —
                  ;; PathMatcher rejects the whole pattern. Throwing here
                  ;; routes it through `pattern->matcher`'s catch, so the
                  ;; pattern matches nothing. Silently dropping the `/`
                  ;; instead would turn `a[b/c]d` into `a[bc]d` and match
                  ;; `abd` — a different pattern than the author wrote.
                  (when (str/includes? body "/")
                    (throw (IllegalArgumentException.
                            (str "glob character class may not contain '/': " pattern))))
                  ;; A `-` that starts no range, as in `[a-b-c]`, compiles
                  ;; as a literal in a Java regex but is refused by
                  ;; PathMatcher; as an exclusion it would skip files the
                  ;; author did not name.
                  (when (char-class/stray-hyphen? negated? body)
                    (throw (IllegalArgumentException.
                            (str "glob character class has a '-' that starts no range: " pattern))))
                  (recur (inc end) in-group?
                         (-> out
                             ;; No class matches the separator, negated or
                             ;; not: a regex `[^abc]` does, and so does a
                             ;; range such as `[+-0]`.
                             (.append "(?!/)[")
                             (.append (if negated? "^" ""))
                             (.append (-> body
                                          (str/replace "\\" "\\\\")
                                          ;; `&&` is class intersection in a
                                          ;; Java regex but two literal
                                          ;; characters in a glob: unescaped,
                                          ;; `[a&&b]` would match nothing
                                          ;; instead of `a`, `&` or `b`,
                                          ;; which in an exclusion fails
                                          ;; open.
                                          (str/replace "&" "\\&")
                                          ;; Glob-literal, regex-special: a
                                          ;; leading `^` would negate
                                          ;; `[^a]`, a `[` would open a
                                          ;; nested class, and a leading `]`
                                          ;; would close the class early.
                                          (str/replace "^" "\\^")
                                          (str/replace "[" "\\[")
                                          (str/replace "]" "\\]")))
                             (.append "]"))))
                ;; Unterminated class: a literal `[`
                (recur (inc i) in-group? (.append out "\\["))))

            ;; One whole code point: quoting the two halves of a character
            ;; outside the BMP separately would never match it.
            :else
            (let [cp (.codePointAt pattern i)]
              (recur (+ i (Character/charCount cp)) in-group?
                     (.append out (java.util.regex.Pattern/quote (String. (Character/toChars cp))))))))))))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} pattern->matcher
  "Compiled matcher for a glob pattern, memoized.

   A scan tests every rule's patterns against every file in the repo
   index, so the same handful of patterns are translated tens of
   thousands of times otherwise. The pattern set is bounded by the pack,
   so the cache cannot grow without bound. DOTALL lets `**` (`.*`) cross
   a newline: git allows one in a path, and without it `**/vendor/**`
   would not exclude `vendor/a<newline>b.js`."
  (memoize (fn [pattern]
             (try
               (java.util.regex.Pattern/compile (glob->regex pattern) java.util.regex.Pattern/DOTALL)
               (catch Exception _
                 nil)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} matches?
  "Whether `path` matches the glob `pattern`.

   A pattern that cannot be compiled matches nothing rather than
   throwing. Loading refuses a rule that carries one: the rule schema and
   the `.mdc` compiler both apply `valid?`. For a rule read without either,
   such as one from an EDN pack read without schema validation, each caller
   that applies a rule's path scope first refuses it through
   `applicability/scope-glob-anomaly`, so such a pattern is not applied.

   Arguments:
   - pattern - Glob pattern
   - path    - '/'-delimited path

   Returns:
   - true on a match, false otherwise"
  [pattern path]
  (boolean (when-let [re (pattern->matcher pattern)]
             (re-matches re (str path)))))

(defn ^{:stratum 2} valid?
  "Whether `pattern` is a string glob that compiles, so `matches?` can apply
   it. Nested or unclosed `{` groups, a trailing `\\`, a class containing
   `/`, a reversed class range and a `-` that starts no range, as in
   `[a-b-c]`, do not compile. An empty alternative
   does, as under PathMatcher: `a{}b` matches `ab`, and `x{,.bak}` matches
   `x` and `x.bak`."
  [pattern]
  (and (string? pattern) (some? (pattern->matcher pattern))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (glob->regex "**/*.clj")        ;; => "^(.*/)?[^/]*\\Q.\\Eclj$"
  (matches? "**/*.clj" "build.clj")              ;; => true  (zero segments)
  (matches? "**/*.{js,ts}" "src/a/b.ts")         ;; => true
  (matches? "examples/**" "examples/demo/x.sh")  ;; => true
  (matches? "src/?.clj" "src/a.clj")             ;; => true

  :leave-this-here)
