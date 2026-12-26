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
(ns ai.miniforge.agent-environments.fixture-shop-repo-test
  "Integration test, real files and git: fixture-shop written as a git
   repository gives the same files, tree hash and commit SHA from every
   write, digests that match the bytes on disk and in the commit, and no
   write into a directory that holds files."
  (:require
   [ai.miniforge.agent-environments.fixture-shop :as fixture]
   [ai.miniforge.subprocess.interface :as subprocess]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.io File)
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)
   (java.security MessageDigest)
   (java.util HexFormat)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} base-tree-hash
  "Tree hash of the base. Changing a base file changes it and the commit."
  "sha256:0204a841caac9f5bbb3df37f0d9eca167f62adb52de41c1a3287dbd0bd51cde6")

(def ^{:stratum 0} base-commit
  "Commit SHA of the base under the fixture's identity and date."
  "1f080b003cce9ceb9187e851208c42f475d8347b")

(def ^{:stratum 0} smoke-clock
  "Control the clock and the HTTP client independently of the host tools."
  "now=0
available_at=$1
expired=$3
PATH=/dev/null
date() {
  [ ! -f \"$expired\" ] || now=10
  printf '%s\\n' \"$now\"
}
sleep() {
  [ ! -f \"$expired\" ] || printf '%s\\n' 'slept after deadline' >&2
  now=$((now + $1))
}
answer() { printf '%s\\n' '\"Avery Example\"'; }
case \"$2\" in
  startup)
    curl() {
      printf 'budget %s\\n' \"$3\" >&2
      [ \"$now\" -ge \"$available_at\" ] || return 7
      answer
    }
    ;;
  slow-curl)
    curl() { printf 'budget %s\\n' \"$3\" >&2; : > \"$expired\"; return 28; }
    ;;
  late-wget)
    timeout() { printf 'timeout %s\\n' \"$1\" >&2; shift; \"$@\"; }
    wget() { : > \"$expired\"; answer; }
    ;;
esac
")

(defn- ^{:stratum 0} temp-dir []
  (str (Files/createTempDirectory "fixture-shop" (make-array FileAttribute 0))))

(defn- ^{:stratum 0} delete-tree! [dir]
  (run! io/delete-file (reverse (file-seq (io/file dir)))))

(defn- ^{:stratum 0} file-digest
  "`sha256:<hex>` of the bytes on disk, computed apart from the helper."
  [^File file]
  (let [digest (.digest (MessageDigest/getInstance "SHA-256") (Files/readAllBytes (.toPath file)))]
    (str fixture/digest-prefix (.formatHex (HexFormat/of) digest))))

(defn- ^{:stratum 0} on-disk-paths
  "Paths of the regular files under `repo`, outside .git."
  [repo]
  (let [root (.toPath (io/file repo))]
    (into (sorted-set)
          (comp (filter #(.isFile ^File %))
                (map #(str/join "/" (.relativize root (.toPath ^File %))))
                (remove #(str/starts-with? % ".git/")))
          (file-seq (io/file repo)))))

(defn- ^{:stratum 0} committed-paths
  "Paths in `repo`'s HEAD commit. git gets only PATH, so a GIT_DIR or
   GIT_INDEX_FILE set by a surrounding hook cannot point it elsewhere."
  [repo]
  (let [argv ["env" "-i" (str "PATH=" (System/getenv "PATH")) "git" "ls-tree" "-r" "--name-only" "HEAD"]
        run (subprocess/run-bounded argv {:dir repo :timeout-ms fixture/git-timeout-ms})]
    (into (sorted-set) (str/split-lines (:out run)))))

(deftest ^{:stratum 0} test-the-tree-hash-does-not-depend-on-map-order
  (let [sorted (fixture/digests (fixture/files))
        unordered (into {} (shuffle (seq sorted)))]
    (is (= (fixture/tree-hash sorted) (fixture/tree-hash unordered)))
    (is (= (fixture/tree-hash sorted) (fixture/tree-hash (into {} (reverse (seq sorted))))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} written
  "Write `variant` (nil: the base) into a fresh directory, then delete it:
   `[result on-disk-paths committed-paths on-disk-digests]`."
  [variant]
  (let [dir (temp-dir)
        result (fixture/write-repo! dir variant)
        paths (on-disk-paths dir)]
    (try
      [result paths (committed-paths dir) (into (sorted-map) (map (juxt identity #(file-digest (io/file dir %)))) paths)]
      (finally (delete-tree! dir)))))

(deftest ^{:stratum 1} test-a-directory-that-holds-files-is-refused
  (let [dir (temp-dir)]
    (spit (io/file dir "notes.txt") "kept")
    (is (= :conflict (:anomaly/type (fixture/write-repo! dir))))
    (is (= ["notes.txt"] (vec (.list (io/file dir)))))
    (delete-tree! dir)))

(defn- ^{:stratum 1} run-smoke
  [available-at request]
  (let [dir (temp-dir)
        script (str smoke-clock (get (fixture/files) "hooks/smoke.sh"))]
    (try
      (subprocess/run-bounded ["sh" "-c" script "fixture-shop-smoke" (str available-at)
                               (name request) (str (io/file dir "expired"))]
                              {:timeout-ms fixture/git-timeout-ms})
      (finally (delete-tree! dir)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-smoke-retries-within-the-remaining-budget
  (testing "given a frontend that comes up after two seconds → smoke passes"
    (let [{:keys [exit out err]} (run-smoke 2 :startup)]
      (is (= 0 exit))
      (is (= "fixture-shop smoke: ok" (str/trim out)))
      (is (= ["budget 10" "budget 9" "budget 8"] (str/split-lines err)))))
  (testing "given a frontend unavailable until the budget expires → smoke fails"
    (let [{:keys [exit err]} (run-smoke 10 :startup)]
      (is (= 1 exit))
      (is (= (conj (mapv #(str "budget " %) (range 10 0 -1))
                   "fixture-shop smoke: frontend request did not succeed within 10s")
             (str/split-lines err))))))

(deftest ^{:stratum 2} test-a-request-can-exhaust-the-smoke-budget
  (testing "given curl spends the entire budget → smoke fails without sleeping"
    (let [{:keys [exit err]} (run-smoke 0 :slow-curl)]
      (is (= 1 exit))
      (is (= ["budget 10" "fixture-shop smoke: frontend request did not succeed within 10s"]
             (str/split-lines err)))))
  (testing "given wget returns at the deadline → its request was bounded and its response is rejected"
    (let [{:keys [exit out err]} (run-smoke 0 :late-wget)]
      (is (= 1 exit))
      (is (str/blank? out))
      (is (= ["timeout 10" "fixture-shop smoke: frontend request did not succeed within 10s"]
             (str/split-lines err))))))

(deftest ^{:stratum 2} test-every-write-gives-the-same-tree-and-commit
  (let [[result] (written nil)
        [again] (written nil)]
    (testing "given two writes of the base → the same digests, tree hash and SHAs"
      (is (= result again)))
    (testing "given the base → the pinned tree hash and commit"
      (is (= base-tree-hash (:fixture/tree-hash result)))
      (is (= base-commit (:fixture/commit result))))
    (testing "given each variant written twice → one commit, distinct from the base and the other variants"
      (let [commits (mapv (fn [variant]
                            (let [[one] (written variant) [two] (written variant)]
                              (is (= (:fixture/commit one) (:fixture/commit two)) (name variant))
                              (:fixture/commit one)))
                          (keys (:fixture/variants (fixture/descriptor))))]
        (is (apply distinct? base-commit commits))))))

(deftest ^{:stratum 2} test-digests-match-the-files-on-disk-and-in-the-commit
  (doseq [variant (cons nil (keys (:fixture/variants (fixture/descriptor))))
          :let [[result paths committed on-disk] (written variant)]]
    (testing (str "given " (if variant (name variant) "the base") " → every file listed with its sha256")
      (is (= (set (keys (:fixture/files result))) paths committed))
      (is (= (:fixture/files result) on-disk))
      (is (= (:fixture/tree-hash result) (fixture/tree-hash on-disk))))))
