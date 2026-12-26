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
(ns ai.miniforge.redaction.credential-assignment-test
  "Opaque secrets with no recognisable shape, caught by what names them:
   a credential-named assignment, or GitHub's x-access-token pair.

   One table, every row run through both `redact` and `secret-string?`:
   the two must agree, so a row that redaction changes is one detection
   reports, and a row it leaves alone is one detection passes."
  (:require
   [ai.miniforge.redaction.interface :as sut]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} rows
  "[input expected-redaction why]. `opaqueVALUE123` is the secret in
   every row that has one; a row whose input equals its expectation
   carries no secret."
  [;; credential-named assignment, unquoted
   ["GH_TOKEN=opaqueVALUE123" "GH_TOKEN=[REDACTED]" "env style"]
   ["export gh_token=opaqueVALUE123 && run" "export gh_token=[REDACTED] && run" "any case"]
   ["CLIENT_SECRET=opaqueVALUE123" "CLIENT_SECRET=[REDACTED]" "_SECRET"]
   ["OPENAI_API_KEY=opaqueVALUE123" "OPENAI_API_KEY=[REDACTED]" "_API_KEY"]
   ["DB_PASSWORD: opaqueVALUE123" "DB_PASSWORD: [REDACTED]" "header style"]
   ["DB_PASSWORD:opaqueVALUE123" "DB_PASSWORD:[REDACTED]" "no space after colon"]
   ["DB_PASSWORD=\"opaqueVALUE123" "DB_PASSWORD=\"[REDACTED]" "closing quote lost"]
   ;; credential-named assignment, quoted
   ["{\"refresh_token\": \"opaqueVALUE123\"}" "{\"refresh_token\": \"[REDACTED]\"}" "JSON keeps its quotes"]
   ["DB_PASSWORD='correct horse opaqueVALUE123'" "DB_PASSWORD='[REDACTED]'" "spaces inside quotes"]
   ;; review 4409406742: the closing quote must match the opening one
   ["DB_PASSWORD=\"prefix'opaqueVALUE123\"" "DB_PASSWORD=\"[REDACTED]\"" "single quote inside double"]
   ["DB_PASSWORD='prefix\"opaqueVALUE123'" "DB_PASSWORD='[REDACTED]'" "double quote inside single"]
   ["DB_PASSWORD=\"pre\\\"fix opaqueVALUE123\"" "DB_PASSWORD=\"[REDACTED]\"" "escaped quote inside"]
   ["DB_PASSWORD=\"opaqueVALUE123\\\\\" next" "DB_PASSWORD=\"[REDACTED]\" next" "escaped backslash before the close"]
   ;; review 4409406791: aligned values, any run of spaces or tabs
   ["GH_TOKEN:     opaqueVALUE123" "GH_TOKEN:     [REDACTED]" "five spaces"]
   ["GH_TOKEN:\t\t   \"opaque VALUE123\"" "GH_TOKEN:\t\t   \"[REDACTED]\"" "tabs and spaces, quoted"]
   ;; review 4409406839: only a value that IS the marker is exempt
   ["DB_PASSWORD=\"sk-abcdefghijklmnopqrst opaqueVALUE123\"" "DB_PASSWORD=\"[REDACTED]\"" "shape rule ran first, quoted"]
   ["GH_TOKEN=[REDACTED]opaqueVALUE123" "GH_TOKEN=[REDACTED]" "marker prefix, unquoted"]
   ["x-access-token:[REDACTED]opaqueVALUE123" "x-access-token:[REDACTED]" "marker prefix, x-access-token"]
   ["DB_PASSWORD: \"[REDACTED]\\\" opaque VALUE123\"" "DB_PASSWORD: \"[REDACTED]\"" "marker, then an escaped quote, quoted"]
   ["password = \"[REDACTED]\\\" opaque VALUE123\"" "password = \"[REDACTED]\"" "marker, then an escaped quote, code assignment"]
   ["GH_TOKEN=[REDACTED]" "GH_TOKEN=[REDACTED]" "exactly the marker, unquoted"]
   ["DB_PASSWORD: \"[REDACTED]\"" "DB_PASSWORD: \"[REDACTED]\"" "exactly the marker, quoted"]
   ["x-access-token:[REDACTED]@github.com" "x-access-token:[REDACTED]@github.com" "exactly the marker, x-access-token"]
   ;; a quoted literal assigned in code (moved from the :no-secrets gate)
   ["password = \"hunter2hunter2\"" "password = \"[REDACTED]\"" "code assignment, spaces around ="]
   ["self.api_key = 'opaqueVALUE123'" "self.api_key = '[REDACTED]'" "attribute assignment"]
   ["client-secret='opaque value 123'" "client-secret='[REDACTED]'" "hyphenated name, spaces in value"]
   ["password == \"hunter2hunter2\"" "password == \"hunter2hunter2\"" "a comparison, not an assignment"]
   ["token = \"short\"" "token = \"short\"" "fewer than 8 characters"]
   ["password = \"$DB_PASSWORD_VAR\"" "password = \"$DB_PASSWORD_VAR\"" "quoted variable reference"]
   ;; a quote escaped inside a string literal or JSON string is a quote
   ["GH_TOKEN=\\\"opaqueVALUE123\\\" run" "GH_TOKEN=\\\"[REDACTED]\\\" run" "escaped quotes"]
   ["GH_TOKEN=\\'opaque VALUE123\\'" "GH_TOKEN=\\'[REDACTED]\\'" "escaped single quotes, space in value"]
   ["{\\\"refresh_token\\\": \\\"opaque VALUE123\\\"}" "{\\\"refresh_token\\\": \\\"[REDACTED]\\\"}" "JSON inside a string"]
   ["{\\\"refresh_token\\\": \\\"opaqueVALUE123" "{\\\"refresh_token\\\": \\\"[REDACTED]" "JSON inside a string, cut short"]
   ["password = \\\"hunter2hunter2\\\"" "password = \\\"[REDACTED]\\\"" "code assignment inside a string"]
   ["DB_PASSWORD: \\\"pre\\\\\\\"fix opaqueVALUE123\\\"" "DB_PASSWORD: \\\"[REDACTED]\\\"" "a quote escaped again inside the value"]
   ["DB_PASSWORD: \\\"opaque VALUE123\\\\\\\\\\\" next" "DB_PASSWORD: \\\"[REDACTED]\\\" next" "escaped backslash before the escaped close"]
   ["password = \"pre\\\"fix opaqueVALUE123\"" "password = \"[REDACTED]\"" "code assignment, escaped quote inside"]
   ["password = \\\"pre\\\\\\\"fix opaqueVALUE123\\\"" "password = \\\"[REDACTED]\\\"" "the same inside a string"]
   ["password = \\\"opaque VALUE123\\\\\\\\\\\" next" "password = \\\"[REDACTED]\\\" next" "code assignment, escaped backslash before the escaped close"]
   ["\"GH_TOKEN=\\\"opaqueVALUE123\" \"\\\"\"" "\"GH_TOKEN=\\\"[REDACTED]\" \"\\\"\"" "closing quote lost: stops at the end of the string"]
   ["(str \"DB_PASSWORD: \\\"correct horse opaqueVALUE123\" \"\\\"\")" "(str \"DB_PASSWORD: \\\"[REDACTED]\" \"\\\"\")" "escaped quote, then a bare one"]
   ["(str \"password = \\\"hunter2hunter2\" \"\\\"\")" "(str \"password = \\\"[REDACTED]\" \"\\\"\")" "code assignment, escaped quote, then a bare one"]
   ["password = \"abcdef\\\\\\\\\"" "password = \"[REDACTED]\"" "8 characters, two of them escaped backslashes"]
   ["password = 'abcdef\\\\\\''" "password = '[REDACTED]'" "8 characters, an escaped backslash and an escaped quote"]
   ["password = \"abcde\\\\\\\\\"" "password = \"abcde\\\\\\\\\"" "7 characters, two of them escaped backslashes"]
   ["password = \\\"abcdef\\\\\\\\\\\\\\\"\\\"" "password = \\\"[REDACTED]\\\"" "the same 8 characters inside a string"]
   ["password = \\\"abcdef\\\\\\\\\\\"" "password = \\\"abcdef\\\\\\\\\\\"" "7 characters inside a string"]
   ["f(\"password = \\'\", value, \"\\'\")" "f(\"password = \\'\", value, \"\\'\")" "the string ends, an argument follows"]
   ["s = 'password = \\\"abc' + value + '\\\"'" "s = 'password = \\\"[REDACTED]\\\"'" "part of the value is in the string"]
   ["DB_PASSWORD=\\\"'ab' c\\\"" "DB_PASSWORD=\\\"[REDACTED]\\\"" "the value starts with the other quote"]
   ["password = \\\"'quoted' value\\\"" "password = \\\"[REDACTED]\\\"" "code assignment, the value starts with the other quote"]
   ["DB_PASSWORD=\"'+ab\"" "DB_PASSWORD=\"[REDACTED]\"" "bare quotes, the value starts with the other quote and a sign"]
   ["password = \"' + abcdefgh\"" "password = \"[REDACTED]\"" "code assignment, bare quotes, the other quote and a sign"]
   ["(str \"password = \\\"abcdefg\\\\\" \"\\\"\")" "(str \"password = \\\"[REDACTED]\" \"\\\"\")" "8 characters, the last a backslash, then a bare quote"]
   ["password = \\\"abcdef\\\\n\\\"" "password = \\\"abcdef\\\\n\\\"" "7 characters inside a string, one of them a newline escape"]
   ["password = \\\"abcdef\\\\'\\\"" "password = \\\"abcdef\\\\'\\\"" "7 characters inside a string, one of them the other quote, escaped"]
   ["password = \\\"abcdefg\\\\n\\\"" "password = \\\"[REDACTED]\\\"" "8 characters inside a string, one of them a newline escape"]
   ["\"echo GH_TOKEN=opaqueVALUE123\\\"\"" "\"echo GH_TOKEN=[REDACTED]\\\"\"" "unquoted, before an escaped quote"]
   ["\\\"x-access-token:opaqueVALUE123\\\"" "\\\"x-access-token:[REDACTED]\\\"" "x-access-token before an escaped quote"]
   ["GH_TOKEN=\\\"$GH_TOKEN\\\" run" "GH_TOKEN=\\\"$GH_TOKEN\\\" run" "variable reference in escaped quotes"]
   ["password = \\\"$DB_PASSWORD\\\"" "password = \\\"$DB_PASSWORD\\\"" "code assignment of a variable reference, escaped"]
   ["(str \"GH_TOKEN=\\\"\" value \"\\\"\")" "(str \"GH_TOKEN=\\\"\" value \"\\\"\")" "the value is outside the string"]
   ["GH_TOKEN=\\\"\\\"" "GH_TOKEN=\\\"\\\"" "empty value in escaped quotes"]
   ;; x-access-token
   ["auth x-access-token:opaqueVALUE123" "auth x-access-token:[REDACTED]" "outside a URL"]
   ["push x-access-token:opaqueVALUE123@github.com/o/r" "push x-access-token:[REDACTED]@github.com/o/r" "host survives"]
   ["https://x-access-token:opaqueVALUE123@github.com/o/r" "[REDACTED]github.com/o/r" "URL userinfo rule"]
   ;; look-alikes that carry no credential
   ["MAX_TOKENS=4096" "MAX_TOKENS=4096" "plural name"]
   [":tokens 12" ":tokens 12" "token count"]
   ["token_count=3" "token_count=3" "name does not end in _TOKEN"]
   ["3f2a9c1d8e7b6a5f4c3d2e1f0a9b8c7d6e5f4a3b" "3f2a9c1d8e7b6a5f4c3d2e1f0a9b8c7d6e5f4a3b" "SHA"]
   ["API_TOKEN = fetch_token()" "API_TOKEN = fetch_token()" "code assignment"]
   ["GH_TOKEN=$GH_TOKEN" "GH_TOKEN=$GH_TOKEN" "variable reference"]
   ["GH_TOKEN: \"${GH_TOKEN}\"" "GH_TOKEN: \"${GH_TOKEN}\"" "quoted variable reference"]
   ["GH_TOKEN: ${{ secrets.GH_TOKEN }}" "GH_TOKEN: ${{ secrets.GH_TOKEN }}" "CI secret reference"]
   ["GH_TOKEN_PATH=/tmp/token" "GH_TOKEN_PATH=/tmp/token" "name ends in _PATH"]
   ["API_KEY=4096" "API_KEY=4096" "bare name, no prefix"]
   ["DB_PASSWORD=\"\"" "DB_PASSWORD=\"\"" "empty value"]
   ["authenticate as x-access-token with the app token" "authenticate as x-access-token with the app token" "the word alone"]
   ["GH_TOKEN:\nnext line" "GH_TOKEN:\nnext line" "never crosses a newline"]])

