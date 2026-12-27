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
(ns ai.miniforge.pr-lifecycle.responder-fix-diff-test
  "The PR diff a comment-fix spec carries: `gh pr diff` runs in the PR's
   worktree, and a diff over `fix-spec-config/max-diff-bytes` is cut with a
   marker naming the bytes kept and the total."
  (:require
   [ai.miniforge.pr-lifecycle.fix-spec-config :as fix-spec-config]
   [ai.miniforge.pr-lifecycle.messages :as msg]
   [ai.miniforge.pr-lifecycle.responder-fix :as sut]
   [babashka.process :as process]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private three-lines
  "18 bytes: three five-byte lines, each with its line end."
  "line1\nline2\nline3\n")

(defn- ^{:stratum 0} marker
  "The line `bound-diff` puts after a cut."
  [kept total]
  (msg/system-t :responder/diff-cut {:kept kept :total total}))

(defn- ^{:stratum 0} gh-pr-diff-in
  "Stand-in for `process/sh` that answers `gh pr diff <pr>` with `diff` only
   when its options map runs it in `worktree`. Any other call fails."
  [worktree pr diff]
  (fn [& args]
    (if (= args [{:dir worktree} "gh" "pr" "diff" (str pr)])
      {:exit 0 :out diff :err ""}
      {:exit 1 :out "" :err (str "unexpected command: " (pr-str args))})))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-diff-is-read-in-the-prs-worktree
  (testing "given gh answering only in the PR's worktree → the diff reaches the context"
    (with-redefs [process/sh (gh-pr-diff-in "/wt" 7 three-lines)]
      (is (= three-lines (:diff (sut/gather-context "/wt" 7 []))))))
  (testing "given gh failing → no diff"
    (with-redefs [process/sh (fn [& _] {:exit 1 :out "" :err "gh failed"})]
      (is (nil? (:diff (sut/gather-context "/wt" 7 [])))))))

(deftest ^{:stratum 1} test-a-diff-over-the-cap-is-cut-with-a-marker
  (testing "given a cap inside the third line → the first two lines, then the marker"
    (is (= (str "line1\nline2\n" (marker 12 18)) (sut/bound-diff three-lines 14))))
  (testing "given a cap inside a character and no line end → whole characters, then the marker"
    ;; "é" is two bytes in UTF-8, so a 3-byte cap falls inside the second one.
    (is (= (str "é\n" (marker 2 8)) (sut/bound-diff "éééé" 3))))
  (testing "given a configured cap → gather-context cuts the diff to it"
    (with-redefs [fix-spec-config/max-diff-bytes 12
                  process/sh (gh-pr-diff-in "/wt" 7 three-lines)]
      (is (= (str "line1\nline2\n" (marker 12 18))
             (:diff (sut/gather-context "/wt" 7 [])))))))

(deftest ^{:stratum 1} test-a-diff-within-the-cap-is-unchanged
  (testing "given a cap equal to the diff's size → the diff unchanged"
    (is (= three-lines (sut/bound-diff three-lines 18))))
  (testing "given the shipped cap → the diff unchanged"
    (is (= three-lines (sut/bound-diff three-lines fix-spec-config/max-diff-bytes)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
