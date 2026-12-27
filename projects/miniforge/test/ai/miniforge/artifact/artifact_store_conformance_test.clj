;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.artifact.artifact-store-conformance-test
  "Integration: each bundled artifact store passes the artifact store
   fixture over a real directory. Each check opens a store of its own."
  (:require
   [ai.miniforge.artifact.interface :as sut]
   [babashka.fs :as fs]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} needs-another-identity
  "The check no store here can run, as this test has only one identity."
  :check/save-refused-to-others)

(defn- ^{:stratum 0} cut-off!
  "Put a file where `directory` was, so no store over it can write."
  [directory]
  (fs/delete-tree directory)
  (spit (str directory) ""))

(defn- ^{:stratum 0} not-passed
  "The checks a target from `make-target` did not pass, each with its
   outcome."
  [make-target]
  (into {} (comp (remove (comp #{:check/passed} :check/outcome)) (map (juxt :check/id :check/outcome)))
        (sut/run-store-conformance {:make-target make-target})))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} target
  "A target whose stores `create` opens over a new directory in `root`."
  [create root]
  (let [directory (fs/create-temp-dir {:dir root})]
    {:open #(create {:dir (str directory)}) :disconnect! (partial cut-off! directory)}))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} the-transit-store-passes-each-check-it-can-run-test
  (fs/with-temp-dir [root {}]
    (is (= {needs-another-identity :check/unrun} (not-passed (partial target sut/create-transit-store root))))))

(deftest ^{:stratum 2} the-datalevin-store-passes-each-check-it-can-run-test
  (testing "it maps its file into memory, so deleting that does not cut it off"
    (fs/with-temp-dir [root {}]
      (is (= {needs-another-identity :check/unrun :check/lost-change-is-not-confirmed :check/unrun}
             (not-passed #(dissoc (target sut/create-store root) :disconnect!)))))))
