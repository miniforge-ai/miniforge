;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.interface-test
  "The suite reports every check of every need, names the adapter behind
   each result, and passes only what ran and passed."
  (:require
   [ai.miniforge.hosting-target.interface :as sut]
   [ai.miniforge.hosting-target.needs :as needs]
   [ai.miniforge.hosting-target.owner :as owner]
   [babashka.fs :as fs]
   [clojure.edn :as edn]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} local-target
  "The target file this repository ships."
  "resources/qualification/hosting-targets/local.edn")

(defn- ^{:stratum 0} run
  "Run the suite on the target file `file`: its `:exit` code, the `:rows`
   of its report by criterion, the whole `:report`, and the text it
   printed as `:out` and `:err`."
  [file directory]
  (let [out-dir (str (fs/path directory "reports"))
        build {:build/git-sha (str/join (repeat 40 "a")) :build/clean? true :build/deps-hash (str/join (repeat 64 "b"))}
        err (java.io.StringWriter.)
        exit (promise)
        out (with-out-str
              (binding [*err* err]
                (deliver exit (sut/qualify! ["bb" "qualify" file] {:out-dir out-dir :build-fn (constantly build)}))))
        report (some-> (first (fs/glob directory "reports/**.edn")) fs/file slurp edn/read-string)]
    {:exit @exit :report report :out out :err (str err)
     :rows (into {} (map (juxt :criterion/id identity)) (:report/criteria report))}))

(defn- ^{:stratum 0} statuses
  "The rows' criteria, by status, for the need named `need`."
  [{:keys [rows]} need]
  (-> (group-by :criterion/status (filter #(= need (namespace (:criterion/id %))) (vals rows)))
      (update-vals #(set (map (comp name :criterion/id) %)))))

(deftest ^{:stratum 0} each-need-declares-the-checks-its-fixture-reports-test
  (doseq [{:need/keys [id run checks]} needs/needs :when run]
    (is (= checks (map :check/id (run {:make-target #(throw (ex-info "no target" {}))}))) id)))

(defn- ^{:stratum 0} target
  "The text of a target file with `adapters`, each a name and settings."
  [adapters]
  (pr-str {:target/id :owned
           :target/adapters (update-vals adapters (fn [[adapter settings]]
                                                    (cond-> {:adapter/name adapter}
                                                      settings (assoc :adapter/settings settings))))}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} run-text
  "Run the suite on a target file that holds `text`."
  [text]
  (fs/with-temp-dir [directory {}]
    (let [file (str (fs/path directory "target.edn"))]
      (spit file text)
      (run file directory))))

(deftest ^{:stratum 1} the-local-target-is-not-qualified-yet-test
  (fs/with-temp-dir [directory {}]
    (let [{:keys [exit report rows] :as result} (run local-target directory)]
      (is (= [1 :verdict/incomplete :hosting-target/local] [exit (:report/verdict report) (:report/gate-id report)]))
      (is (= ["bb" "qualify" local-target] (:report/command report)))
      (is (= "The key that signs runtime authority" (get-in rows [:key-custody/key-export-refused :criterion/description])))
      (is (= (set (for [need needs/needs check (:need/checks need)] (needs/criterion-id need check)))
             (set (keys rows))))
      (is (= {:status/pass #{"sign-verify-roundtrip" "false-signatures-refused" "other-key-refused"}
              :status/unrun #{"key-export-refused" "signing-as-other-refused"}}
             (statuses result "key-custody")))
      (is (= {:adapter/name 'ai.miniforge.hosting-target.local/key-custody :adapter/owner :owner/miniforge}
             (dissoc (get-in rows [:key-custody/sign-verify-roundtrip :criterion/observed]) :check/detail)))
      (testing "a need without an adapter, or without a fixture, says so"
        (is (= ["The target names no adapter for this need" "The suite has no checks for this need yet"]
               (map #(get-in rows [% :criterion/reason]) [:audit-sink/append-read-roundtrip :cluster/conformance])))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} an-owners-adapter-is-named-as-theirs-test
  (let [settings {:exports? false :key-name "fixture"}
        {:keys [rows] :as result}
        (run-text (target {:key-custody [`owner/key-custody settings] :audit-sink [`owner/audit-sink nil]}))]
    (is (= [:status/pass] (keys (statuses result "key-custody"))))
    (is (= {:status/pass #{"append-read-roundtrip"}
            :status/unrun #{"rewritten-middle-entry-detected" "rewritten-last-entry-detected"
                            "deleted-newest-entries-detected"}}
           (statuses result "audit-sink")))
    (is (= :owner/target (get-in rows [:key-custody/key-export-refused :criterion/observed :adapter/owner])))
    (testing "its adapter got the settings, and a directory that is gone"
      (let [[got directory] @owner/calls]
        (is (= [settings false] [got (fs/exists? directory)]))))))

(deftest ^{:stratum 2} the-report-is-tied-to-the-target-file-test
  (let [config-hash #(get-in (run-text (target {:key-custody [`owner/key-custody {:key-name %}]}))
                             [:report :report/config-hash])]
    (is (apply distinct? (map config-hash ["one" "another"])))))

(deftest ^{:stratum 2} a-target-that-grants-what-it-must-refuse-fails-test
  (let [{:keys [exit report out] :as result}
        (run-text (target {:key-custody [`owner/key-custody {:exports? true}]}))]
    (is (= [1 :verdict/fail] [exit (:report/verdict report)]))
    (is (= #{"key-export-refused"} (:status/fail (statuses result "key-custody"))))
    (is (str/includes? out "fail :key-custody/key-export-refused"))
    (is (not (str/includes? (str report out) owner/secret)))))

(deftest ^{:stratum 2} an-adapter-that-does-not-open-fails-its-checks-test
  (doseq [[adapter thrown] [[`owner/unopened "clojure.lang.ExceptionInfo"] [`owner/unasserted "java.lang.AssertionError"]]]
    (let [{:keys [report rows] :as result} (run-text (target {:key-custody [adapter nil]}))]
      (is (= [:status/fail] (keys (statuses result "key-custody"))) adapter)
      (is (= {:thrown thrown} (get-in rows [:key-custody/sign-verify-roundtrip :criterion/observed :check/detail])))
      (is (not (str/includes? (str report) owner/secret))))))

(deftest ^{:stratum 2} a-target-file-that-cannot-be-used-runs-nothing-test
  (doseq [[text told] [["{" "could not be read"]
                       ["{}" "is not a hosting target"]
                       ["{:target/id :owned :target/adapters {} :target/vendor :any}" "is not a hosting target"]
                       [(target {:coffee [`owner/key-custody nil]}) "is not a hosting target"]
                       [(target {:key-custody [`owner/nothing nil]}) "owner/nothing does not exist"]
                       [(target {:key-custody ['no.such.namespace/adapter nil]})
                        "no.such.namespace/adapter could not be loaded: java.io.FileNotFoundException"]]]
    (let [{:keys [exit report err]} (run-text text)]
      (is (= [2 nil] [exit report]) text)
      (is (str/includes? err told))))
  (is (= 2 (binding [*err* (java.io.StringWriter.)] (sut/qualify! ["bb" "qualify" "no/such/file.edn"])))))
