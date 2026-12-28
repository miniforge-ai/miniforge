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
(ns ai.miniforge.workflow.dag-combined-output-test
  "How `land!` reads its diff, makes its patch file, and reports a landing
   it could not put back: the pure parts, without git."
  (:require
   [ai.miniforge.workflow.dag-combined-output :as sut]
   [babashka.fs :as fs]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} raw-z-output
  "`git diff --raw -z` of a change to a.txt and a new file whose name holds
   a tab and a quote: each record and its path end in NUL."
  (str ":100644 100644 1111111 2222222 M\u0000a.txt\u0000"
       ":000000 100755 0000000 3333333 A\u0000tab\there \"q\".sh\u0000"))

(def ^{:stratum 0} stopped
  "The anomaly of an apply a test stopped part-way."
  {:anomaly/type :fault :anomaly/message "stopped" :anomaly/data {:git/exit -1}})

(deftest ^{:stratum 0} test-a-patch-file-failure-is-the-landings-anomaly
  (testing "given a temp directory where no file can be made → the landing's anomaly, and F does not run"
    (let [ran?   (atom false)
          result (with-redefs [fs/create-temp-file (fn [_] (throw (java.io.IOException. "No space left on device")))]
                   (sut/with-patch-file (fn [_] (reset! ran? true))))]
      (is (= :fault (:anomaly/type result)))
      (is (str/includes? (:anomaly/message result) "No space left on device"))
      (is (false? @ran?))))
  (testing "given a patch file that cannot be deleted → F's result stands"
    (is (= :landed (with-redefs [fs/delete-if-exists (fn [_] (throw (java.io.IOException. "busy")))]
                     (sut/with-patch-file (fn [_] :landed)))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-raw-entries-read-paths-as-git-wrote-them
  (testing "given -z output with a path holding a tab and a quote → each path is the file's own name"
    (is (= [{:path "a.txt" :modes #{"100644"}}
            {:path "tab\there \"q\".sh" :modes #{"000000" "100755"}}]
           (sut/raw-entries raw-z-output)))))

(deftest ^{:stratum 1} test-a-landing-that-could-not-be-put-back-names-its-paths
  (testing "given every path put back → the apply's own anomaly"
    (is (= stopped (sut/partial-landing stopped []))))
  (testing "given paths that could not be put back → an anomaly naming them, with the apply's data"
    (let [result (sut/partial-landing stopped ["a.txt" "b/c.txt"])]
      (is (= :fault (:anomaly/type result)))
      (is (str/includes? (:anomaly/message result) "a.txt, b/c.txt"))
      (is (str/includes? (:anomaly/message result) "stopped"))
      (is (= {:git/exit -1 :combined/partial-paths ["a.txt" "b/c.txt"]} (:anomaly/data result))))))

(comment ::dag-combined-output-test)
