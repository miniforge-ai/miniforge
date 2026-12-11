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
(ns ai.miniforge.policy-pack.glob-test
  "Tests for glob translation and matching.

   Two jobs here. The first is the syntax table `meta/rule-format`
   documents for `globs` / `excludeGlobs` — it advertises brace globs, so
   they have to work. The second is agreement with
   `java.nio.file.PathMatcher`, which is the reference implementation most
   readers will reach for, with the one deliberate divergence pinned
   rather than left to be rediscovered."
  (:require
   [clojure.string :as str]
   [clojure.test :refer [deftest testing is are]]
   [ai.miniforge.policy-pack.glob :as sut]
   [ai.miniforge.policy-pack.glob.char-class :as char-class])
  (:import [java.nio.file FileSystems Paths]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} nio-matches?
  "The java.nio reference answer for a pattern/path pair."
  [pattern path]
  (.matches (.getPathMatcher (FileSystems/getDefault) (str "glob:" pattern))
            (Paths/get path (into-array String []))))

(deftest ^{:stratum 0} glob-syntax-test
  (testing "the syntax meta/rule-format documents"
    (are [pattern path expected] (= expected (sut/matches? pattern path))
      ;; literal
      "bb.edn"                   "bb.edn"            true
      "bb.edn"                   "sub/bb.edn"        false
      ;; * stays inside one segment
      "src/*.clj"                "src/a.clj"         true
      "src/*.clj"                "src/a/b.clj"       false
      ;; ? is exactly one character, inside one segment
      "src/?.clj"                "src/a.clj"         true
      "src/?.clj"                "src/ab.clj"        false
      "src/?.clj"                "src/a/b.clj"       false
      ;; ** crosses segments
      "tools/**"                 "tools/a/b.clj"     true
      "examples/**"              "examples/d/x.sh"   true
      "examples/**"              "src/x.sh"          false
      ;; a newline is legal in a git path; ** still crosses it
      "**/*.clj"                 "a/b\nc.clj"        true
      "vendor/**"                "vendor/x\ny.js"    true
      "**"                       "a\nb"              true
      ;; brace alternatives — advertised by rule-format
      "**/*.{js,ts}"             "src/a.ts"          true
      "**/*.{js,ts}"             "src/a.js"          true
      "**/*.{js,ts}"             "src/a.rb"          false
      "src/**/*.{js,jsx,ts,tsx}" "src/a/b.tsx"       true
      ;; character classes, with negation
      "[abc]/x"                  "a/x"               true
      "[abc]/x"                  "d/x"               false
      "[!abc]/x"                 "d/x"               true
      "[!abc]/x"                 "a/x"               false))

  (testing "no wildcard crosses a segment boundary. A negated class is the
            one that nearly did: `[^abc]` in a regex matches `/`, so
            `src[!x]foo` would have matched `src/foo`"
    (are [pattern path expected] (= expected (sut/matches? pattern path))
      "src[!x]foo"  "src/foo"  false
      "src[!x]foo"  "srcyfoo"  true
      "src[!x]foo"  "srcxfoo"  false
      ;; a `/` listed inside a class rejects the pattern, as PathMatcher
      ;; does; it matches nothing instead of throwing.
      "a[b/c]d"     "a/d"      false
      "a[b/c]d"     "abd"      false
      ;; a trailing `\` escapes nothing; PathMatcher rejects it too
      "a\\"         "a\\"      false
      "a\\"         "a"        false
      ;; nor can a range that spans `/`
      "x[+-0]y"     "x/y"      false
      "x[+-0]y"     "x-y"      true
      "a[bc]d"      "abd"      true
      ;; `*` and `?` were already segment-bound
      "src/*"       "src/a/b"  false
      "src/?"       "src/ab"   false))

  (testing "inside a class every character is a literal. `&&` is Java's
            intersection operator but two ordinary characters in a glob —
            unescaped, `[a&&b]` compiles to an empty intersection and matches
            nothing, which in an exclusion fails open"
    (are [pattern path expected] (= expected (sut/matches? pattern path))
      "[a&&b]"  "a"  true
      "[a&&b]"  "&"  true
      "[a&&b]"  "b"  true
      "[a&&b]"  "c"  false
      "[a&b]"   "&"  true))

  (testing "characters a regex treats specially are literal inside a class.
            Passed through, a leading `^` turned `[^a]` into a negated class
            that matched `b` and `/` and refused `a`; a `[` opened a nested
            class, so `[[a]` matched nothing; a leading `]` after `!` closed
            the class early"
    (are [pattern path expected] (= expected (sut/matches? pattern path))
      "[^a]"   "a"   true
      "[^a]"   "^"   true
      "[^a]"   "b"   false
      "[^a]x"  "/x"  false
      "[!^a]"  "^"   false
      "[!^a]"  "b"   true
      "[[a]"   "["   true
      "[[a]"   "a"   true
      "[[a]"   "b"   false
      "[!]a]"  "]"   false
      "[!]a]"  "b"   true
      "[!-a]"  "-"   false
      "[!-a]"  "5"   true))

  (testing "a brace or comma inside a class is a literal: it opens, closes or
            separates no group"
    (are [pattern path expected] (= expected (sut/matches? pattern path))
      "a[{]b"     "a{b"  true
      "a[,]b"     "a,b"  true
      "{x,[}]y}"  "}y"   true
      "{x,[}]y}"  "x"    true
      "{x,[}]y}"  "y"    false))

  (testing "a dot is literal, not the regex wildcard"
    (is (false? (sut/matches? "src/*.clj" "src/aXclj"))))

  (testing "an uncompilable pattern matches nothing rather than throwing"
    (is (false? (sut/matches? "[" "a")))
    (is (false? (sut/matches? "{" "a"))))

  (testing "an unterminated class is a literal `[`, including one that ends
            the pattern, which used to read past the end and match nothing"
    (are [pattern path expected] (= expected (sut/matches? pattern path))
      "a[b"  "a[b"  true
      "a["   "a["   true
      "a[!"  "a[!"  true
      "a["   "a"    false))

  (testing "nil path is handled as a string"
    (is (false? (sut/matches? "*.clj" nil)))))

(deftest ^{:stratum 0} char-class-span-test
  (testing "a class ends at the next `]`; a `]` first in the body is
            literal, after `!` too. `glob->regex` and the `.mdc` array
            splitter both read the class end from here"
    (are [s i expected] (= expected (char-class/span s i))
      "a[bc]d"   1  {:negated? false :body-start 2 :end 4}
      "a[!bc]d"  1  {:negated? true  :body-start 3 :end 5}
      "[]a]"     0  {:negated? false :body-start 1 :end 3}
      "[!]a]"    0  {:negated? true  :body-start 2 :end 4}
      "[{,}]x]"  0  {:negated? false :body-start 1 :end 4}))

  (testing "nil when no `]` closes the `[`, or no `[` is at the index"
    (are [s i] (nil? (char-class/span s i))
      "a[b"  1
      "a["   1
      "a[!"  1
      "[]"   0
      "[!]"  0
      "a[b]" 0)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} agrees-with-path-matcher-test
  (testing "on every form both implementations support, the answers match"
    (doseq [pattern ["bb.edn" "src/*.clj" "src/?.clj" "src/*" "src/?" "tools/**"
                     "examples/**" "**/*.{js,ts}" "src/**/*.{js,jsx,ts,tsx}"
                     "[abc]/x" "[!abc]/x" "src[!x]foo" "[a&&b]" "[a&b]"
                     "[^a]" "[!^a]" "[[a]" "[!-a]" "x[+-0]y"
                     "docs/**/*.md" "components/**/src/**/*.clj"
                     "src/file\\?.clj" "{a\\,b,c}" "x\\{y\\}" "x\\*y" "[\\a]"
                     "src/🧪.clj" "src/?.clj" "[🧪]" "a}b" "{a,b}}" "x}"
                     "a[{]b" "a[,]b" "{x,[}]y}"
                     "[-a]" "[a-]" "[!a-]" "[a-cx-z]" "[^a-c]"]
            path    ["bb.edn" "src/a.clj" "src/ab.clj" "src/a/b.clj" "src/a/b"
                     "tools/a/b.clj" "examples/d/x.sh" "src/a.ts" "src/a.js"
                     "src/a/b.tsx" "a/x" "d/x" "src/foo" "srcyfoo" "srcxfoo"
                     "a" "b" "c" "&" "^" "[" "-" "5" "abd" "acd" "a/d" "x/y" "x-y"
                     "docs/a/b.md" "components/c/src/a/b.clj" "build.clj"
                     "src/file?.clj" "src/filex.clj" "a,b" "x{y}" "x*y" "xzy" "\\"
                     "🧪" "src/🧪.clj" "a}b" "a}" "b}" "x}" "ab" "a{b" "}y" "x"]
            ;; `**/` anywhere in the pattern is the one deliberate
            ;; divergence — covered below.
            :when   (not (str/includes? pattern "**/"))]
      (is (= (nio-matches? pattern path) (sut/matches? pattern path))
          (str pattern " vs " path))))

  (testing "`**/` stands for ZERO or more segments here, and one or more under
            PathMatcher, which requires the separator. That is the one
            deliberate divergence: under PathMatcher a `**/*.clj` rule silently
            drops every root-level file. `meta/rule-format` states the
            zero-segment reading"
    (testing "at the start of a pattern"
      (is (true?  (sut/matches? "**/*.clj" "build.clj")))
      (is (false? (nio-matches? "**/*.clj" "build.clj"))))

    (testing "and in the middle, which is where it bites most often —
              `components/**/src/**/*.clj` is meant to cover a component
              whose src sits directly under it"
      (is (true?  (sut/matches? "src/**/*.ts" "src/a.ts")))
      (is (false? (nio-matches? "src/**/*.ts" "src/a.ts"))))

    (testing "both agree once the path has the segment"
      (is (true? (sut/matches? "**/*.clj" "a/build.clj")))
      (is (true? (nio-matches? "**/*.clj" "a/build.clj")))
      (is (true? (sut/matches? "src/**/*.ts" "src/a/b.ts")))
      (is (true? (nio-matches? "src/**/*.ts" "src/a/b.ts"))))))

(deftest ^{:stratum 1} malformed-pattern-test
  (testing "a pattern that does not compile is not `valid?` and matches nothing, and PathMatcher refuses it too: an
            unclosed or nested brace group, a trailing escape, a class holding `/`, a reversed class range, a
            class `-` that starts no range. Rule loading refuses these, since as an exclusion they would exclude
            nothing, or files the author did not name"
    (doseq [pattern ["vendor/{a,b" "{a,{b,c}}/**" "{{a}}" "docs\\" "a[b/c]d" "[z-a]"
                     "[a-b-c]" "[a-b-]" "x[a-c-e]y" "[--0]" "[^-a]" "[🧪-🧫-]"]]
      (is (false? (sut/valid? pattern)) pattern)
      (is (false? (sut/matches? pattern "vendor/a")) pattern)
      (is (thrown? Exception (nio-matches? pattern "x")) pattern)))

  (testing "a class is read by code point: a `-` after a range that ends outside the Basic
            Multilingual Plane starts no range. PathMatcher reads UTF-16 units and accepts `[a-🧫-]`;
            its regex also matches `-`, so it is refused here, as `[a-b-]` is"
    (is (false? (sut/valid? "[a-🧫-]")))
    (is (true? (nio-matches? "[a-🧫-]" "-")))
    (doseq [[pattern path] [["[a-🧫]" "b"] ["[🧫-]" "-"] ["[🧫-]" "🧫"] ["[!🧫]" "a"]]]
      (is (true? (sut/valid? pattern)) pattern)
      (is (true? (sut/matches? pattern path)) (str pattern " vs " path))
      (is (true? (nio-matches? pattern path)) (str pattern " vs " path))))

  (testing "an empty alternative compiles and matches the empty string, as under PathMatcher"
    (doseq [[pattern path expected] [["a{}b" "ab" true]
                                     ["a{}b" "a{}b" false]
                                     ["config{,.local}.edn" "config.edn" true]
                                     ["config{,.local}.edn" "config.local.edn" true]]]
      (is (true? (sut/valid? pattern)) pattern)
      (is (= expected (sut/matches? pattern path) (nio-matches? pattern path)) (str pattern " vs " path))))

  (testing "a pattern that is not a string is not valid"
    (is (false? (sut/valid? nil)))
    (is (false? (sut/valid? 42)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.policy-pack.glob-test)
  :leave-this-here)