(deftest ^{:stratum 0} token-counts-in-data-stay-numbers-test
  (is (= {:tokens 12 :max_tokens 4096} (sut/redact {:tokens 12 :max_tokens 4096}))))

(def ^{:stratum 0} long-value
  "A value long enough that a pattern which recurses once per character
   overflows the stack."
  (apply str (repeat 50000 "a")))

(deftest ^{:stratum 0} a-string-that-ends-at-the-opening-quote-holds-no-value-test
  (doseq [assignment ["password = " "GH_TOKEN="]
          code       ["'+value+'" "' + value + '" "'.$value.'" "', value, '"
                      "'); write(value); write('" "'; s += value; s += '"]
          :let [text (str "s = '" assignment "\\\"" code "\\\"'")]]
    (testing (str "given " (pr-str text) " → nothing is reported")
      (is (= text (sut/redact text)))
      (is (not (sut/secret-string? text))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} redaction-and-detection-agree-on-every-row-test
  (is (= "[REDACTED]" (sut/marker)) "the rows spell out the marker")
  (doseq [[input expected why] rows]
    (testing (str why ": " (pr-str input))
      (is (= expected (sut/redact input)) "redact")
      (is (= (not= input expected) (sut/secret-string? input)) "secret-string? on the input")
      (is (= expected (sut/redact expected)) "redaction is idempotent")
      (is (not (sut/secret-string? expected)) "redacted text reads clean"))))

(deftest ^{:stratum 1} pattern-secret-string-skips-card-checksums-test
  (testing "ordinary numbers in code can pass the card checksum; the pattern-only check ignores them"
    (let [code "(def retention-ms (* 20 24 60 60 1000))"]
      (is (sut/secret-string? code) "the card checksum fires on this arithmetic")
      (is (not (sut/pattern-secret-string? code)))))
  (testing "it still answers for every pattern row"
    (doseq [[input expected] rows]
      (is (= (not= input expected) (sut/pattern-secret-string? input)) (pr-str input)))))

(deftest ^{:stratum 1} a-long-value-is-redacted-test
  (doseq [[why before after] [["quoted" "GH_TOKEN=\"" "\""]
                              ["closing quote lost" "GH_TOKEN=\"" ""]
                              ["escaped quotes" "GH_TOKEN=\\\"" "\\\""]
                              ["code assignment" "password = \"" "\""]]]
    (testing (str "given a long value, " why " → only the value is replaced")
      (is (= (str before "[REDACTED]" after)
             (sut/redact (str before long-value after)))))))
