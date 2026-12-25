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
(ns dogfood-test
  "The `bb dogfood` prerequisites that come from the state of the checkout."
  (:require
   [clojure.test :refer [deftest is testing]]
   [dogfood :as sut]
   [dogfood-env :as dogfood-env]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private spec-path "work/a.spec.edn")

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} status-with-moves
  "`prerequisite-status` for `spec-path` in a checkout whose
   `uncommitted-moves` are MOVES, without running git or gh or reading the
   host's config."
  [moves]
  (with-redefs [dogfood-env/uncommitted-moves   (constantly moves)
                dogfood-env/resolve-github-auth (constantly nil)
                dogfood-env/read-edn-file       (constantly nil)
                dogfood-env/run-backend         (constantly :claude)]
    (#'sut/prerequisite-status [spec-path])))

(deftest ^{:stratum 1} test-print-kanban-moves-names-each-one
  (testing "given two moves → one line with both"
    (is (= "Kanban moves (uncommitted): work/a.spec.edn, work/b.spec.edn\n"
           (with-out-str (#'sut/print-kanban-moves! [spec-path "work/b.spec.edn"])))))
  (testing "given no moves → nothing"
    (is (= "" (with-out-str (#'sut/print-kanban-moves! []))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-the-clean-tree-check-lets-only-spec-moves-through
  (doseq [[given moves clean?] [["a clean tree" [] true]
                                ["only spec moves" [spec-path] true]
                                ["any other tracked change" nil false]]]
    (testing (str "given " given " → :git-clean is " clean?)
      (is (= clean? (get-in (status-with-moves moves) [:checks :git-clean]))))))

(deftest ^{:stratum 2} test-spec-moves-travel-beside-the-checks
  (testing "given spec moves → they are named, and not as a check"
    (let [status (status-with-moves [spec-path])]
      (is (= [spec-path] (:kanban-moves status)))
      (is (every? boolean? (vals (:checks status)))))))
