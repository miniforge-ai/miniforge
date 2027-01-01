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
   [ai.miniforge.hosting-target.target :as target]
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
                        "no.such.namespace/adapter could not be loaded: java.io.FileNotFoundException"]
                       [(runs/target {:key-custody [`owner/strict {:owner/fiel "key"}]})
                        "owner/strict are not valid: {:owner/fiel [\"disallowed key\"]}"]]]
    (let [{:keys [exit report err]} (runs/run-text text)]
      (is (= [2 nil] [exit report]) text)
      (is (str/includes? err told))))
  (is (= 2 (binding [*err* (java.io.StringWriter.)] (sut/qualify! ["bb" "qualify" "no/such/file.edn"])))))

(defn- ^{:stratum 0} settings-of
  "The settings that `adapter` gets from a target file that gives none."
  [adapter]
  (fs/with-temp-dir [directory {}]
    (let [file (str (fs/path directory "target.edn"))]
      (spit file (runs/target {:key-custody [adapter nil]}))
      (get-in (target/read-target file) [:target/adapters :key-custody :adapter/settings]))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} an-adapter-gets-the-settings-that-were-checked-test
  (testing "given a target file without settings → an adapter with a schema gets the empty map that passed it, and one without gets nil"
    (is (= [{} nil] (map settings-of [`owner/strict `owner/key-custody])))))

(deftest ^{:stratum 1} each-need-declares-the-checks-its-fixture-reports-test
  (doseq [{:need/keys [id run checks]} needs/needs :when run]
    (is (= checks (map :check/id (run {:make-target no-target}))) id)))
