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
(ns ai.miniforge.gate.syntax-secrets-failed-read-test
  "The :syntax and :no-secrets gates as registered, and the :syntax
   capability, with `subprocess/run-bounded` stubbed: a git read that
   gives no answer denies with an error marked :check/unfinished, keeping
   the errors a completed read found. A base text is read only for a
   path the base lists, so a new file is an answer. A part of a watched
   check knows its own calls' endings, and the check's watch holds them
   too."
  (:require [ai.miniforge.gate.capabilities.gates :as gates]
            [ai.miniforge.gate.git-change :as git-change]
            [ai.miniforge.gate.git-change-watch :as watch]
            [ai.miniforge.gate.git-fixtures :refer [ended exited git-failed host-ctx]]
            [ai.miniforge.gate.policy]
            [ai.miniforge.gate.registry :as registry]
            [ai.miniforge.gate.syntax]
            [ai.miniforge.subprocess.interface :as subprocess]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} listing
  "A stand-in for `subprocess/run-bounded`: the base resolves, the checkout
   changes src/a.clj, which reads as TEXT, and src/b.clj, and a command
   whose joined argv holds STOP is stopped at its deadline."
  [stop text]
  (fn [argv _opts]
    (let [line (str/join " " argv)]
      (cond
        (and stop (str/includes? line stop)) (ended :timed-out)
        (str/includes? line "--verify")      (exited 0 "base\n")
        (str/includes? line "--name-only")   (exited 0 "src/a.clj\u0000src/b.clj\u0000")
        (str/includes? line "src/a.clj")     (exited 0 text)
        (str/includes? line "src/b.clj")     (exited 0 "(ns b)\n")
        :else                                (exited 0 "")))))

(defn- ^{:stratum 0} errors-of
  "[type marked?] for each error of RESULT when it denies, where marked?
   says the error carries :check/unfinished."
  [result]
  (when (false? (:passed? result))
    (mapv (juxt :type (comp string? :check/unfinished)) (:errors result))))

(defn- ^{:stratum 0} gate-check
  "GATE's registered check of ARTIFACT on `host-ctx`."
  [gate artifact]
  ((get (registry/get-gate gate) :check) artifact host-ctx))

(deftest ^{:stratum 0} test-a-base-text-lists-the-path-before-it-reads-it
  (let [seen (atom [])
        stub (fn [listed]
               (fn [argv _opts]
                 (swap! seen conj argv)
                 (cond
                   (some #{"ls-tree"} argv)  listed
                   (some #{"cat-file"} argv) (exited 0 "text")
                   :else                     (exited 0 ""))))]
    (testing "given a path the base does not hold, or holds a tree at → nil, nothing noted, no blob read"
      (doseq [listed [(exited 0 "") (exited 0 "040000 tree 0123\tsrc/a.clj\u0000")]]
        (reset! seen [])
        (with-redefs [subprocess/run-bounded (stub listed)]
          (is (= [nil #{}] (watch/watched host-ctx #(git-change/base-text % "base" "src/a.clj"))))
          (is (not-any? #(some #{"cat-file"} %) @seen)))))
    (testing "given a blob listed under the path → its text; given a listing that exits 128 → nil, noted"
      (with-redefs [subprocess/run-bounded (stub (exited 0 "100644 blob 0123\tsrc/a.clj\u0000"))]
        (is (= ["text" #{}] (watch/watched host-ctx #(git-change/base-text % "base" "src/a.clj")))))
      (with-redefs [subprocess/run-bounded (stub git-failed)]
        (is (= [nil #{[:exited 128]}] (watch/watched host-ctx #(git-change/base-text % "base" "src/a.clj"))))))))

(deftest ^{:stratum 0} test-a-part-of-a-watched-check-has-its-own-endings
  (let [part (fn [arg] #(git-change/run % ["git" arg]))]
    (with-redefs [subprocess/run-bounded (fn [argv _opts] (if (some #{"bad"} argv) git-failed (exited 0 "")))]
      (testing "given a part whose read exits 128 → that ending, which the check's watch also holds"
        (is (= [[nil #{[:exited 128]}] #{[:exited 128]}] (watch/watched host-ctx #(watch/watched-within % (part "bad"))))))
      (testing "given a part whose reads answer, after the check's own read exited 128 → no ending for the part"
        (is (= [["" #{}] #{[:exited 128]}]
               (watch/watched host-ctx (fn [ctx] (git-change/run ctx ["git" "bad"]) (watch/watched-within ctx (part "ok")))))))
      (testing "given no watch, and a part whose read exits 128 → no ending"
        (is (= [nil #{}] (watch/watched-within host-ctx (part "bad"))))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-syntax-denies-when-a-git-read-gives-no-answer
  (testing "given every read done → passes, or a changed file that does not read gives its syntax error"
    (with-redefs [subprocess/run-bounded (listing nil "(ns a)\n")]
      (is (:passed? (gate-check :syntax {}))))
    (with-redefs [subprocess/run-bounded (listing nil "(ns a")]
      (is (= [[:syntax-error false]] (errors-of (gate-check :syntax {}))))))
  (testing "given git exits 128, or the changes' listing stops at its deadline → denied, marked unfinished"
    (doseq [stub [(constantly git-failed) (listing "--name-only" "(ns a)\n")]]
      (with-redefs [subprocess/run-bounded stub]
        (is (= [[:syntax-git-unfinished true]] (errors-of (gate-check :syntax {})))))))
  (testing "given src/b.clj's read stopped at its deadline and src/a.clj not reading → the unfinished error and a.clj's syntax error, not b.clj's unreadable one"
    (with-redefs [subprocess/run-bounded (listing "src/b.clj" "(ns a")]
      (is (= [[:syntax-git-unfinished true] [:syntax-error false]] (errors-of (gate-check :syntax {})))))))

(deftest ^{:stratum 1} test-no-secrets-and-the-syntax-capability-deny-a-failed-read
  (testing "given git exits 128 → the no-secrets gate denied, marked unfinished, and the syntax capability's violation says why"
    (with-redefs [subprocess/run-bounded (constantly git-failed)]
      (is (= [[:no-secrets-git-unfinished true]] (errors-of (gate-check :no-secrets {}))))
      (is (string? (:check/unfinished (gates/check-syntax {} host-ctx)))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
