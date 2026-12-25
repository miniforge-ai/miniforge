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
(ns ai.miniforge.pr-lifecycle.bounded-git-test
  "bounded-git/run runs under the configured deadline and passes
   release/run-bounded's interrupt data through: the thread's flag stays
   set, so the fix path's next read starts no git."
  (:require
   [ai.miniforge.pr-lifecycle.bounded-git :as bounded-git]
   [ai.miniforge.pr-lifecycle.bounded-git-config :as git-config]
   [ai.miniforge.pr-lifecycle.fix-objects :as fix-objects]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.fs :as fs]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} run-uses-the-configured-deadline-test
  (testing "run passes git-config/timeout-ms, the configured value, to release/run-bounded"
    (let [seen (atom nil)]
      (with-redefs [git-config/timeout-ms 4321
                    release/run-bounded   (fn [_ opts] (reset! seen opts) {:exit 0 :out "" :err ""})]
        (bounded-git/run "." {} ["status"]))
      (is (= 4321 (get @seen :timeout-ms))))))

(deftest ^{:stratum 0} an-interrupted-thread-starts-no-git-test
  (testing "on an interrupted thread, run starts no git and returns :interrupted? with the flag still set; a checked object read then reads nothing, the flag still set"
    (let [dir  (fs/create-temp-dir {:prefix "bounded-git-"})
          repo (str (fs/path dir "repo"))
          env  (release/local-git-env)]
      (try
        (.interrupt (Thread/currentThread))
        ;; Read the flag before any assertion: `is` clears a pending interrupt.
        (let [result (bounded-git/run dir env ["init" "-q" repo])
              after  (.isInterrupted (Thread/currentThread))
              read   (fix-objects/read-object dir env (apply str (repeat 40 "a")) "blob")
              still  (Thread/interrupted)]
          (is (= {:exit release/interrupted-exit-code :out "" :interrupted? true}
                 (select-keys result [:exit :out :interrupted?])))
          (is (str/includes? (str (:err result)) "git init -q was not started"))
          (is after)
          (is (nil? read))
          (is still)
          (is (not (fs/exists? repo)) "no git ran"))
        (finally
          (Thread/interrupted)
          (fs/delete-tree dir))))))

(deftest ^{:stratum 0} an-interrupted-caller-s-object-read-starts-no-cat-file-test
  (testing "batch-output on an interrupted thread, in a directory that does not exist: its git call comes back :interrupted?, not the IOException a start there throws, so no cat-file was tried; the flag is still set"
    (let [dir    (fs/create-temp-dir {:prefix "bounded-git-read-"})
          absent (str (fs/path dir "absent"))]
      (try
        (.interrupt (Thread/currentThread))
        ;; Read the flag before any assertion: `is` clears a pending interrupt.
        (let [read  (fix-objects/batch-output absent (release/local-git-env) (apply str (repeat 40 "a")))
              flag? (Thread/interrupted)]
          (is (:interrupted? read) "a start in the absent directory would have thrown IOException")
          (is (str/includes? (str (:err read)) "git cat-file --batch was not started"))
          (is flag?))
        (finally
          (Thread/interrupted)
          (fs/delete-tree dir))))))
