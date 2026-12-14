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
(ns ai.miniforge.compliance-scanner.scan-content-test
  "Content-scan rules: whole-file `:multiline?` matching, the suggestion
   computed in the match's context, and where the patch lands."
  (:require [clojure.test :refer [deftest is testing]]
            [ai.miniforge.compliance-scanner.classify         :as classify]
            [ai.miniforge.compliance-scanner.execute-patch    :as patch]
            [ai.miniforge.compliance-scanner.scan-content     :as sut]
            [ai.miniforge.compliance-scanner.scan-pack-config :as pack-config]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} shebang-without-bb-pattern
  "The bb-over-shell (740) pattern: a shell or Python shebang on the first
   line of a file that never mentions `bb`. It only works on the whole file."
  "\\A#![^\\n]*\\b(bash|sh|zsh|python[0-9.]*)\\b(?![\\s\\S]*\\bbb\\b)")

(def ^{:stratum 0} bash-shebang
  "The first line of every script below."
  "#!/usr/bin/env bash")

(def ^{:stratum 0} shebang-line
  "The line a whole-file match reports for a shebang hit."
  1)

(def ^{:stratum 0} joining-remediation
  "A mechanical, auto-fixable replacement, as a compiled pack rule carries it."
  {:strategy :mechanical :replacement "joined" :auto-fixable-default true})

(def ^{:stratum 0} two-line-content
  "A file with `first` and `second` on consecutive lines."
  "start\nfirst\nsecond\nend\n")

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} thin-shim
  "A permitted shim: a guard and a bb invocation, `bb` on a later line."
  (str bash-shebang "\nset -e\nexec bb build:release\n"))

(def ^{:stratum 1} plain-script
  "Automation logic in shell, with no bb invocation."
  (str bash-shebang "\necho building\nmake all\n"))

(defn ^{:stratum 1} shell-rule-cfg
  "The scanner config for a 740-style pack rule, shaped like the one in
   miniforge-standards.pack.edn, with `:multiline?` as given."
  [multiline?]
  (pack-config/pack-rule->detection-config
   {:rule/id         :std/bb-over-shell
    :rule/category   "740"
    :rule/title      "Babashka tasks over shell and Python scripts"
    :rule/detection  (cond-> {:type    :content-scan
                              :pattern shebang-without-bb-pattern
                              :mode    :positive}
                       multiline? (assoc :multiline? true))
    :rule/applies-to {:file-globs ["**/*.sh"]}}))

(defn ^{:stratum 1} joining-rule-cfg
  "A rule with a mechanical replacement, the given pattern, and
   `:multiline?` as given."
  [pattern multiline?]
  (pack-config/pack-rule->detection-config
   {:rule/id          :std/joining-example
    :rule/category    "999"
    :rule/title       "Joining example"
    :rule/detection   (cond-> {:type    :content-scan
                               :pattern pattern
                               :mode    :positive}
                        multiline? (assoc :multiline? true))
    :rule/remediation joining-remediation
    :rule/applies-to  {:file-globs ["**/*.txt"]}}))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} pack-config-carries-multiline-test
  (testing "given a pack rule with :multiline? true → the scanner config keeps it"
    (is (true? (:multiline? (shell-rule-cfg true)))))
  (testing "given a pack rule without it → the scanner config has none"
    (is (nil? (:multiline? (shell-rule-cfg false))))))

(deftest ^{:stratum 2} multiline-rule-scans-whole-file-test
  (let [cfg (shell-rule-cfg true)]
    (testing "given a shim that invokes bb on a later line → no violation"
      (is (empty? (sut/scan-file cfg "scripts/release.sh" thin-shim))))
    (testing "given a script that never mentions bb → one violation, at its shebang"
      (let [[v & more] (sut/scan-file cfg "scripts/build.sh" plain-script)]
        (is (nil? more))
        (is (= shebang-line (:line v)))
        (is (= bash-shebang (:current v)))))))

(deftest ^{:stratum 2} per-line-rule-misses-later-lines-test
  (testing "given no :multiline? → the lookahead sees only the shebang line, so a shim is flagged"
    (is (= 1 (count (sut/scan-file (shell-rule-cfg false)
                                   "scripts/release.sh"
                                   thin-shim))))))

(deftest ^{:stratum 2} spanning-match-is-never-auto-fixable-test
  (testing "given an auto-fixable rule whose match crosses a line break → classify leaves it for review"
    (let [cfg        (joining-rule-cfg "first\\nsecond" true)
          scanned    (sut/scan-file cfg "notes.txt" two-line-content)
          enriched   (mapv #(pack-config/enrich-violation % joining-remediation) scanned)
          [v & more] (classify/classify-violations enriched)]
      (is (nil? more))
      (is (= "first\nsecond" (:current v)))
      (is (= "joined" (:suggested v)))
      (is (false? (:auto-fixable? v))))))

(deftest ^{:stratum 2} suggestion-uses-the-match-context-test
  (testing "given a match that needs its lookahead → the suggestion is computed in the file, so it replaces the match"
    (let [cfg        (joining-rule-cfg "first(?=\\nsecond)" true)
          scanned    (sut/scan-file cfg "notes.txt" two-line-content)
          enriched   (mapv #(pack-config/enrich-violation % joining-remediation) scanned)
          [v & more] (classify/classify-violations enriched)]
      (is (nil? more))
      (is (= "first" (:current v)))
      (is (= "joined" (:suggested v)))
      (is (true? (:auto-fixable? v)))))
  (testing "given an alternation whose other branch matches inside the isolated text → the suggestion still replaces the match"
    (let [cfg (joining-rule-cfg "first(?=\\nsecond)|i" true)
          [v] (sut/scan-file cfg "notes.txt" two-line-content)]
      (is (= "first" (:current v)))
      (is (= "joined" (:suggested v))))))

(deftest ^{:stratum 2} patch-replaces-the-matched-occurrence-test
  (testing "given a whole-file match on the second of two equal words → the patch replaces the second"
    (let [content "foo foo\nbar\n"
          [v]     (->> (sut/scan-file (joining-rule-cfg "foo(?=\\nbar)" true) "notes.txt" content)
                       (mapv #(pack-config/enrich-violation % joining-remediation))
                       classify/classify-violations)]
      (is (= 5 (:column v)))
      (is (true? (:auto-fixable? v)))
      (is (= "foo joined\nbar\n" (:content (patch/patch-file-content content [v]))))))
  (testing "given a per-line match that is not the first occurrence of its text → the patch replaces the match"
    (let [content "xfoo foo\n"
          [v]     (->> (sut/scan-file (joining-rule-cfg "\\bfoo\\b" false) "notes.txt" content)
                       (mapv #(pack-config/enrich-violation % joining-remediation))
                       classify/classify-violations)]
      (is (= 6 (:column v)))
      (is (= "xfoo joined\n" (:content (patch/patch-file-content content [v])))))))
