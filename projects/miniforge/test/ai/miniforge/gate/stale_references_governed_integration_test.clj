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
(ns ai.miniforge.gate.stale-references-governed-integration-test
  "The :stale-references gate as registered on a governed run's context:
   every read is of the capsule's checkout, a real git repository the fake
   executor runs in (`git-fixtures/capsule-ctx`), while the host worktree
   path does not exist."
  (:require [ai.miniforge.gate.git-fixtures :refer [capsule-ctx head-of persist-attempt! temp-git-repo]]
            [ai.miniforge.gate.registry :as registry]
            [ai.miniforge.gate.stale-references.check]
            [babashka.fs :as fs]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private producer
  "The producer whose public def the task removes."
  "src/producer.clj")

(def ^{:stratum 0} ^:private consumer
  "A file outside the change that still calls the removed def."
  "tasks/report.clj")

(defn- ^{:stratum 0} gate-check
  "The gate's registered check of ARTIFACT on CTX."
  [artifact ctx]
  ((:check (registry/get-gate :stale-references)) artifact ctx))

(defn- ^{:stratum 0} timing-out
  "CTX whose executor stops every command that contains STOP, a git
   subcommand, at its deadline, recording in SEEN each command it is
   given."
  [ctx seen stop]
  (update ctx :execution/execute-fn
          (fn [execute!]
            (fn [executor env-id cmd opts]
              (swap! seen conj cmd)
              (if (str/includes? cmd stop)
                {:ok? false :timed-out? true :error {:code :timeout :message "deadline"}}
                (execute! executor env-id cmd opts))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} checkout
  "A capsule checkout holding `producer` and `consumer` at HEAD."
  []
  (temp-git-repo {producer "(ns producer)\n(defn read-ledger [] 0)\n"
                  consumer "(ns report (:require [producer :as p]))\n(p/read-ledger)\n"}))

(deftest ^{:stratum 1} test-a-governed-producer-named-dash-is-read-as-a-file
  (testing "given a capsule checkout whose producer is a file named - that keeps its def → passed: the file is read, not standard input"
    (let [dir (temp-git-repo {"-" "(ns producer)\n(defn read-ledger [] 0)\n"
                              consumer "(ns report (:require [producer :as p]))\n(p/read-ledger)\n"})]
      (spit (str (fs/path dir "-")) "(ns producer)\n(defn read-ledger [] 0)\n(defn total [] 1)\n")
      (let [r (gate-check {:code/file-paths ["-"]} (capsule-ctx dir))]
        (is (true? (:passed? r)))
        (is (empty? (:errors r)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-a-governed-task-that-deletes-a-referenced-producer-is-denied
  (testing "given a capsule checkout where an attempt deleted a producer whose def a consumer calls, and an empty artifact → denied, naming the def and the consumer"
    (let [dir (checkout)]
      (fs/delete (fs/path dir producer))
      (let [result (gate-check {:code/files []} (capsule-ctx dir))]
        (is (false? (:passed? result)))
        (is (= [["read-ledger" [consumer]]] (mapv (juxt :token :files) (:errors result))))))))

(deftest ^{:stratum 2} test-a-governed-task-that-edits-a-producer-on-disk-is-denied
  (testing "given a capsule checkout where the task renamed a def on disk and the artifact names only the path → denied, naming the def and the consumer"
    (let [dir (checkout)]
      (spit (str (fs/path dir producer)) "(ns producer)\n(defn load-ledger [] 0)\n")
      (let [result (gate-check {:code/file-paths [producer]} (capsule-ctx dir))]
        (is (false? (:passed? result)))
        (is (= [["read-ledger" [consumer]]] (mapv (juxt :token :files) (:errors result))))))))

(deftest ^{:stratum 2} test-a-governed-checkout-below-its-repository-s-top-is-refused
  (testing "given a capsule checkout that is a directory below its repository's top → refused, naming the capsule's checkout"
    (let [dir (checkout)
          r   (gate-check {:code/file-paths [producer]} (capsule-ctx (str (fs/path dir "src"))))]
      (is (= [:checkout-below-top] (mapv :type (:errors r))))
      (is (str/includes? (-> r :errors first :message) "/workspace")))))

(deftest ^{:stratum 2} test-a-governed-read-that-times-out-denies
  (testing "given a capsule whose search for consumers is stopped at its deadline → denied as unfinished, never passed, and no read runs after it"
    (let [dir  (checkout)
          seen (atom [])]
      (fs/delete (fs/path dir producer))
      (let [r (gate-check {:code/files [{:path producer :action :delete}]} (timing-out (capsule-ctx dir) seen "grep"))]
        (is (false? (:passed? r)))
        (is (= [:stale-references-git-unfinished] (mapv :type (:errors r))))
        (is (string? (-> r :errors first :check/unfinished)))
        (is (str/includes? (last @seen) "grep"))
        (is (= 1 (count (filter #(str/includes? % "grep") @seen))))))))

(deftest ^{:stratum 2} test-a-governed-base-read-that-times-out-reads-no-current-file
  (testing "given a capsule whose first base read is stopped at its deadline, and an artifact naming only paths → denied as unfinished, and no command runs after it"
    (let [dir  (checkout)
          seen (atom [])
          r    (gate-check {:code/file-paths [producer consumer]} (timing-out (capsule-ctx dir) seen "ls-tree"))]
      (is (= [:stale-references-git-unfinished] (mapv :type (:errors r))))
      (is (str/includes? (last @seen) "ls-tree"))
      (is (= 1 (count (filter #(str/includes? % "ls-tree") @seen)))))))

(deftest ^{:stratum 2} test-a-governed-retry-is-measured-from-the-task-base
  (testing "given a capsule checkout whose committed attempt removed a def a consumer calls, an empty artifact and the task base → denied, naming the def and the consumer"
    (let [dir  (checkout)
          base (head-of dir)]
      (persist-attempt! dir {producer "(ns producer)\n(defn load-ledger [] 0)\n"})
      (let [r (gate-check {:code/files []} (assoc (capsule-ctx dir) :execution/task-base-refs [base]))]
        (is (false? (:passed? r)))
        (is (= [["read-ledger" [consumer]]] (mapv (juxt :token :files) (:errors r))))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.gate.stale-references-governed-integration-test))
