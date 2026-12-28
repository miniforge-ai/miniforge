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
(ns ai.miniforge.gate.git-answer-exits-test
  "Which exits a gate's git reads take as answers, with
   `subprocess/run-bounded` stubbed: an exit a caller reads as an answer
   (no such commit, no merge base, not a regular file, no match, no file
   at the base) gives no denial, and any other ending of a watched read
   does, a bare exit 1 included. Git's exit 1 reaches the stub as 3, the
   exit `git-change/answer-argv` gives it; only that function's own test
   runs a program, sh."
  (:require [ai.miniforge.gate.git-change :as git-change]
            [ai.miniforge.gate.git-change-watch :as watch]
            [ai.miniforge.gate.git-fixtures :refer [exited host-ctx]]
            [ai.miniforge.gate.stale-references.repo :as repo]
            [ai.miniforge.subprocess.interface :as subprocess]
            [clojure.java.shell :as shell]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} stubbed
  "[answer endings argvs]: F's answer on a watched `host-ctx`, with
   `subprocess/run-bounded` answering each argv by the first entry of
   REPLIES, [text result], whose text the argv joined holds, else exit 0
   printing nothing; the endings noted, and the argvs run, in order."
  [replies f]
  (let [seen (atom [])]
    (with-redefs [subprocess/run-bounded (fn [argv _opts]
                                           (swap! seen conj argv)
                                           (or (some (fn [[text result]] (when (str/includes? (str/join " " argv) text) result))
                                                     replies)
                                               (exited 0 "")))]
      (let [[answer endings] (watch/watched host-ctx f)]
        [answer endings @seen]))))

