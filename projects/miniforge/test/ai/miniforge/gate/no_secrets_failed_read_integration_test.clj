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
(ns ai.miniforge.gate.no-secrets-failed-read-integration-test
  "The secrets check over a real repository, with each of its git reads
   failed in turn through the executor: the gate as registered denies as
   unfinished, and `gate/outgoing-secrets`, which runs the check directly
   before a commit or push, finds the worktree uninspectable. Neither
   passes. A failed removal of the scratch index changes neither. A
   failed diff of the artifact's own version against its base denies the
   gate as unfinished. A version whose base read or diff gave no answer
   was measured against nothing: the gate shows none of its findings,
   which may be text the base holds, and keeps those of every other
   version, a new file's included."
  (:require [ai.miniforge.gate.git-fixtures :refer [capsule-ctx ended git-failed head-of temp-git-repo]]
            [ai.miniforge.gate.git-change-watch :as watch]
            [ai.miniforge.gate.interface :as gate]
            [ai.miniforge.gate.no-secrets :as no-secrets]
            [ai.miniforge.subprocess.interface :as subprocess]
            [babashka.fs :as fs]
            [clojure.java.shell :as shell]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} reads
  "Text that each read's command line holds: the base search, the
   snapshot's git dir, index path, index copy, add and tree, the commit
   listing, the change listings, the blob read and the blob diff."
  ["'--verify'" "'--absolute-git-dir'" "'--git-path'" "'cp'" "'add'" "'write-tree'" "'rev-list'" "'diff-tree'"
   "'cat-file'" "'-U0'"])

(defn- ^{:stratum 0} failing
  "CTX with its executor answering exit 128 to a command holding TEXT."
  [ctx text]
  (update ctx :execution/execute-fn
          (fn [real]
            (fn [executor env-id cmd opts]
              (if (str/includes? cmd text)
                {:ok? true :data {:exit-code 128 :stdout ""}}
                (real executor env-id cmd opts))))))

