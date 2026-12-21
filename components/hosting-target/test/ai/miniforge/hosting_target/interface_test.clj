;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.interface-test
  "The suite reports every check of every need, names the adapter behind
   each result, and passes only what ran and passed. The local target's
   run is a qualification project test: it syncs key files to disk, which
   takes longer than a component test may."
  (:require
   [ai.miniforge.hosting-target.interface :as sut]
   [ai.miniforge.hosting-target.needs :as needs]
   [ai.miniforge.hosting-target.owner :as owner]
   [ai.miniforge.hosting-target.runs :as runs]
   [babashka.fs :as fs]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} no-target
  "A fixture's `:make-target` that cannot make one."
  []
  (throw (ex-info "no target" {})))

(defn- ^{:stratum 0} adapter-entry
  "A target file's entry for an adapter: its name, and its settings when
   given."
  [[adapter settings]]
  (cond-> {:adapter/name adapter} settings (assoc :adapter/settings settings)))

(defn- ^{:stratum 0} run-text
  "Run the suite on a target file that holds `text`."
  [text]
  (fs/with-temp-dir [directory {}]
    (let [file (str (fs/path directory "target.edn"))]
      (spit file text)
      (runs/run file directory))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} each-need-declares-the-checks-its-fixture-reports-test
  (doseq [{:need/keys [id run checks]} needs/needs :when run]
    (is (= checks (map :check/id (run {:make-target no-target}))) id)))

(defn- ^{:stratum 1} target
  "The text of a target file with `adapters`, each a name and settings."
  [adapters]
  (let [entries (update-vals adapters adapter-entry)]
    (pr-str {:target/id :owned :target/adapters entries})))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} an-owners-adapter-is-named-as-theirs-test
  (let [settings {:exports? false :key-name "fixture"}
        text (target {:key-custody [`owner/key-custody settings] :audit-sink [`owner/audit-sink nil]})
        {:keys [rows] :as result} (run-text text)]
    (is (= [:status/pass] (keys (runs/statuses result "key-custody"))))
    (is (= {:status/pass #{"append-read-roundtrip"}
            :status/unrun #{"rewritten-middle-entry-detected" "rewritten-last-entry-detected"
                            "deleted-newest-entries-detected"}}
           (runs/statuses result "audit-sink")))
    (is (= :owner/target (get-in rows [:key-custody/key-export-refused :criterion/observed :adapter/owner])))
    (testing "each adapter got its settings, and an empty directory of its own that is gone"
      (let [{:keys [key-custody audit-sink]} @owner/calls]
        (is (= [[settings true] [nil true]] (map (juxt :settings :empty?) [key-custody audit-sink])))
        (is (not= (:directory key-custody) (:directory audit-sink)))
        (is (not-any? (comp fs/exists? :directory) [key-custody audit-sink]))))))

(deftest ^{:stratum 2} the-report-is-tied-to-the-target-file-test
  (let [texts (map #(target {:key-custody [`owner/key-custody {:key-name %}]}) ["one" "another"])
        hashes (map #(get-in (run-text %) [:report :report/config-hash]) texts)]
    (is (apply distinct? hashes))))

(deftest ^{:stratum 2} a-target-that-grants-what-it-must-refuse-fails-test
  (let [text (target {:key-custody [`owner/key-custody {:exports? true}]})
        {:keys [exit report out] :as result} (run-text text)]
    (is (= [1 :verdict/fail] [exit (:report/verdict report)]))
    (is (= #{"key-export-refused"} (:status/fail (runs/statuses result "key-custody"))))
    (is (str/includes? out "fail :key-custody/key-export-refused"))
    (is (not (str/includes? (str report out) owner/secret)))))

(deftest ^{:stratum 2} an-adapter-that-does-not-open-fails-its-checks-test
  (doseq [[adapter thrown] [[`owner/unopened "clojure.lang.ExceptionInfo"] [`owner/unasserted "java.lang.AssertionError"]]]
    (let [{:keys [report rows] :as result} (run-text (target {:key-custody [adapter nil]}))]
      (is (= [:status/fail] (keys (runs/statuses result "key-custody"))) adapter)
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
