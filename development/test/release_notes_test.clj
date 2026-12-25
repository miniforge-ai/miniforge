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
(ns release-notes-test
  "A release whose generated notes would push its body past GitHub's
   125000-character limit goes out without them, with a link to the
   changes instead; the v2026.12.14.1 release failed on 286619."
  (:require
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]
   [release-notes :as sut]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} repo "miniforge-ai/miniforge")

(deftest ^{:stratum 0} fits?-test
  (testing "notes up to the limit fit"
    (is (true? (sut/fits? 15519)))
    (is (true? (sut/fits? sut/max-notes-chars))))
  (testing "longer notes, or a length not measured, do not"
    (is (false? (sut/fits? (inc sut/max-notes-chars))))
    (is (false? (sut/fits? 286619)))
    (is (false? (sut/fits? nil)))))

(deftest ^{:stratum 0} output-lines-test
  (is (= "fits=false\nchanges=see x\n" (sut/output-lines false "see x"))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} run-check
  "`check!` for v2 with the notes measured at `length` and the last release
   v1: what it printed, what it wrote to its output file, and how many
   times it looked up the last release."
  [length]
  (let [file      (doto (java.io.File/createTempFile "release-notes" ".out") .deleteOnExit)
        looked-up (atom 0)
        out       (with-redefs [sut/notes-length (fn [_ _] length)
                                sut/latest-tag   (fn [_] (swap! looked-up inc) "v1")]
                    (with-out-str (sut/check! {:repo repo :tag "v2" :output (str file)})))]
    {:out out :output (slurp file) :looked-up @looked-up}))

(deftest ^{:stratum 1} changes-line-test
  (testing "notes that fit are announced, with no link"
    (is (not (str/includes? (sut/changes-line repo "v2" "v1" true) "https://"))))
  (testing "notes that do not fit: a link to the comparison with the last release"
    (is (str/includes? (sut/changes-line repo "v2" "v1" false)
                       "https://github.com/miniforge-ai/miniforge/compare/v1...v2")))
  (testing "no earlier release, or the tag itself as the last one: a link to the tag's commits"
    (doseq [previous [nil "" "v2"]]
      (is (str/includes? (sut/changes-line repo "v2" previous false)
                         "https://github.com/miniforge-ai/miniforge/commits/v2")))))

(deftest ^{:stratum 1} notes-length-test
  (testing "gh's count is read as a number"
    (with-redefs [sut/gh-api (fn [& _] "286619")]
      (is (= 286619 (sut/notes-length repo "v2")))))
  (testing "a failed call, or output that is not a count, is no length"
    (doseq [out [nil "{\"message\":\"Bad Gateway\"}"]]
      (with-redefs [sut/gh-api (fn [& _] out)]
        (is (nil? (sut/notes-length repo "v2")))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} check!-test
  (testing "notes that fit: the last release is not looked up"
    (let [{:keys [out output looked-up]} (run-check 4744)]
      (is (zero? looked-up))
      (is (str/starts-with? output "fits=true\n"))
      (is (not (str/includes? output "https://")))
      (is (str/includes? out "last release: not looked up"))))
  (testing "notes that do not fit: the last release is looked up for the link"
    (let [{:keys [out output looked-up]} (run-check 286619)]
      (is (= 1 looked-up))
      (is (str/starts-with? output "fits=false\n"))
      (is (str/includes? output "https://github.com/miniforge-ai/miniforge/compare/v1...v2"))
      (is (str/includes? out "last release: v1"))))
  (testing "a check stopped before its write (the lookup throws): nothing is written, so the release leaves the
            notes out and its Changes line links the tag's commits"
    (let [file (doto (java.io.File/createTempFile "release-notes" ".out") .deleteOnExit)]
      (with-redefs [sut/notes-length (fn [_ _] 286619)
                    sut/latest-tag   (fn [_] (throw (ex-info "stalled" {})))]
        (is (thrown? clojure.lang.ExceptionInfo
                     (with-out-str (sut/check! {:repo repo :tag "v2" :output (str file)})))))
      (is (= "" (slurp file))))))
