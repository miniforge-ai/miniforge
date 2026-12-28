;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0
(ns ai.miniforge.cli.scan-test
  "Tests for the scan CLI command — pack resolution, selector parsing, pipeline."
  (:require
   [clojure.test :refer [deftest testing is]]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.compliance-scanner.interface :as compliance-scanner]
   [ai.miniforge.cli.main :as main]
   [ai.miniforge.cli.main.commands.scan :as sut]
   [ai.miniforge.cli.main.commands.scan.options :as options]
   [ai.miniforge.cli.main.commands.scan.refusals :as refusals]
   [ai.miniforge.cli.main.commands.scan.semantic :as semantic-pass]
   [ai.miniforge.cli.main.commands.shared :as shared]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.policy-pack.interface :as policy-pack]
   [ai.miniforge.semantic-analyzer.interface :as semantic]
   [clojure.java.io :as io]
   [clojure.java.shell :as shell])
  (:import [java.io File]))

;------------------------------------------------------------------------------ Layer 0

;; Access private functions via var
(def ^{:stratum 0} resolve-rules-selector options/resolve-rules-selector)

(def ^{:stratum 0} resolve-pack options/resolve-pack)

(def ^{:stratum 0} build-scan-opts (var-get #'sut/build-scan-opts))

(def ^{:stratum 0} run-semantic-analysis semantic-pass/run-semantic-analysis)

(defn- ^{:stratum 0} with-unreadable-repo
  "Call `f` with the path of a temp git repo that tracks one file and whose
   index is then truncated, so `git ls-files` fails. Git runs with no host
   config, template or inherited GIT_* variable."
  [f]
  (let [dir (doto (File/createTempFile "scan-unreadable" nil) (.delete) (.mkdirs))
        env {"PATH" (System/getenv "PATH") "HOME" (str dir) "XDG_CONFIG_HOME" (str dir)
             "GIT_CONFIG_NOSYSTEM" "1" "GIT_CONFIG_GLOBAL" "/dev/null"}
        git (fn [& args] (apply shell/sh "git" (concat args [:dir dir :env env])))]
    (try
      (git "init" "-q" "--template=")
      (spit (io/file dir "core.clj") "(ns core)")
      (git "add" "core.clj")
      (spit (io/file dir ".git" "index") "DIRC")
      (f (str dir))
      (finally
        (doseq [file (reverse (file-seq dir))] (.delete file))))))

(defn- ^{:stratum 0} with-refusal-fixtures
  "Call `f` with a temp repo directory, a pack file whose one content-scan
   rule has an exclusion that does not compile, and a standards directory
   holding `good.mdc` and `bad.mdc`, whose `excludeGlobs` does not compile.
   The repo is outside any git work tree, so no file is scanned or judged."
  [f]
  (let [repo (doto (File/createTempFile "scan-refused" nil) (.delete) (.mkdirs))
        std  (doto (File/createTempFile "scan-standards" nil) (.delete) (.mkdirs))
        pack (File/createTempFile "glob-pack" ".edn")]
    (try
      (spit pack (pr-str {:pack/rules
                          [{:rule/id         :std/shebang
                            :rule/category   "740"
                            :rule/title      "Shebang"
                            :rule/detection  {:type :content-scan :mode :positive :pattern "^#!"}
                            :rule/applies-to {:file-globs ["**/*.sh"] :exclude-globs ["vendor/{a,b"]}}]}))
      (spit (io/file std "good.mdc") "---\ndewey: \"001\"\n---\nBody")
      (spit (io/file std "bad.mdc") "---\ndewey: \"001\"\nexcludeGlobs:\n  - \"vendor/{a,b\"\n---\nBody")
      (f (str repo) (str pack) (str std))
      (finally
        (.delete pack)
        (doseq [dir [repo std] file (reverse (file-seq dir))] (.delete file))))))

(defn- ^{:stratum 0} with-duplicate-standards
  "Call `f` with a temp repo directory and a standards directory holding
   `a/dup.mdc` and `b/dup.mdc`, which fail the whole directory."
  [f]
  (let [repo (doto (File/createTempFile "scan-dup-repo" nil) (.delete) (.mkdirs))
        std  (doto (File/createTempFile "scan-dup-standards" nil) (.delete) (.mkdirs))]
    (try
      (doseq [sub ["a" "b"]]
        (let [mdc (io/file std sub "dup.mdc")]
          (io/make-parents mdc)
          (spit mdc "---\ndewey: \"001\"\n---\nBody")))
      (f (str repo) (str std))
      (finally
        (doseq [dir [repo std] file (reverse (file-seq dir))] (.delete file))))))

(defn- ^{:stratum 0} run-scan-cmd
  "Run `scan-cmd` on `opts` with exits recorded and no LLM client. Returns
   `{:exits [<code> ...] :output <stdout and stderr>}`."
  [opts]
  (let [exits  (atom [])
        output (with-out-str
                 (binding [*err* *out*]
                   (with-redefs [shared/exit!      (fn [code] (swap! exits conj code) nil)
                                 llm/create-client (fn [& _] (throw (ex-info "no LLM in tests" {})))]
                     (sut/scan-cmd opts))))]
    {:exits @exits :output output}))

;; ============================================================================
;; scan-cmd pipeline regression
;; ============================================================================
(deftest ^{:stratum 0} scan-cmd-stops-on-malformed-pack-test
  (testing "scanner/scan is never called and error printed exactly once when --pack is malformed"
    (let [tmp (File/createTempFile "bad-pack" ".edn")]
      (try
        (spit (.getPath tmp) "{:invalid")
        (let [called (atom false)
              exits  (atom [])
              output (with-out-str
                       (binding [*err* *out*]
                         (with-redefs [compliance-scanner/scan (fn [& _] (reset! called true) {})
                                       shared/exit! (fn [code] (swap! exits conj code) nil)]
                           (sut/scan-cmd {:pack (.getPath tmp)}))))]
          (is (false? @called)
              "scanner/scan must not be called when explicit --pack is malformed")
          (is (= [1] @exits) "a scan that cannot run exits 1")
          (is (= 1 (count (re-seq #"Failed to parse EDN" output)))
              "error diagnostic must appear exactly once"))
        (finally
          (.delete tmp))))))

(deftest ^{:stratum 0} scan-cmd-stops-on-malformed-repo-config-test
  (testing "scanner/scan never called and error printed once when .miniforge/config.edn is malformed"
    (let [tmp-dir (doto (File/createTempFile "test-repo" nil) (.delete) (.mkdirs))]
      (try
        (let [cfg-dir (doto (File. tmp-dir ".miniforge") (.mkdirs))]
          (spit (File. cfg-dir "config.edn") "{:invalid-edn")
          (let [called (atom false)
                exits  (atom [])
                output (with-out-str
                         (binding [*err* *out*]
                           (with-redefs [compliance-scanner/scan (fn [& _] (reset! called true) {})
                                         shared/exit! (fn [code] (swap! exits conj code) nil)]
                             (sut/scan-cmd {:repo (.getPath tmp-dir)}))))]
            (is (false? @called)
                "scanner/scan must not be called when .miniforge/config.edn is malformed")
            (is (= [1] @exits) "a scan that cannot run exits 1")
            (is (= 1 (count (re-seq #"Failed to parse EDN" output)))
                "error diagnostic must appear exactly once")))
        (finally
          (doseq [f (reverse (file-seq tmp-dir))] (.delete f)))))))

(deftest ^{:stratum 0} scan-cmd-stops-on-malformed-configured-pack-test
  (testing "scanner/scan never called and error printed once when a configured pack is malformed"
    (let [tmp-dir  (doto (File/createTempFile "test-repo" nil) (.delete) (.mkdirs))
          bad-pack (File/createTempFile "bad-pack" ".edn")]
      (try
        (let [cfg-dir (doto (File. tmp-dir ".miniforge") (.mkdirs))]
          (spit bad-pack "{:invalid")
          (spit (File. cfg-dir "config.edn")
                (str "{:repo/packs [" (pr-str (.getPath bad-pack)) "]}"))
          (let [called (atom false)
                exits  (atom [])
                output (with-out-str
                         (binding [*err* *out*]
                           (with-redefs [compliance-scanner/scan (fn [& _] (reset! called true) {})
                                         shared/exit! (fn [code] (swap! exits conj code) nil)]
                             (sut/scan-cmd {:repo (.getPath tmp-dir)}))))]
            (is (false? @called)
                "scanner/scan must not be called when a configured pack is malformed")
            (is (= [1] @exits) "a scan that cannot run exits 1")
            (is (= 1 (count (re-seq #"Failed to parse EDN" output)))
                "error diagnostic must appear exactly once")))
        (finally
          (.delete bad-pack)
          (doseq [f (reverse (file-seq tmp-dir))] (.delete f)))))))

(deftest ^{:stratum 0} print-refusals-without-rule-id-test
  (testing "a refusal for a pack rule with no id prints as unknown instead of throwing"
    (let [output (with-out-str
                   (binding [*err* *out*]
                     (refusals/print-refusals!
                      [(anomaly/anomaly :invalid-input "bad glob" {:rule/id nil})])))]
      (is (re-find #"unknown: refused — bad glob" output))))
  (testing "a standards directory's refusal prints its message, which names the directory"
    (let [output (with-out-str
                   (binding [*err* *out*]
                     (refusals/print-refusals!
                      [(anomaly/anomaly :invalid-input "Standards directory s did not compile"
                                        {:standards-dir "s"})])))]
      (is (re-find #"Error: Standards directory s did not compile" output))
      (is (not (re-find #"unknown" output))))))

(deftest ^{:stratum 0} scan-spec-gives-standards-no-default-test
  (testing "the scan spec sets no --standards value, so scan-cmd can tell a named path from none"
    (let [spec (:spec (first (filter #(= ["scan"] (:cmds %)) main/dispatch-table)))]
      (is (contains? spec :standards))
      (is (not (contains? (:standards spec) :default))))))

;------------------------------------------------------------------------------ Layer 1

;; ============================================================================
;; Refused rules
;; ============================================================================
(deftest ^{:stratum 1} scan-cmd-reports-refused-pack-rule-test
  (testing "--pack with a rule whose exclusion does not compile: the scan prints the
            rule and the reason, says it is incomplete, and exits 1"
    (with-refusal-fixtures
      (fn [repo pack _]
        (let [{:keys [exits output]} (run-scan-cmd {:repo repo :pack pack})]
          (is (= [1] exits))
          (is (re-find #"shebang: refused — rule :std/shebang has :exclude-globs pattern 'vendor/\{a,b'"
                       output))
          (is (re-find #"Scan incomplete: 1 refusal\(s\) above" output))
          (is (not (re-find #"Failed to parse EDN" output))))))))

(deftest ^{:stratum 1} scan-cmd-reports-uncompiled-standards-rule-test
  (with-refusal-fixtures
    (fn [repo _ std]
      (testing "a standards file that does not compile at scan time is refused with the
                compile error, and the scan exits 1"
        (let [{:keys [exits output]} (run-scan-cmd {:repo repo :standards std})]
          (is (= [1] exits))
          (is (re-find #"bad: refused — Failed to compile bad\.mdc: frontmatter excludeGlobs has 'vendor/\{a,b'"
                       output))
          (is (re-find #"Scan incomplete: 1 refusal\(s\) above" output))))
      (testing "with --semantic, which compiles the same standards, the rule is reported once"
        (let [{:keys [exits output]} (run-scan-cmd {:repo repo :standards std :semantic true})]
          (is (= [1] exits))
          (is (= 1 (count (re-seq #"bad: refused" output))))
          (is (re-find #"Scan incomplete: 1 refusal\(s\) above" output))))
      (testing "with --pack only the semantic pass compiles the standards, and it reports the rule"
        (let [{:keys [exits output]} (run-scan-cmd {:repo repo :standards std :semantic true
                                                    :pack "kubernetes-1.0.0"})]
          (is (= [1] exits))
          (is (= 1 (count (re-seq #"bad: refused" output)))))))))

(deftest ^{:stratum 1} scan-cmd-keeps-semantic-refusals-when-judging-throws-test
  (testing "--pack with --semantic: only the semantic pass compiles the standards; when
            judging throws (no LLM client) the scan still prints the refused rule and exits 1"
    (with-refusal-fixtures
      (fn [repo _ std]
        (with-redefs [semantic/behavioral-rules     (fn [_] [{:rule/id :std/r}])
                      semantic/select-files-for-rule (fn [& _] ["core.clj"])]
          (let [{:keys [exits output]} (run-scan-cmd {:repo repo :standards std :semantic true
                                                      :pack "kubernetes-1.0.0"})]
            (is (re-find #"Semantic analysis unavailable: no LLM in tests" output))
            (is (re-find #"r: refused — the judge failed, so the rule was not judged: no LLM in tests" output))
            (is (= 1 (count (re-seq #"bad: refused" output))))
            (is (= [1] exits))))))))

(deftest ^{:stratum 1} scan-cmd-reports-standards-directory-that-does-not-compile-test
  (with-duplicate-standards
    (fn [repo std]
      (let [line (re-pattern (str "Standards directory " std " did not compile, so none of its"
                                  " rules ran: more than one file is named dup"))]
        (testing "two standards files of one name: the scan prints the directory and the
                  cause, says it is incomplete, and exits 1"
          (let [{:keys [exits output]} (run-scan-cmd {:repo repo :standards std})]
            (is (= [1] exits))
            (is (re-find line output))
            (is (re-find #"Scan incomplete: 1 refusal\(s\) above" output))))
        (testing "with --semantic the directory is reported once"
          (let [{:keys [exits output]} (run-scan-cmd {:repo repo :standards std :semantic true})]
            (is (= [1] exits))
            (is (= 1 (count (re-seq line output))))))
        (testing "with --pack only the semantic pass compiles the standards, and it reports them"
          (let [{:keys [exits output]} (run-scan-cmd {:repo repo :standards std :semantic true
                                                      :pack "kubernetes-1.0.0"})]
            (is (= [1] exits))
            (is (re-find line output))))))))

;; ============================================================================
;; Rule selector parsing
;; ============================================================================
(deftest ^{:stratum 1} resolve-rules-selector-test
  (testing "nil defaults to :all"
    (is (= :all (resolve-rules-selector nil))))

  (testing "string 'all' returns :all"
    (is (= :all (resolve-rules-selector "all"))))

  (testing "string 'always-apply' returns :always-apply"
    (is (= :always-apply (resolve-rules-selector "always-apply"))))

  (testing "other strings become keywords"
    (is (= :std/clojure (resolve-rules-selector "std/clojure")))))

;; ============================================================================
;; Pack resolution
;; ============================================================================
(deftest ^{:stratum 1} resolve-pack-from-classpath-test
  (testing "loads reference pack by name from classpath"
    (let [pack (resolve-pack "foundations-1.0.0")]
      (is (some? pack))
      (when pack
        (is (= "miniforge/foundations" (:pack/id pack)))
        (is (seq (:pack/rules pack))))))

  (testing "a name with no file and no bundled pack is a :not-found anomaly naming it"
    (let [missing (resolve-pack "nonexistent-pack-9999")]
      (is (= [:not-found :anomalies.scan/pack-not-found {:pack "nonexistent-pack-9999"}]
             [(:anomaly/type missing) (anomaly/subtype missing) (:anomaly/data missing)])))))

(deftest ^{:stratum 1} resolve-pack-from-file-test
  (testing "loads pack from file path"
    (let [pack (resolve-pack "components/compliance-scanner/resources/test-fixtures/clojure-210-pack.edn")]
      (is (some? pack))
      (when pack
        (is (seq (:pack/rules pack)))))))

;; ============================================================================
;; Scan opts construction
;; ============================================================================
(deftest ^{:stratum 1} build-scan-opts-test
  (testing "defaults to :all rules"
    (let [opts (build-scan-opts {} nil)]
      (is (= :all (:rules opts)))))

  (testing "includes pack when provided"
    (let [opts (build-scan-opts {:pack "foundations-1.0.0"} nil)]
      (is (some? (:pack opts)))
      (is (= :all (:rules opts)))))

  (testing "includes since ref when provided"
    (let [opts (build-scan-opts {:since "HEAD~5"} nil)]
      (is (= "HEAD~5" (:since opts)))))

  (testing "passes rules selector through"
    (let [opts (build-scan-opts {:rules "always-apply"} nil)]
      (is (= :always-apply (:rules opts)))))

  (testing "config-pack used when no --pack flag and repo-config is present"
    ;; repo-config with :repo/packs → config-pack is resolved and used
    (let [opts (build-scan-opts {} {:repo/packs ["foundations-1.0.0"]})]
      (is (some? (:pack opts)))))

  (testing "malformed explicit pack returns canonical anomaly"
    (let [tmp  (File/createTempFile "bad-pack" ".edn")
          _    (do (.deleteOnExit tmp) (spit (.getPath tmp) "{:pack/rules [(:invalid"))
          opts (build-scan-opts {:pack (.getPath tmp)}
                                {:repo/packs ["foundations-1.0.0"]})]
      (is (anomaly/anomaly? opts)
          "malformed --pack returns a canonical anomaly")
      (is (= :anomalies.scan/edn-parse-error (anomaly/subtype opts))
          "subtype is :anomalies.scan/edn-parse-error")
      (is (string? (get-in opts [:anomaly/data :source])))))

  (testing "malformed repo config propagates anomaly through build-scan-opts"
    (let [fake-err (anomaly/sub-anomaly :invalid-input :anomalies.scan/edn-parse-error
                                        "EOF while reading"
                                        {:source "test/.miniforge/config.edn"})
          opts     (build-scan-opts {} fake-err)]
      (is (anomaly/anomaly? opts)
          "anomaly repo-config propagates through build-scan-opts"))))

;; ============================================================================
;; Negative-mode violation messages
;; ============================================================================
(deftest ^{:stratum 1} negative-mode-uses-rule-title-test
  (testing "negative-mode violations use rule title, not hardcoded header message"
    (let [k8s    (resolve-pack "kubernetes-1.0.0")
          result (compliance-scanner/scan "." ".standards" {:rules :all :pack k8s})]
      (doseq [v (:violations result)]
        (is (not= "(missing copyright header)" (:current v))
            (str "Violation in " (:file v) " should not use hardcoded header message"))))))

;; ============================================================================
;; Semantic analysis
;; ============================================================================
(deftest ^{:stratum 1} semantic-analysis-refuses-rules-git-cannot-list-test
  (testing "a repo git cannot list → each rule is refused with git's error, none judged or counted as skipped"
    (with-unreadable-repo
      (fn [repo]
        (let [result (atom nil)
              output (with-out-str
                       (with-redefs [policy-pack/compile-standards-pack
                                     (fn [_] {:success? true
                                              :pack {:pack/rules [{:rule/id :std/r
                                                                   :rule/knowledge-content "k"}]}})
                                     llm/create-client (fn [& _] (throw (ex-info "judged" {})))]
                         (reset! result (run-semantic-analysis repo "standards"))))
              [refusal & more] (:rules-refused @result)]
          (is (= [] (:violations @result)))
          (is (nil? more))
          (is (= [:unavailable :std/r] [(:anomaly/type refusal) (get-in refusal [:anomaly/data :rule/id])]))
          (is (re-find #"git could not list the tracked files" (:anomaly/message refusal)))
          (is (not (re-find #"Skipped|judged|unavailable" output)))))))
  (testing "the first listing succeeds and the judge's own listing fails → the rule is refused all the same"
    (with-unreadable-repo
      (fn [repo]
        (let [result (atom nil)
              output (with-out-str
                       (with-redefs [policy-pack/compile-standards-pack
                                     (fn [_] {:success? true
                                              :pack {:pack/rules [{:rule/id :std/r
                                                                   :rule/knowledge-content "k"}]}})
                                     semantic/select-files-for-rule (fn [& _] ["core.clj"])
                                     llm/create-client (fn [& _] :client)]
                         (reset! result (run-semantic-analysis repo "standards"))))
              [refusal & more] (:rules-refused @result)]
          (is (= [] (:violations @result)))
          (is (nil? more))
          (is (= [:unavailable :std/r] [(:anomaly/type refusal) (get-in refusal [:anomaly/data :rule/id])]))
          (is (not (re-find #"error —" output)))))))
  (testing "scan --semantic on that repo prints the rule as refused, says the scan is incomplete, and exits 1"
    (with-unreadable-repo
      (fn [repo]
        (with-redefs [semantic/behavioral-rules (fn [_] [{:rule/id :std/r}])]
          (let [{:keys [exits output]} (run-scan-cmd {:repo repo :pack "kubernetes-1.0.0" :semantic true})]
            (is (re-find #"r: refused — git could not list the tracked files" output))
            (is (re-find #"Scan incomplete: 1 refusal\(s\) above" output))
            (is (= [1] exits))))))))

(deftest ^{:stratum 1} semantic-analysis-keeps-refusals-when-judging-throws-test
  (testing "when the LLM client cannot be created, the pass judges nothing, refuses the
            rule it would have judged, and still returns the standards' refusals"
    (with-refusal-fixtures
      (fn [_ _ std]
        (let [result (atom nil)
              output (with-out-str
                       (with-redefs [semantic/behavioral-rules     (fn [_] [{:rule/id :std/r}])
                                     semantic/select-files-for-rule (fn [& _] ["core.clj"])
                                     llm/create-client (fn [& _] (throw (ex-info "no LLM" {})))]
                         (reset! result (run-semantic-analysis "." std))))]
          (is (re-find #"no LLM" output))
          (is (= [] (:violations @result)))
          (is (= [{:rule/id :std/bad :filename "bad.mdc"} {:rule/id :std/r :status :error}]
                 (mapv :anomaly/data (:rules-refused @result))))))))
  (testing "one rule git cannot list and one it can: judging throws, and both are refused,
            so the scan exits 1"
    (let [unlisted (anomaly/anomaly :unavailable "git could not list the tracked files" {})
          stubs    {#'semantic/behavioral-rules     (fn [_] [{:rule/id :std/a} {:rule/id :std/b}])
                    #'semantic/select-files-for-rule (fn [_ rule] (if (= :std/a (:rule/id rule))
                                                                    unlisted
                                                                    ["core.clj"]))}
          result   (atom nil)
          output   (with-out-str
                     (with-redefs-fn (assoc stubs
                                            #'policy-pack/compile-standards-pack
                                            (fn [_] {:success? true :pack {:pack/rules []}})
                                            #'llm/create-client
                                            (fn [& _] (throw (ex-info "no LLM" {}))))
                       #(reset! result (run-semantic-analysis "." "standards"))))]
      (is (re-find #"Semantic analysis unavailable: no LLM" output))
      (is (= [[:unavailable :std/a] [:unavailable :std/b]]
             (mapv (juxt :anomaly/type (comp :rule/id :anomaly/data)) (:rules-refused @result))))
      (with-refusal-fixtures
        (fn [repo _ _]
          (with-redefs-fn stubs
            #(let [{:keys [exits output]} (run-scan-cmd {:repo repo :pack "kubernetes-1.0.0"
                                                         :semantic true})]
               (is (re-find #"a: refused — git could not list the tracked files" output))
               (is (= [1] exits)))))))))

(deftest ^{:stratum 1} scan-cmd-refuses-a-named-standards-path-that-is-not-a-directory-test
  (with-refusal-fixtures
    (fn [repo pack _]
      (let [missing (str repo "/no-such-standards")
            scanned (atom false)
            run     #(with-redefs [compliance-scanner/scan (fn [& _] (reset! scanned true) nil)]
                       (run-scan-cmd %))]
        (testing "a named path that does not exist exits 1, naming the path, before any scan"
          (let [{:keys [exits output]} (run {:repo repo :standards missing})]
            (is (= [1] exits))
            (is (= 1 (count (re-seq (re-pattern (str "Standards path \\Q" missing "\\E is not a directory"))
                                    output))))
            (is (false? @scanned))))
        (testing "a named path that is a file is refused the same way"
          (is (= [1] (:exits (run {:repo repo :standards pack})))))
        (testing "with no --standards, a missing default is not refused"
          (is (nil? (options/standards-refusal {})))
          (is (= [] (:exits (run-scan-cmd {:repo repo :pack "kubernetes-1.0.0"})))))))))

(deftest ^{:stratum 1} scan-refuses-a-pack-that-cannot-be-found-test
  (testing "repo-config packs with no rules are kept, so the standards are not scanned in their place"
    (let [empty-pack (doto (File/createTempFile "empty-pack" ".edn") (.deleteOnExit))]
      (spit empty-pack (pr-str {:pack/rules []}))
      (is (= {:pack/rules []} (:pack (build-scan-opts {} {:repo/packs [(.getPath empty-pack)]}))))))
  (testing "a pack file that parses to something other than a pack is refused, not read as no pack"
    (doseq [content ["nil" "false" "" "[]" "\"x\"" "{}" "{:pack/rules {}}"]]
      (let [f (doto (File/createTempFile "not-a-pack" ".edn") (.deleteOnExit))]
        (spit f content)
        (is (= :anomalies.scan/pack-invalid (anomaly/subtype (resolve-pack (.getPath f)))) content)
        (is (= :anomalies.scan/pack-invalid
               (anomaly/subtype (build-scan-opts {} {:repo/packs [(.getPath f)]})))
            content))))
  (testing "a repo-config pack that cannot be found is the :not-found anomaly, not a scan without it"
    (is (= :anomalies.scan/pack-not-found
           (anomaly/subtype (build-scan-opts {} {:repo/packs ["foundations-1.0.0" "nonexistent-pack-9999"]})))))
  (with-refusal-fixtures
    (fn [repo _ std]
      (testing "a repo-config pack with no rules is the rule source: the standards directory, whose
                bad.mdc would be refused, is not compiled, and the output names the empty pack"
        (let [empty-pack (doto (File/createTempFile "empty-pack" ".edn") (.deleteOnExit))
              config     (io/file repo ".miniforge" "config.edn")]
          (spit empty-pack (pr-str {:pack/rules []}))
          (io/make-parents config)
          (spit config (pr-str {:repo/packs [(.getPath empty-pack)]}))
          (let [{:keys [exits output]} (run-scan-cmd {:repo repo :standards std :no-lint true})]
            (is (= [] exits))
            (is (re-find (re-pattern (str "Pack \\Q" (.getPath empty-pack) "\\E has no rules")) output))
            (is (not (re-find #"bad\.mdc" output))))
          (.delete config)))
      (let [scanned (atom false)]
        (testing "scan --pack with a name that cannot be found exits 1, naming it once, before any scan"
          (let [{:keys [exits output]}
                (with-redefs [compliance-scanner/scan (fn [& _] (reset! scanned true) nil)]
                  (run-scan-cmd {:repo repo :pack "nonexistent-pack-9999"}))]
            (is (= [1] exits))
            (is (= 1 (count (re-seq #"Pack nonexistent-pack-9999 is neither a file nor a bundled pack" output))))
            (is (false? @scanned))))
        (testing "scan --pack with a file holding nil exits 1, naming it once, before any scan"
          (let [f (doto (File/createTempFile "nil-pack" ".edn") (.deleteOnExit))
                _ (spit f "nil")
                {:keys [exits output]}
                (with-redefs [compliance-scanner/scan (fn [& _] (reset! scanned true) nil)]
                  (run-scan-cmd {:repo repo :pack (.getPath f)}))]
            (is (= [1] exits))
            (is (= 1 (count (re-seq #"is not a map with a :pack/rules list" output))))
            (is (not (re-find #"Failed to parse EDN" output)))
            (is (false? @scanned))))))))

(deftest ^{:stratum 1} scan-cmd-prints-each-skipped-and-refused-file-test
  (with-refusal-fixtures
    (fn [repo _ _]
      (testing "a file the scan skipped is printed with its reason"
        (let [{:keys [exits output]}
              (with-redefs [compliance-scanner/scan
                            (fn [& _] {:violations [] :rules-scanned [] :files-scanned 1 :scan-duration-ms 1
                                       :files-skipped [{:path "linked.clj" :reason :symlink}]})]
                (run-scan-cmd {:repo repo :pack "kubernetes-1.0.0"}))]
          (is (= [] exits))
          (is (re-find #"Not scanned \(symlink\): linked\.clj" output))))
      (testing "a file --execute refused to patch is printed"
        (let [refusal (anomaly/anomaly :invalid-input "linked.clj: not patched" {:file "linked.clj"})
              output  (with-out-str
                        (binding [*err* *out*]
                          (with-redefs [compliance-scanner/execute!
                                        (fn [& _] {:violations-fixed 0 :files-changed 0
                                                   :files-refused [refusal]})]
                            ((var-get #'sut/execute-if-requested)
                             {:dag-tasks [{:task/violations [{:auto-fixable? true}]}]} repo true))))]
          (is (re-find #"linked\.clj: not patched" output)))))))

(deftest ^{:stratum 1} scan-refuses-a-pack-or-repo-config-it-cannot-read-test
  (with-refusal-fixtures
    (fn [repo _ std]
      (let [scanned (atom false)
            run     #(with-redefs [compliance-scanner/scan (fn [& _] (reset! scanned true) nil)]
                       (run-scan-cmd %))
            config  (io/file repo ".miniforge" "config.edn")]
        (testing "a directory given as a pack is the :file-unreadable anomaly, not an exception"
          (is (= :anomalies.scan/file-unreadable (anomaly/subtype (resolve-pack std))))
          (is (= :anomalies.scan/file-unreadable
                 (anomaly/subtype (build-scan-opts {} {:repo/packs [std]})))))
        (testing "scan --pack with a directory exits 1, naming it once, before any scan"
          (let [{:keys [exits output]} (run {:repo repo :pack std})]
            (is (= [1] exits))
            (is (= 1 (count (re-seq (re-pattern (str "\\Q" std "\\E could not be read, so none of its rules can run"))
                                    output))))
            (is (not (re-find #"Scan failed" output)))))
        (testing "a directory listed in the repo config's :repo/packs exits 1 the same way"
          (io/make-parents config)
          (spit config (pr-str {:repo/packs [std]}))
          (let [{:keys [exits output]} (run {:repo repo})]
            (is (= [1] exits))
            (is (re-find (re-pattern (str "\\Q" std "\\E could not be read")) output)))
          (.delete config))
        (testing "a repo config that is a directory exits 1 the same way"
          (.mkdirs config)
          (let [{:keys [exits output]} (run {:repo repo})]
            (is (= [1] exits))
            (is (re-find #"config\.edn could not be read" output))
            (is (not (re-find #"Scan failed" output))))
          (.delete config))
        (testing "none of them was scanned"
          (is (false? @scanned)))))))
