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
(ns ai.miniforge.gate.git-unfinished-gates-test
  "The :lint, :stale-references and :format gates as registered, with
   `subprocess/run-bounded` or the executor stubbed: a git read that ends
   without exiting denies with an error marked :check/unfinished, and so
   do a git that exits outside the exits the gate reads as answers, a
   bare exit 1 included, and an executor's error with no exit code. Each
   gate that reads a checkout, :syntax and :no-secrets too, reads its
   prefix in the repository first."
  (:require [ai.miniforge.gate.format]
            [ai.miniforge.gate.git-fixtures :refer [at-top ended exited git-failed host-ctx]]
            [ai.miniforge.gate.lint]
            [ai.miniforge.gate.messages :as messages]
            [ai.miniforge.gate.policy]
            [ai.miniforge.gate.registry :as registry]
            [ai.miniforge.gate.stale-references.check]
            [ai.miniforge.gate.syntax]
            [ai.miniforge.subprocess.interface :as subprocess]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} answering
  "A stand-in for `subprocess/run-bounded` under which a command whose argv
   holds ARG is stopped at its deadline, and every other one exits 0
   printing OUT, except that the checkout is its repository's top."
  [arg out]
  (at-top (fn [argv _opts]
            (if (some #{arg} argv)
              (ended :timed-out)
              (exited 0 out)))))

(defn- ^{:stratum 0} stale-probing
  "A stand-in for `subprocess/run-bounded` under which the stale-references
   gate's own read of its worktree's prefix, by `git -C`, gives RESULT, and
   every other command exits 0 printing nothing, the checkout at its
   repository's top."
  [result]
  (let [others (at-top (constantly (exited 0 "")))]
    (fn [argv opts]
      (if (every? (set argv) ["-C" "--show-prefix"]) result (others argv opts)))))

(defn- ^{:stratum 0} declaring
  "A stand-in for `subprocess/run-bounded` under which a command whose argv
   holds ARG is stopped at its deadline, the base tree lists a config
   declaring one formatter, as a blob under its own name when the listing
   is NUL-delimited, the checkout is its repository's top, and every other
   command exits 0 printing a commit."
  [arg]
  (at-top (fn [argv _opts]
            (cond
              (some #{arg} argv)        (ended :timed-out)
              (every? (set argv) ["ls-tree" "-z"]) (exited 0 "100644 blob 0123abcd\t.miniforge/config.edn\u0000")
              (some #{"ls-tree"} argv)  (exited 0 ".miniforge/config.edn\n")
              (some #{"cat-file"} argv) (exited 0 (pr-str {:format/formatters [{:id :fmt :command ["fmt"] :extensions ["clj"]}]}))
              :else                     (exited 0 "0123abcd\n")))))

(defn- ^{:stratum 0} unfinished-errors
  "[type marked?] for each error of RESULT when it denies, where marked?
   says the error carries :check/unfinished."
  [result]
  (when (false? (:passed? result))
    (mapv (juxt :type (comp string? :check/unfinished)) (:errors result))))

(defn- ^{:stratum 0} gate-check
  "GATE's registered check of ARTIFACT on `host-ctx`, or on CTX."
  ([gate artifact] (gate-check gate artifact host-ctx))
  ([gate artifact ctx] ((get (registry/get-gate gate) :check) artifact ctx)))

(defn- ^{:stratum 0} answering-capsule
  "A governed run's context whose executor answers every command with
   RESULT."
  [result]
  {:execution/execute-fn (constantly result) :execution/capsule-workdir "/workspace"})

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-lint-denies-when-a-git-read-does-not-finish
  (let [artifact {:code/base-refs ["base"]}]
    (testing "given git exits 128 → denied, marked unfinished"
      (with-redefs [subprocess/run-bounded (constantly git-failed)]
        (is (= [[:lint-git-unfinished true]] (unfinished-errors (gate-check :lint artifact))))))
    (testing "given the base resolution times out → denied, marked unfinished"
      (with-redefs [subprocess/run-bounded (answering "--verify" "")]
        (is (= [[:lint-git-unfinished true]] (unfinished-errors (gate-check :lint artifact))))))
    (testing "given the base resolves and the declaration's listing times out → denied"
      (with-redefs [subprocess/run-bounded (answering "ls-tree" "0123abcd\n")]
        (is (= [[:lint-git-unfinished true]] (unfinished-errors (gate-check :lint artifact))))))))

(deftest ^{:stratum 1} test-stale-references-denies-when-a-git-read-does-not-finish
  (let [artifact {:code/base-refs ["base"] :code/files [{:path "src/a.clj" :content "(ns a)"}]}]
    (testing "given git exits 128 → denied, marked unfinished"
      (with-redefs [subprocess/run-bounded (constantly git-failed)]
        (is (= [[:stale-references-git-unfinished true]] (unfinished-errors (gate-check :stale-references artifact))))))
    (testing "given its own probe of the worktree's prefix times out → denied, marked unfinished"
      (with-redefs [subprocess/run-bounded (stale-probing (ended :timed-out))]
        (is (= [[:stale-references-git-unfinished true]]
               (unfinished-errors (gate-check :stale-references artifact))))))
    (testing "given that probe gives a prefix while the checkout's own probe gives none → refused as below the top, marked"
      (with-redefs [subprocess/run-bounded (stale-probing (exited 0 "src/\n"))]
        (is (= [[:checkout-below-top true]] (unfinished-errors (gate-check :stale-references artifact))))))
    (testing "given only the base resolution times out → denied"
      (with-redefs [subprocess/run-bounded (answering "--verify" "")]
        (is (= [[:stale-references-git-unfinished true]]
               (unfinished-errors (gate-check :stale-references artifact)))))))
  (testing "given only the read of a changed file's content times out → denied"
    (with-redefs [subprocess/run-bounded (answering "sh" "")]
      (is (= [[:stale-references-git-unfinished true]]
             (unfinished-errors (gate-check :stale-references {:code/file-paths ["src/a.clj"]})))))))

(deftest ^{:stratum 1} test-format-denies-when-a-git-read-does-not-finish
  (testing "given git exits 128 → denied, marked unfinished"
    (with-redefs [subprocess/run-bounded (constantly git-failed)]
      (is (= [[:format-git-unfinished true]] (unfinished-errors (gate-check :format {:code/base-refs ["base"]}))))))
  (testing "given the task base's read times out while an older base resolves → denied, the unfinished error alone"
    (with-redefs [subprocess/run-bounded (declaring "task-base^{commit}")]
      (is (= [[:format-git-unfinished true]]
             (unfinished-errors (gate-check :format {:code/base-refs ["task-base" "older-base"]}))))))
  (testing "given the declaration's read or the changed files' listing times out → denied, the unfinished error alone"
    (doseq [arg ["cat-file" "diff"]]
      (with-redefs [subprocess/run-bounded (declaring arg)]
        (is (= [[:format-git-unfinished true]] (unfinished-errors (gate-check :format {:code/base-refs ["base"]}))))))))

(deftest ^{:stratum 1} test-an-executor-error-or-a-bare-exit-1-denies
  (let [artifact {:code/base-refs ["base"]}
        gates    [[:lint :lint-git-unfinished] [:format :format-git-unfinished]]]
    (testing "given an executor's error with no exit code → lint and format denied, marked unfinished, the read named as not started"
      (doseq [[gate type] gates
              :let [r (gate-check gate artifact (answering-capsule {:ok? false :error {:code :exec-failed :message "exec failed"}}))]]
        (is (= [[type true]] (unfinished-errors r)) gate)
        (is (str/includes? (-> r :errors first :check/unfinished) (messages/t :git-change/not-started)) gate)))
    (testing "given an executor answering exit 1 → lint and format denied, marked unfinished"
      (doseq [[gate type] gates]
        (is (= [[type true]] (unfinished-errors (gate-check gate artifact (answering-capsule {:ok? true :data {:exit-code 1 :stdout ""}}))))
            gate)))
    (testing "given stale-references, whose reads run on the host, with every read there exiting 1 → denied, marked unfinished"
      (with-redefs [subprocess/run-bounded (constantly (exited 1 ""))]
        (is (= [[:stale-references-git-unfinished true]]
               (unfinished-errors (gate-check :stale-references (assoc artifact :code/files [{:path "src/a.clj" :content "(ns a)"}])))))))))

(deftest ^{:stratum 1} test-each-gate-reads-the-checkout-prefix-first
  (let [gates    {:lint :lint-git-unfinished :format :format-git-unfinished
                  :stale-references :stale-references-git-unfinished
                  :syntax :syntax-git-unfinished :no-secrets :no-secrets-git-unfinished}
        run-with (fn [prefix-read gate]
                   (let [seen (atom 0)]
                     (with-redefs [subprocess/run-bounded (fn [argv _opts]
                                                            (swap! seen inc)
                                                            (if (some #{"--show-prefix"} argv) prefix-read (exited 0 "")))]
                       [(gate-check gate {:code/base-refs ["base"]}) @seen])))]
    (testing "given the prefix read exiting 128 or stopped at its deadline → each gate denied as unfinished, no other command run"
      (doseq [r [git-failed (ended :timed-out)] [gate type] gates]
        (let [[result runs] (run-with r gate)]
          (is (= [[type true]] (unfinished-errors result)) gate)
          (is (= 1 runs) gate))))
    (testing "given a prefix of src/ → each gate refused as below the top, naming the prefix, no other command run"
      (doseq [gate (keys gates)]
        (let [[result runs] (run-with (exited 0 "src/\n") gate)]
          (is (= [[:checkout-below-top true]] (unfinished-errors result)) gate)
          (is (str/includes? (-> result :errors first :message) "src/") gate)
          (is (= 1 runs) gate))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
