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
(ns ai.miniforge.qualification.build-writer-test
  "Build identity never reports an unreadable build as clean; the writer
   round-trips a report as EDN and JSON."
  (:require [clojure.test :refer [deftest is testing]]
            [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.file-durability.interface :as durability]
            [ai.miniforge.qualification.build :as build]
            [ai.miniforge.qualification.writer :as writer]
            [cheshire.core :as json]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.java.shell :as shell])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

;------------------------------------------------------------------------------ Layer 0

;; Fixtures
(defn- ^{:stratum 0} temp-dir []
  (str (Files/createTempDirectory "qualification-test" (make-array FileAttribute 0))))

(defn- ^{:stratum 0} read-only-on-call
  "A `sync-ancestry!` stand-in that makes `dir` read-only on its `n`th
   call, so deletes in `dir` after that call fail."
  [dir n]
  (let [calls (atom 0)]
    (fn [d]
      (when (= n (swap! calls inc)) (.setWritable (io/file dir) false))
      d)))

(def ^{:stratum 0} ^:private report
  {:report/gate-id    :fixture/gate
   :report/started-at "2026-11-08T12:00:00Z"
   :report/build      {:build/git-sha (apply str (repeat 40 "a"))
                       :build/clean?  true}
   :report/verdict    :verdict/pass})

