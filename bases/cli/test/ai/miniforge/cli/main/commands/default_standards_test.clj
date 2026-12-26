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
(ns ai.miniforge.cli.main.commands.default-standards-test
  "With no pack, `pr review`, `pr review-monitor` and `scan` refuse to run
   when their standards directory, the default included, is missing or
   defines no rule: each would otherwise report no findings with no rule
   run. A named pack still runs with no standards directory. Each test points the default at a
   temp directory it owns, so the checkout's own standards are never read."
  (:require
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing use-fixtures]]
   [ai.miniforge.cli.main.commands.pr-review :as pr-review]
   [ai.miniforge.cli.main.commands.pr-review-monitor :as monitor]
   [ai.miniforge.cli.main.commands.rule-source-fixtures :as fx]
   [ai.miniforge.cli.main.commands.scan :as scan]
   [ai.miniforge.cli.main.commands.scan.options :as options]
   [ai.miniforge.cli.main.commands.shared :as shared]
   [ai.miniforge.compliance-scanner.interface :as scanner]
   [ai.miniforge.pr-lifecycle.interface :as pr-lifecycle])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private rule-mdc
  "An .mdc file that compiles to one rule."
  "---\ndewey: \"001\"\n---\nBody")

(def ^{:stratum 0} ^:private bad-mdc
  "An .mdc file whose `excludeGlobs` does not compile, so it defines no rule
   and is refused."
  "---\ndewey: \"001\"\nexcludeGlobs:\n  - \"vendor/{a,b\"\n---\nBody")

(def ^{:stratum 0} ^:private no-rule-cases
  "Each default that defines no rule: a label, its files (nil for no
   directory), and the subtype of its refusal."
  [["a missing default" nil :anomalies.scan/standards-not-found]
   ["an empty default directory" {} :anomalies.scan/standards-empty]
   ["a default directory with files but no .mdc" {"README.md" "x" "sub/notes.txt" "y"}
    :anomalies.scan/standards-empty]])

(def ^{:stratum 0} ^:private passed
  "A review result with no findings."
  {:pr-review/comments [] :pr-review/summary {:total 0 :auto-fixable 0 :needs-review 0
                                              :files-affected 0 :rules-violated 0}})

(defn- ^{:stratum 0} with-base
  "Call `f` with the path of a temp directory, deleted afterwards."
  [f]
  (let [base (.toFile (Files/createTempDirectory "default-standards" (make-array FileAttribute 0)))]
    (try
      (f (str base))
      (finally
        (doseq [file (reverse (file-seq base))] (.delete file))))))

(defn- ^{:stratum 0} standards-dir!
  "A new directory under `base` holding `files`, a map of relative path to
   content, and its path; with nil `files`, only a path under `base` that
   does not exist."
  [base files]
  (let [dir (io/file base (str (random-uuid)))]
    (when files
      (.mkdirs dir)
      (doseq [[rel content] files]
        (io/make-parents (io/file dir rel))
        (spit (io/file dir rel) content)))
    (str dir)))

(defn- ^{:stratum 0} named-in
  "A pattern matching the refusal line that names standards path `dir`."
  [dir]
  (re-pattern (str "Standards path \\Q" dir "\\E (is not a directory|defines no rules)")))

