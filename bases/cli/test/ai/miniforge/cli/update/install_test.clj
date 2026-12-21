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
(ns ai.miniforge.cli.update.install-test
  "Replacing a direct install's jar only when the download matches its
   published checksum, and putting the old jar back."
  (:require
   [ai.miniforge.cli.update.assets :as assets]
   [ai.miniforge.cli.update.install :as sut]
   [babashka.fs :as fs]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} abc-digest
  "SHA-256 of the three bytes `abc`."
  "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")

(def ^{:stratum 0} plan
  {:jar-url "https://example.test/jar" :sha256-url "https://example.test/jar.sha256"})

(defn ^{:stratum 0} temp-jar
  "A jar file holding `content` in a fresh temp directory."
  [content]
  (let [jar (str (fs/file (fs/create-temp-dir) "miniforge.jar"))]
    (spit jar content)
    jar))

(defn ^{:stratum 0} serve
  "A stand-in for `download!` that writes `bodies` (URL to text)."
  [bodies]
  (fn [url dest] (spit dest (get bodies url))))

(deftest ^{:stratum 0} run-command!-test
  (testing "a program that is not installed reports 127"
    (is (= 127 (sut/run-command! ["miniforge-no-such-program-xyz"])))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} sha256-hex-test
  (let [jar (temp-jar "abc")]
    (is (= abc-digest (sut/sha256-hex jar)))))

(deftest ^{:stratum 1} rollback!-test
  (let [jar (temp-jar "new")]
    (testing "nothing kept, nothing to put back"
      (is (= :no-previous (sut/rollback! jar)))
      (is (= "new" (slurp jar))))
    (testing "the kept jar goes back in place"
      (spit (assets/previous-jar jar) "old")
      (is (= :rolled-back (sut/rollback! jar)))
      (is (= "old" (slurp jar)))
      (is (not (fs/exists? (assets/previous-jar jar)))))))

(deftest ^{:stratum 1} replace-jar!-test
  (testing "a matching download replaces the jar and keeps the old one"
    (let [jar (temp-jar "old")]
      (with-redefs [sut/download! (serve {(:jar-url plan) "abc"
                                          (:sha256-url plan) (str abc-digest "  jar\n")})]
        (is (= :updated (sut/replace-jar! jar plan))))
      (is (= "abc" (slurp jar)))
      (is (= "old" (slurp (assets/previous-jar jar))))
      (is (not (fs/exists? (assets/staged-jar jar))))))
  (testing "a mismatched download leaves the jar alone and cleans up"
    (let [jar (temp-jar "old")]
      (with-redefs [sut/download! (serve {(:jar-url plan) "tampered"
                                          (:sha256-url plan) (str abc-digest "  jar\n")})]
        (is (= :checksum-mismatch (sut/replace-jar! jar plan))))
      (is (= "old" (slurp jar)))
      (is (not (fs/exists? (assets/previous-jar jar))))
      (is (not (fs/exists? (assets/staged-jar jar)))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.cli.update.install-test))