(deftest ^{:stratum 0} test-workspace-commit-is-a-full-sha
  (testing "given the workspace root → a 40-character commit, or, outside a checkout, none and not clean"
    (if-let [sha (build/git-sha ".")]
      (is (re-matches #"[0-9a-f]{40}" sha))
      (is (false? (build/clean? "."))))))

(def ^{:stratum 0} ^:private repository-env-vars
  "Variables that bind git to another repository; with any set, `git init`
   in a temp directory could act on that repository instead."
  ["GIT_DIR" "GIT_WORK_TREE" "GIT_INDEX_FILE" "GIT_COMMON_DIR" "GIT_OBJECT_DIRECTORY"])

;------------------------------------------------------------------------------ Layer 1

;; Tests
(deftest ^{:stratum 1} test-directory-outside-a-repository
  (testing "given a directory git cannot read → no commit, and not clean"
    (let [dir (temp-dir)]
      (is (nil? (build/git-sha dir)))
      (is (false? (build/clean? dir))))))

(deftest ^{:stratum 1} test-repository-without-commit-is-not-clean
  (testing "given an initialized repository with no commit → no commit, and not clean"
    (when (not-any? #(System/getenv %) repository-env-vars)
      (let [dir (temp-dir)]
        (shell/sh "git" "init" "-q" :dir dir)
        (is (= {:build/git-sha nil :build/clean? false}
               (select-keys (build/build-identity dir) [:build/git-sha :build/clean?])))))))

(deftest ^{:stratum 1} test-change-hidden-from-status-is-not-clean
  (testing "given a committed submodule → clean; a file in it marked assume-unchanged, then changed → status empty, not clean"
    (when (not-any? #(System/getenv %) repository-env-vars)
      (let [sub (temp-dir) top (temp-dir)
            git (fn [dir & args] (apply shell/sh "git" "-c" "user.name=t" "-c" "user.email=t@t.invalid" "-c" "commit.gpgsign=false"
                                        "-c" "protocol.file.allow=always" (concat args [:dir dir])))]
        (git sub "init" "-q")
        (spit (io/file sub "f") "a")
        (git sub "add" "f")
        (git sub "commit" "-q" "-m" "c")
        (git top "init" "-q")
        (git top "submodule" "add" "-q" sub "sub")
        (git top "commit" "-q" "-m" "c")
        (is (true? (build/clean? top)))
        (git (str (io/file top "sub")) "update-index" "--assume-unchanged" "f")
        (spit (io/file top "sub" "f") "b")
        (is (= "" (:out (git top "status" "--porcelain" "--ignore-submodules=none"))))
        (is (false? (build/clean? top)))))))

(deftest ^{:stratum 1} test-deps-hash-follows-dependency-files
  (testing "given the same files → the same hash; a changed deps.edn → a different hash"
    (let [a (temp-dir) b (temp-dir)]
      (spit (io/file a "deps.edn") "{:deps {}}")
      (spit (io/file b "deps.edn") "{:deps {}}")
      (is (= (build/deps-hash a) (build/deps-hash b)))
      (spit (io/file b "deps.edn") "{:deps {x/y {:mvn/version \"1\"}}}")
      (is (not= (build/deps-hash a) (build/deps-hash b))))))

(deftest ^{:stratum 1} test-report-paths-name-gate-and-run
  (testing "given a report → one directory per gate, a file pair per run"
    (let [{:keys [edn json]} (writer/report-paths "out" report)]
      (is (= "out/fixture.gate/2026-11-08T12-00-00Z-aaaaaaaaaaaa.edn" edn))
      (is (= "out/fixture.gate/2026-11-08T12-00-00Z-aaaaaaaaaaaa.json" json))))
  (testing "given a commit shorter than 12 characters → the whole commit, no exception"
    (is (re-find #"-abc\.edn$"
                 (:edn (writer/report-paths "out" (assoc-in report [:report/build :build/git-sha] "abc"))))))
  (testing "given no commit → the stem says so"
    (is (re-find #"no-commit\.edn$"
                 (:edn (writer/report-paths "out" (assoc-in report [:report/build :build/git-sha] nil)))))))

(deftest ^{:stratum 1} test-report-paths-stay-in-the-output-directory
  (testing "given a gate id of .. parts and a commit holding path separators and .. → both files beneath the output directory"
    (let [dir    (temp-dir)
          hostile (-> report
                      (assoc :report/gate-id (keyword ".." ".."))
                      (assoc-in [:report/build :build/git-sha] "../../x"))
          base   (.getCanonicalPath (io/file dir))
          {:keys [edn json]} (writer/write-report! dir hostile)]
      (is (.startsWith (.getCanonicalPath (io/file edn)) (str base "/")))
      (is (.startsWith (.getCanonicalPath (io/file json)) (str base "/"))))))

(deftest ^{:stratum 1} test-writer-refuses-escapes-and-merged-keys
  (testing "given a symlinked gate directory, two keys one JSON property (also inside a Java map), or EDN that would not read back → an anomaly; an existing JSON or EDN file → java.nio throws; no new or temp file"
    (let [dir     (temp-dir)
          outside (temp-dir)]
      (Files/createSymbolicLink (.toPath (io/file dir "fixture.gate")) (.toPath (io/file outside))
                                (make-array FileAttribute 0))
      (is (anomaly/anomaly? (writer/write-report! dir report)))
      (is (empty? (.list (io/file outside)))))
    (let [dir (temp-dir)]
      (is (anomaly/anomaly? (writer/write-report! dir (assoc report :report/extra {:sink/calls 0 "sink/calls" 1}))))
      (is (empty? (.list (io/file dir)))))
    (doseq [unreadable [(assoc report :report/gate-title "\uD800") (assoc report :report/extra (keyword "a b"))
                        (assoc report :report/extra [(java.util.HashMap. {:a/b 1 "a/b" 2})])]]
      (let [dir (temp-dir)]
        (is (anomaly/anomaly? (writer/write-report! dir unreadable)))
        (is (empty? (.list (io/file dir))))))
    (doseq [existing [:json :edn]]
      (let [dir (temp-dir) paths (writer/report-paths dir report) other (if (= :json existing) :edn :json)]
        (io/make-parents (existing paths)) (spit (existing paths) "old")
        (is (thrown? Exception (writer/write-report! dir report)))
        (is (= "old" (slurp (existing paths))))
        (is (= [(.getName (io/file (existing paths)))] (vec (.list (.getParentFile (io/file (other paths)))))))))))

(deftest ^{:stratum 1} test-failed-write-leaves-no-temp-file
  (testing "given a temp write failing after creation (nil text) → throws, no file; publishing onto an existing file → throws, file kept"
    (let [dir (temp-dir) target (str (io/file dir "r.edn"))]
      (is (thrown? Exception (#'writer/write-temp! dir nil)))
      (is (empty? (.list (io/file dir))))
      (spit target "old")
      (is (thrown? Exception (#'writer/link! (#'writer/write-temp! dir "new") target dir (volatile! []))))
      (is (= "old" (slurp target))))))

(deftest ^{:stratum 1} test-failed-directory-sync-leaves-no-report
  (testing "given a sync failing after the JSON or EDN link → its anomaly, no report file; the rollback's sync failing too → only the JSON stays"
    (doseq [[failing left] [[#{1} #{}] [#{2} #{}] [#{2 3} #{:json}]]]
      (let [dir (temp-dir) calls (atom 0) paths (writer/report-paths dir report)]
        (with-redefs [durability/sync-ancestry! (fn [d] (if (failing (swap! calls inc)) (anomaly/anomaly :fault "sync failed" {}) d))]
          (is (= "sync failed" (:anomaly/message (writer/write-report! dir report)))))
        (is (= (set (map #(.getName (io/file (paths %))) left))
               (set (.list (.getParentFile (io/file (:edn paths)))))))))))

(deftest ^{:stratum 1} test-throwing-rollback-still-removes-temp-files
  (testing "given a failed sync whose rollback throws → the exception, and no temp file left"
    (let [dir (temp-dir) gate-dir (.getParentFile (io/file (:edn (writer/report-paths dir report))))]
      (with-redefs [durability/sync-ancestry! (fn [_] (anomaly/anomaly :fault "sync failed" {}))
                    writer/unlink!            (fn [_ _] (throw (ex-info "rollback failed" {})))]
        (is (thrown? Exception (writer/write-report! dir report))))
      (is (not-any? #(.endsWith ^String % ".tmp") (.list gate-dir))))))

(deftest ^{:stratum 1} test-undeletable-temp-file-does-not-fail-a-publish
  (testing "given temp files that cannot be removed once both reports are linked → the paths, both reports in place, the temp files left"
    (let [dir      (temp-dir)
          paths    (writer/report-paths dir report)
          gate-dir (.getParentFile (io/file (:edn paths)))]
      (try
        (with-redefs [durability/sync-ancestry! (read-only-on-call gate-dir 2)]
          (is (= paths (writer/write-report! dir report))))
        (is (= report (edn/read-string (slurp (:edn paths)))))
        (is (.exists (io/file (:json paths))))
        (when-not (= "root" (System/getProperty "user.name"))
          (is (= 2 (count (filter #(.endsWith ^String % ".tmp") (.list gate-dir))))))
        (finally (.setWritable gate-dir true))))))

(deftest ^{:stratum 1} test-written-report-round-trips
  (testing "given a report → the EDN reads back equal, the JSON keeps namespaced names, no temp file stays"
    (let [{:keys [edn json]} (writer/write-report! (temp-dir) report)]
      (is (= #{(.getName (io/file edn)) (.getName (io/file json))} (set (.list (.getParentFile (io/file edn))))))
      (is (= report (edn/read-string (slurp edn))))
      (is (= "fixture/gate" (get (json/parse-string (slurp json)) "report/gate-id")))
      (is (= "verdict/pass" (get (json/parse-string (slurp json)) "report/verdict"))))))
