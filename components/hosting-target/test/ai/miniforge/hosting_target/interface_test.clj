;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.interface-test
  "A target file the suite cannot use runs nothing, and each need's fixture
   reports the checks it declares. Runs of the suite on a target are
   qualification project tests: they sync files to disk, which takes longer
   than a component test may."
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

(deftest ^{:stratum 0} a-target-file-that-cannot-be-used-runs-nothing-test
  (doseq [[text told] [["{" "could not be read"]
                       ["{}" "is not a hosting target"]
                       ["{:target/id :owned :target/adapters {} :target/vendor :any}" "is not a hosting target"]
                       [(runs/target {:coffee [`owner/key-custody nil]}) "is not a hosting target"]
                       [(runs/target {:key-custody [`owner/nothing nil]}) "owner/nothing does not exist"]
                       [(runs/target {:key-custody [`owner/secret nil]}) "owner/secret is not a function"]
                       [(runs/target {:key-custody ['no.such.namespace/adapter nil]})
                        "no.such.namespace/adapter could not be loaded: java.io.FileNotFoundException"]]]
    (let [{:keys [exit report err]} (runs/run-text text)]
      (is (= [2 nil] [exit report]) text)
      (is (str/includes? err told))))
  (is (= 2 (binding [*err* (java.io.StringWriter.)] (sut/qualify! ["bb" "qualify" "no/such/file.edn"])))))

(deftest ^{:stratum 0} an-interrupt-ends-the-command-test
  (testing "given an adapter whose checks are interrupted → the command throws the interrupt on, and writes no report"
    (fs/with-temp-dir [directory {}]
      (let [file (str (fs/path directory "target.edn"))
            _ (spit file (runs/target {:key-custody [`owner/interrupted nil]}))
            ended (try (runs/run file directory) (catch InterruptedException _ :interrupted))
            ;; Read before `is`, which can clear the flag.
            interrupted? (Thread/interrupted)]
        (is (= [:interrupted true false] [ended interrupted? (fs/exists? (fs/path directory "reports"))]))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} each-need-declares-the-checks-its-fixture-reports-test
  (doseq [{:need/keys [id run checks]} needs/needs :when run]
    (is (= checks (map :check/id (run {:make-target no-target}))) id)))