(defn- ^{:stratum 0} scan-in
  "Run `scan-cmd` on `opts` for `repo` with the default standards at
   `default`, exits recorded and the scan counted, not run. Returns
   `{:exits :scans :output}`."
  [repo default opts]
  (let [exits (atom []) scans (atom 0)
        output (with-out-str
                 (binding [*err* *out*]
                   (with-redefs [scan/default-standards-path default
                                 shared/exit!                (fn [code] (swap! exits conj code) nil)
                                 scanner/scan                (fn [& _] (swap! scans inc)
                                                               {:violations [] :files-scanned 0
                                                                :scan-duration-ms 0})]
                     (scan/scan-cmd (merge {:repo repo :no-lint true} opts)))))]
    {:exits @exits :scans @scans :output output}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} review
  "Run `run-pr-review!` on `opts`, posting to PR 1, with the default
   standards at `default` and the scan and post counted, not run. Returns
   `{:result :scans :posts :output}`."
  [default opts]
  (let [scans (atom 0) posts (atom 0) result (atom nil)
        output (with-out-str
                 (binding [*err* *out*]
                   (with-redefs [pr-review/default-standards-path default
                                 scanner/pr-review                (fn [& _] (swap! scans inc) passed)
                                 pr-lifecycle/post-review!        (fn [& _] (swap! posts inc))]
                     (reset! result (pr-review/run-pr-review!
                                     fx/*repo* (merge {:base-ref "origin/main" :post? true
                                                        :pr-number 1 :commit-id "abc"}
                                                       opts))))))]
    {:result @result :scans @scans :posts @posts :output output}))

(deftest ^{:stratum 1} standards-whose-files-fail-to-compile-are-left-to-the-scan-test
  (testing "a directory whose one file fails to compile, or that fails as a whole, is not
            refused as empty: the scan refuses it and names each failure"
    (with-base
      (fn [base]
        (doseq [files [{"bad.mdc" bad-mdc} {"a/dup.mdc" rule-mdc "b/dup.mdc" rule-mdc}]]
          (is (nil? (options/standards-dir-refusal (standards-dir! base files))) (pr-str (keys files))))))))

(deftest ^{:stratum 1} a-scan-with-no-pack-refuses-a-default-that-defines-no-rule-test
  (with-base
    (fn [base]
      (let [repo (standards-dir! base {})]
        (doseq [[label files _] no-rule-cases]
          (testing label
            (let [dir (standards-dir! base files)
                  {:keys [exits scans output]} (scan-in repo dir {})]
              (is (= [1] exits))
              (is (= 1 (count (re-seq (named-in dir) output))) "the refusal is printed once")
              (is (zero? scans)))))
        (testing "with a named pack, a missing default is not refused"
          (is (= {:exits [] :scans 1}
                 (select-keys (scan-in repo (standards-dir! base nil) {:pack "kubernetes-1.0.0"})
                              [:exits :scans]))))
        (testing "a default directory with a rule is scanned"
          (is (= {:exits [] :scans 1}
                 (select-keys (scan-in repo (standards-dir! base {"rule.mdc" rule-mdc}) {})
                              [:exits :scans]))))))))

(deftest ^{:stratum 1} a-review-monitor-with-no-pack-exits-1-on-a-default-that-defines-no-rule-test
  (with-base
    (fn [base]
      (let [run (fn [default opts]
                  (let [exits (atom []) lists (atom 0)
                        output (with-out-str
                                 (binding [*err* *out*]
                                   (with-redefs [pr-review/default-standards-path default
                                                 shared/exit!                     #(swap! exits conj %)
                                                 pr-lifecycle/poll-open-prs       (fn [& _] (swap! lists inc) {})
                                                 pr-lifecycle/current-github-login (fn [_] "me")]
                                     (monitor/pr-review-monitor-cmd (merge {:repo base :author "me"} opts)))))]
                    {:exits @exits :lists @lists :output output}))]
        (doseq [[label files _] no-rule-cases]
          (testing label
            (let [dir (standards-dir! base files)
                  {:keys [exits lists output]} (run dir {})]
              (is (= [1] exits))
              (is (re-find (named-in dir) output))
              (is (zero? lists) "no PR is listed"))))
        (testing "a default whose links loop exits 1 at once, before it compiles"
          (let [dir (standards-dir! base {"rule.mdc" rule-mdc})]
            (fx/write! dir {"x" [:link "."] "y" [:link "."]})
            (let [review (future (run dir {}))
                  result (deref review 10000 nil)]
              (fx/write! dir {"x" nil "y" nil})
              (deref review 60000 nil)
              (is (= {:exits [1] :lists 0} (select-keys result [:exits :lists]))))))
        (testing "a default with a rule, or a named pack with no default, lists the PRs"
          (doseq [[default opts] [[(standards-dir! base {"rule.mdc" rule-mdc}) {}]
                                  [(standards-dir! base nil) {:pack "kubernetes-1.0.0"}]]]
            (is (= {:exits [] :lists 1} (select-keys (run default opts) [:exits :lists])) (pr-str opts))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} a-review-with-no-pack-refuses-a-default-that-defines-no-rule-test
  (with-base
    (fn [base]
      (doseq [[label files subtype] no-rule-cases]
        (testing label
          (let [dir (standards-dir! base files)
                {:keys [result scans posts output]} (review dir {})]
            (is (= subtype (:anomaly/subtype result)))
            (is (re-find (named-in dir) output))
            (is (= [0 0] [scans posts]) "nothing is scanned or posted")))))))

(deftest ^{:stratum 2} a-review-runs-with-rules-or-a-named-pack-test
  (with-base
    (fn [base]
      (testing "a default directory with a rule is scanned"
        (is (= [passed 1] ((juxt :result :scans) (review (standards-dir! base {"rule.mdc" rule-mdc}) {})))))
      (testing "a named pack runs with no standards directory at all"
        (let [pack (str (io/file (standards-dir! base {"p.edn" (pr-str {:pack/rules []})}) "p.edn"))]
          (is (= [passed 1] ((juxt :result :scans) (review (standards-dir! base nil) {:pack pack})))))))))

(use-fixtures :once fx/with-empty-repo)