(deftest ^{:stratum 0} test-answer-argv-gives-exit-1-as-3
  (testing "given a command exiting 0, 1, 3 or 128 → 0, 3, 2 and 128; given arguments with spaces, an empty one and a $ → passed as given"
    (is (= [0 3 2 128] (map #(:exit (apply shell/sh (git-change/answer-argv ["sh" "-c" (str "exit " %)]))) [0 1 3 128])))
    (is (= "a b||$x|" (:out (apply shell/sh (git-change/answer-argv ["printf" "%s|" "a b" "" "$x"])))))))

(deftest ^{:stratum 0} test-only-a-nul-listed-read-takes-a-line-break
  (testing "given a name holding a carriage return or a line feed → relative-path? takes it, checkout-relative-path? refuses it; given an absolute, a .. or a blank path → both refuse it"
    (doseq [path ["src/a\r.clj" "src/a\n.clj"]]
      (is (= [true false] [(git-change/relative-path? path) (git-change/checkout-relative-path? path)]) path))
    (doseq [path ["/w/src/a.clj" "src/../../a.clj" " "]]
      (is (= [false false] [(boolean (git-change/relative-path? path)) (boolean (git-change/checkout-relative-path? path))]) path))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-base-search-takes-exit-1-as-no-commit
  (testing "given a ref that names no commit, a range with a side that names none, and a range with no merge base, each git's exit 1 → the next candidate, with no failed read"
    (let [[sha endings argvs] (stubbed [["gone^{commit}" (exited 3 "")]
                                        ["missing^{commit}" (exited 3 "")]
                                        ["merge-base" (exited 3 "")]
                                        ["HEAD^{commit}" (exited 0 "head\n")]
                                        ["^{commit}" (exited 0 "side\n")]]
                                       #(git-change/resolve-base % ["gone" "a...missing" "c...d" "HEAD"]))]
      (is (= ["head" #{}] [sha endings]))
      (is (= 1 (count (filter #(some #{"merge-base"} %) argvs))) "a range with a side that names no commit runs no merge-base")))
  (testing "given a ref git cannot read (exit 128), or a bare exit 1, ahead of one that resolves → nil, noted, and no later candidate read"
    (doseq [result [(exited 128 "") (exited 1 "")]]
      (let [[sha endings argvs] (stubbed [["base^{commit}" result] ["^{commit}" (exited 0 "later\n")]]
                                         #(git-change/resolve-base % ["base" "later"]))]
        (is (= [nil #{[:exited (:exit result)]} 1] [sha endings (count argvs)]))))))

(deftest ^{:stratum 1} test-a-file-that-is-not-regular-is-an-answer
  (testing "given a path that is not a regular file (exit 3) → nil, with no failed read"
    (is (= [nil #{}] (take 2 (stubbed [["sh" (exited 3 "")]] #(git-change/file-text % "src/dir"))))))
  (testing "given a regular file that cannot be read (exit 1) → nil, noted as a failed read"
    (is (= [nil #{[:exited 1]}] (take 2 (stubbed [["sh" (exited 1 "")]] #(git-change/file-text % "src/a.clj")))))))

(deftest ^{:stratum 1} test-stale-references-reads-take-their-answers
  (testing "given a file the base does not hold → no base content, git show not run, and no failed read"
    (let [[content endings argvs] (stubbed [["show" (exited 128 "")]] #(repo/before-content % "/w" "base" "src/new.clj"))]
      (is (= [nil #{}] [content endings]))
      (is (not-any? #(some #{"show"} %) argvs))))
  (testing "given a file the base holds → its content"
    (is (= "(ns a)\n"
           (first (stubbed [["ls-tree" (exited 0 "100644 blob 0123abcd\tsrc/a.clj\u0000")] ["show" (exited 0 "(ns a)\n")]]
                           #(repo/before-content % "/w" "base" "src/a.clj"))))))
  (testing "given a path spelled with ./ or // → the blob git prints as src/a.clj, read by that name"
    (doseq [path ["./src/a.clj" "src//a.clj"]]
      (let [[content endings argvs] (stubbed [["ls-tree" (exited 0 "100644 blob 0123abcd\tsrc/a.clj\u0000")]
                                              ["show base:src/a.clj" (exited 0 "(ns a)\n")] ["show" (exited 128 "")]]
                                             #(repo/before-content % "/w" "base" path))]
        (is (= ["(ns a)\n" #{}] [content endings]) path)
        (is (= ["git" "-C" "/w" "show" "base:src/a.clj"] (take-last 5 (last argvs)))))))
  (testing "given a name holding a carriage return or a line feed → the blob git lists by that name, read by it"
    (doseq [path ["src/producer\r.clj" "src/producer\n.clj"]]
      (let [[content endings argvs] (stubbed [["ls-tree" (exited 0 (str "100644 blob 0123abcd\t" path "\u0000"))]
                                              ["show" (exited 0 "(ns producer)\n")]]
                                             #(repo/before-content % "/w" "base" path))]
        (is (= ["(ns producer)\n" #{}] [content endings]) path)
        (is (= ["git" "-C" "/w" "show" (str "base:" path)] (take-last 5 (last argvs))) path))))
  (testing "given an absolute path, a path with a .. segment and a blank path → nil, nothing noted, no git run; given src/ → src's children are not the file"
    (doseq [path ["/w/src/a.clj" "src/../../a.clj" " "]]
      (is (= [nil #{} []] (stubbed [] #(repo/before-content % "/w" "base" path))) path))
    (is (= [nil #{}] (take 2 (stubbed [["ls-tree" (exited 0 "100644 blob 0123abcd\tsrc/a.clj\u0000")]]
                                      #(repo/before-content % "/w" "base" "src/"))))))
  (testing "given a search that matches no file (git grep's exit 1) → nothing found, with no failed read"
    (is (= [[] #{}] (take 2 (stubbed [["grep" (exited 3 "")]] #(repo/referencing-files % "/w" [] "a.core")))))
    (is (= [nil #{}] (take 2 (stubbed [["grep" (exited 3 "")]] #(repo/first-hit % "/w" "a.core" "src/b.clj"))))))
  (testing "given a search git cannot run (exit 128), or a bare exit 1 → noted as a failed read"
    (doseq [exit [128 1]]
      (is (= #{[:exited exit]} (second (stubbed [["grep" (exited exit "")]] #(repo/referencing-files % "/w" [] "a.core")))))
      (is (= #{[:exited exit]} (second (stubbed [["grep" (exited exit "")]] #(repo/first-hit % "/w" "a.core" "src/b.clj"))))))))
