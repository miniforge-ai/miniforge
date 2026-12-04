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
(ns ai.miniforge.agent-environment.journal-process-test
  "The journal ledger across processes: a second JVM (`journal-peer`)
   writes the same journal as this one, or is killed while writing it."
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-environment.interface.ledger :as store]
   [ai.miniforge.agent-environment.journal-peer :as peer]
   [ai.miniforge.agent-environment.ledger.chain-files :as chain-files]
   [ai.miniforge.anomaly.interface :as anomaly]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.io File]
   [java.net URL URLClassLoader]
   [java.nio.file Files]
   [java.nio.file.attribute FileAttribute]
   [java.util List]
   [java.util.concurrent TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} changes
  "Changes each process makes to the one key in the race."
  200)

(def ^{:stratum 0} records-before-kill
  "Records the writer must have published before it is killed."
  20)

(def ^{:stratum 0} peer-timeout-ms
  "Bound on a peer JVM's start-up and its work."
  120000)

(defn- ^{:stratum 0} temp-dir
  ^File []
  (.toFile (Files/createTempDirectory "journal-process" (into-array FileAttribute []))))

(defn- ^{:stratum 0} url-path [^URL url] (.getPath (io/file (.toURI url))))

(defn- ^{:stratum 0} loader-urls
  "The URLs of each URL class loader from the context loader up: the
   project classpath when a test runner loads it in a loader of its own."
  []
  (loop [loader (.getContextClassLoader (Thread/currentThread))
         urls []]
    (if loader
      (recur (.getParent loader) (into urls (when (instance? URLClassLoader loader) (.getURLs ^URLClassLoader loader))))
      urls)))

(defn- ^{:stratum 0} appeared?
  "True once `file` exists, false after `timeout-ms`."
  [^File file timeout-ms]
  (let [deadline (+ (System/currentTimeMillis) timeout-ms)]
    (loop []
      (cond
        (.exists file) true
        (< deadline (System/currentTimeMillis)) false
        :else (do (Thread/sleep ^long peer/poll-ms) (recur))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} signal-files
  "Fresh `[ready go err]` files for one peer, outside any journal."
  []
  (mapv (partial io/file (temp-dir)) ["ready" "go" "err"]))

(defn- ^{:stratum 1} peer!
  "Start a peer JVM on this test's classpath, writing the journal under
   `dir` `n` times; its errors go to `err`."
  [dir ready go ^File err n]
  (let [paths (concat (map url-path (loader-urls)) (str/split (System/getProperty "java.class.path") (re-pattern File/pathSeparator)))
        java (str (io/file (System/getProperty "java.home") "bin" "java"))
        command [java "-cp" (str/join File/pathSeparator (distinct paths))
                 "clojure.main" "-m" "ai.miniforge.agent-environment.journal-peer"
                 (str dir) (str ready) (str go) (str n)]]
    (-> (ProcessBuilder. ^List command) (.redirectError err) (.start))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-two-processes-writing-one-journal-lose-no-write
  (let [dir (temp-dir)
        [ready go err] (signal-files)
        process (peer! dir ready go err changes)]
    (try
      (is (appeared? ready peer-timeout-ms) (slurp err))
      (spit go "")
      (let [ours (count (remove anomaly/anomaly? (peer/changes! (env/journal-ledger dir) :test changes)))
            exited? (.waitFor process peer-timeout-ms TimeUnit/MILLISECONDS)
            theirs (some-> (slurp (.getInputStream process)) str/split-lines last parse-long)
            records (env/ledger-history dir peer/k)
            landed (+ ours (or theirs 0))]
        (is (and exited? (some? theirs)) (slurp err))
        (is (= landed (get-in (peek records) [:ledger/entry :count])))
        (is (= (range 1 (inc landed)) (map :ledger/revision records)))
        (testing "given both processes started together → their writes interleave"
          (is (< 2 (count (partition-by (comp :last-writer :ledger/entry) records))))))
      (finally (.destroyForcibly process)))))

(deftest ^{:stratum 2} test-a-writer-killed-mid-run-leaves-a-chain-that-reads-and-extends
  (let [dir (temp-dir)
        [ready go err] (signal-files)
        process (peer! dir ready go err 0)]
    (try
      (is (appeared? ready peer-timeout-ms) (slurp err))
      (spit go "")
      (is (appeared? (chain-files/chain-file dir peer/k records-before-kill) peer-timeout-ms) (slurp err))
      (.destroyForcibly process)
      (is (.waitFor process peer-timeout-ms TimeUnit/MILLISECONDS))
      (let [records (env/ledger-history dir peer/k)
            n (count records)]
        (is (<= records-before-kill n))
        (is (= (range 1 (inc n)) (map :ledger/revision records)))
        (testing "given the killed writer's lock → released, and the next write appends"
          (is (= {:ledger/revision (inc n)} (store/write-entry! (env/journal-ledger dir) peer/k n {:count -1})))))
      (finally (.destroyForcibly process)))))
