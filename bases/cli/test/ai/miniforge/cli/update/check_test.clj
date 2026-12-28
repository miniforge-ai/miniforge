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
(ns ai.miniforge.cli.update.check-test
  "The once-a-day notice: GitHub is asked at most once a day, its answer is
   kept, and one line goes to stderr only when a newer release exists and
   the user is at a terminal."
  (:require
   [ai.miniforge.cli.update.check :as sut]
   [ai.miniforge.cli.update.install :as install]
   [ai.miniforge.cli.update.policy :as policy]
   [babashka.fs :as fs]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} now 1800000000000)

(defn ^{:stratum 0} temp-cache
  "A cache path in a fresh temp directory that does not exist yet."
  []
  (str (fs/file (fs/create-temp-dir) "home" "update-check.edn")))

(defn ^{:stratum 0} lookups
  "A stand-in for `fetch-latest-release` that answers `tag` (nil for no
   answer) and counts its calls in `calls`."
  [calls tag]
  (fn [& _]
    (swap! calls inc)
    (when tag {:tag_name tag})))

(defn ^{:stratum 0} notice-for
  "What `notify!` prints on stderr for version 2026.12.16.1, at a terminal
   or not (`tty?`), with `env`, the command `args` and the `latest` release."
  [{:keys [tty? env args latest]}]
  (let [err (java.io.StringWriter.)]
    (with-redefs [sut/terminal?       (constantly tty?)
                  sut/environment     (constantly env)
                  sut/latest-version! (constantly latest)]
      (binding [*err* err]
        (sut/notify! "2026.12.16.1" args)))
    (str err)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} read-cache-test
  (testing "a missing or unreadable cache is nil"
    (let [path (temp-cache)]
      (is (nil? (sut/read-cache path)))
      (fs/create-dirs (fs/parent path))
      (spit path "{:checked-at")
      (is (nil? (sut/read-cache path)))
      (spit path "[1 2]")
      (is (nil? (sut/read-cache path))))))

(deftest ^{:stratum 1} latest-version!-test
  (testing "a first check asks GitHub and keeps the answer"
    (let [path  (temp-cache)
          calls (atom 0)]
      (with-redefs [install/fetch-latest-release (lookups calls "v2026.12.17.1")]
        (is (= "2026.12.17.1" (sut/latest-version! path now)))
        (is (= {:checked-at now :latest "2026.12.17.1"} (sut/read-cache path)))
        (testing "within a day no notice is due"
          (is (nil? (sut/latest-version! path (+ now 1000))))
          (is (= 1 @calls)))
        (testing "a day later GitHub is asked again"
          (sut/latest-version! path (+ now policy/check-interval-ms))
          (is (= 2 @calls))))))
  (testing "no answer keeps the last known version and waits a day"
    (let [path  (temp-cache)
          calls (atom 0)]
      (sut/write-cache! path {:checked-at 0 :latest "2026.12.16.1"})
      (with-redefs [install/fetch-latest-release (lookups calls nil)]
        (is (= "2026.12.16.1" (sut/latest-version! path now)))
        (is (= now (:checked-at (sut/read-cache path))))
        (sut/latest-version! path (+ now 1000))
        (is (= 1 @calls))))))

(deftest ^{:stratum 1} notify!-test
  (let [base {:tty? true :env {} :args ["status"] :latest "2026.12.17.1"}]
    (testing "a newer release in a terminal prints one line on stderr"
      (let [line (notice-for base)]
        (is (str/includes? line "2026.12.17.1"))
        (is (str/includes? line "update"))
        (is (= 1 (count (str/split-lines line))))))
    (testing "nothing when up to date, piped, in CI, turned off or updating"
      (is (= "" (notice-for (assoc base :latest "2026.12.16.1"))))
      (is (= "" (notice-for (assoc base :tty? false))))
      (is (= "" (notice-for (assoc base :env {"CI" "true"}))))
      (is (= "" (notice-for (assoc base :env {policy/opt-out-env "1"}))))
      (is (= "" (notice-for (assoc base :args ["update"])))))
    (testing "a failure is silent"
      (with-redefs [sut/terminal? (fn [] (throw (ex-info "boom" {})))]
        (is (nil? (sut/notify! "2026.12.16.1" ["status"])))))))

(deftest ^{:stratum 1} daily-notice-test
  (let [path  (temp-cache)
        calls (atom 0)
        err   (java.io.StringWriter.)]
    (with-redefs [sut/terminal?                (constantly true)
                  sut/environment              (constantly {})
                  sut/cache-file               (constantly path)
                  install/fetch-latest-release (lookups calls "v2026.12.17.1")]
      (binding [*err* err]
        (sut/notify! "2026.12.16.1" ["status"])
        (sut/notify! "2026.12.16.1" ["version"])
        (is (= 1 @calls))
        (is (= 1 (count (str/split-lines (str err)))))
        (sut/write-cache! path {:checked-at 0 :latest "2026.12.17.1"})
        (sut/notify! "2026.12.16.1" ["status"])
        (is (= 2 @calls))
        (is (= 2 (count (str/split-lines (str err)))))))))

(comment
  (clojure.test/run-tests 'ai.miniforge.cli.update.check-test))