(defn- ^{:stratum 0} diff-answered-by
  "REAL, `subprocess/run-bounded`, with the artifact version's diff
   (`git diff --no-index`) answered by ENDING instead of run."
  [real ending]
  (fn [argv opts]
    (if (some #{"--no-index"} argv)
      ending
      (real argv opts))))

(defn- ^{:stratum 0} secret
  "A secret-shaped line holding VALUE."
  [value]
  (str "api_key = '" value "'\n"))

(defn- ^{:stratum 0} answered
  "[CTX run-bounded]: each call whose command line holds every one of
   TEXTS answered by ENDING (`ended`'s or `exited`'s result) instead of
   run, in the capsule through CTX's executor, as an exit or a timeout
   mark, and on the host through REAL, `subprocess/run-bounded`."
  [ctx real ending texts]
  (let [hit? (fn [line] (every? #(str/includes? line %) texts))]
    [(cond-> ctx
       (:execution/execute-fn ctx)
       (update :execution/execute-fn
               (fn [exec]
                 (fn [executor env-id cmd opts]
                   (cond
                     (not (hit? cmd))                  (exec executor env-id cmd opts)
                     (= :timed-out (:outcome ending)) {:ok? true :timed-out? true :data {:exit-code 124 :stdout ""}}
                     :else                             {:ok? true :data {:exit-code (:exit ending) :stdout ""}})))))
     (fn [argv opts]
       (if (hit? (str/join " " argv)) ending (real argv opts)))]))

(defn- ^{:stratum 0} types
  "[the registered gate's error types, outgoing-secrets' error types] on CTX."
  [ctx]
  [(mapv :type (:errors (gate/check-gate :no-secrets {} ctx)))
   (mapv :type (:errors (gate/outgoing-secrets ctx)))])

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-each-failed-read-denies-on-both-paths
  (let [dir  (temp-git-repo {"a.py" "x = 1\n"})
        base (head-of dir)]
    (try
      (spit (str dir "/a.py") "x = 2\n")
      (shell/sh "git" "-C" dir "commit" "-qam" "change")
      (spit (str dir "/a.py") "x = 3\n")
      (let [ctx (assoc (capsule-ctx dir) :execution/task-base-refs [base])]
        (testing "given every read done, or the scratch index's removal exiting 128 → both pass"
          (is (= [[] []] (types ctx)))
          (is (= [[] []] (types (failing ctx "'rm'")))))
        (doseq [text reads]
          (testing (str "given the read holding " text " exiting 128 → the gate denies as unfinished, outgoing-secrets as uninspectable")
            (is (= [[:no-secrets-git-unfinished] [:worktree-uninspectable]] (types (failing ctx text))) text))))
      (finally (fs/delete-tree dir)))))

(deftest ^{:stratum 1} test-a-version-measured-against-no-base-shows-no-finding
  (let [base-a   (str (secret "abcdefgh12") "x = 1\n")
        dir      (temp-git-repo {"a.py" base-a})
        base     (head-of dir)
        artifact {:code/files [{:path "a.py" :content (str base-a "x = 2\n")}]}
        verdict  (fn [[ctx run-bounded]]
                   (with-redefs [subprocess/run-bounded run-bounded]
                     (mapv (juxt :type :locations) (:errors (gate/check-gate :no-secrets artifact ctx)))))]
    (try
      (doseq [ctx [{:execution/worktree-path dir} (capsule-ctx dir)]]
        (let [ctx (assoc ctx :execution/task-base-refs [base])]
          (testing "given a version that keeps its base's secret-shaped line and adds a plain one → passes"
            (is (= [] (verdict [ctx subprocess/run-bounded]))))
          (testing "given the base search, its base listing, its blob read or its diff exiting 128 or timing out → the unfinished error alone; the check itself, watched, denies with the finding marked, and the watch holds the ending"
            (doseq [text ["--verify" "ls-tree" "cat-file" "--no-index"]
                    ending [git-failed (ended :timed-out)]
                    :let [[ctx run-bounded] (answered ctx subprocess/run-bounded ending [text])
                          [result endings] (with-redefs [subprocess/run-bounded run-bounded]
                                             (watch/watched ctx #(no-secrets/check-no-secrets artifact %)))]]
              (is (= [[:no-secrets-git-unfinished nil]] (verdict [ctx run-bounded])) (pr-str [text ending]))
              (is (= [[:secrets-detected [{:file "a.py" :line 1}] true]]
                     (mapv (juxt :type :locations :check/from-failed-read) (:errors result)))
                  (pr-str [text ending]))
              (is (seq endings) (pr-str [text ending]))))))
      (finally (fs/delete-tree dir)))))

(deftest ^{:stratum 1} test-only-a-version-measured-against-no-base-loses-its-findings
  (let [base-a  (str (secret "abcdefgh12") "x = 1\n")
        dir     (temp-git-repo {"a.py" base-a "b.py" "y = 1\n"})
        base    (head-of dir)
        a       {:path "a.py" :content (str base-a "x = 2\n")}
        verdict (fn [[ctx run-bounded] files]
                  (with-redefs [subprocess/run-bounded run-bounded]
                    (mapv (juxt :type :locations) (:errors (gate/check-gate :no-secrets {:code/files files} ctx)))))]
    (try
      (doseq [ctx [{:execution/worktree-path dir} (capsule-ctx dir)]]
        (let [ctx      (assoc ctx :execution/task-base-refs [base])
              a-failed (fn [ending] (answered ctx subprocess/run-bounded ending ["ls-tree" "a.py"]))]
          (testing "given a.py's base listing exiting 128 or timing out, and b.py's reads done with a secret added → the unfinished error and b.py's finding"
            (doseq [ending [git-failed (ended :timed-out)]]
              (is (= [[:no-secrets-git-unfinished nil] [:secrets-detected [{:file "b.py" :line 2}]]]
                     (verdict (a-failed ending) [a {:path "b.py" :content (str "y = 1\n" (secret "qrstuvwx34"))}]))
                  (pr-str ending))))
          (testing "given a new file holding a secret → its finding, beside a.py's failed listing too"
            (let [c {:path "c.py" :content (secret "qrstuvwx34")}]
              (is (= [[:secrets-detected [{:file "c.py" :line 1}]]] (verdict [ctx subprocess/run-bounded] [a c])))
              (doseq [ending [git-failed (ended :timed-out)]]
                (is (= [[:no-secrets-git-unfinished nil] [:secrets-detected [{:file "c.py" :line 1}]]]
                       (verdict (a-failed ending) [a c]))
                    (pr-str ending)))))
          (testing "given a secret in the worktree, and the commit listing exiting 128 → outgoing-secrets finds it, unmarked, as before"
            (spit (str dir "/d.py") (secret "qrstuvwx34"))
            (doseq [[ctx run-bounded] [[ctx subprocess/run-bounded] (answered ctx subprocess/run-bounded git-failed ["rev-list"])]]
              (with-redefs [subprocess/run-bounded run-bounded]
                (is (= [[:secrets-detected [{:file "d.py" :line 1}] nil]]
                       (mapv (juxt :type :locations :check/from-failed-read) (:errors (gate/outgoing-secrets ctx)))))))
            (fs/delete (str dir "/d.py")))))
      (finally (fs/delete-tree dir)))))

(deftest ^{:stratum 1} test-a-failed-artifact-diff-denies-as-unfinished
  (let [dir      (temp-git-repo {"a.py" "x = 1\n"})
        base     (head-of dir)
        artifact {:code/files [{:path "a.py" :content "x = 4\n"}]}
        real     subprocess/run-bounded
        verdict  (fn [ctx run-bounded]
                   (with-redefs [subprocess/run-bounded run-bounded]
                     (mapv :type (:errors (gate/check-gate :no-secrets artifact ctx)))))]
    (try
      (doseq [ctx [{:execution/worktree-path dir} (capsule-ctx dir)]]
        (let [ctx (assoc ctx :execution/task-base-refs [base])]
          (testing "given the artifact's version diffed against its base → passes"
            (is (= [] (verdict ctx real))))
          (testing "given that diff exiting 128 or timing out → denied as unfinished"
            (doseq [ending [git-failed (ended :timed-out)]]
              (is (= [:no-secrets-git-unfinished] (verdict ctx (diff-answered-by real ending))) (pr-str ending))))))
      (finally (fs/delete-tree dir)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
