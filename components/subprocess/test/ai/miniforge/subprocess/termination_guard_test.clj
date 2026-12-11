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
(ns ai.miniforge.subprocess.termination-guard-test
  "The checks stop-group! makes before it signals anything, called as
   pure functions: these tests send no signal. Every pid is a real one,
   read from this process, its oldest ancestor or a child the test
   starts; none is written by hand."
  (:require
   [ai.miniforge.subprocess.termination :as sut]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.io File)
   (java.lang ProcessHandle)
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)
   (java.time Duration)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} oldest-ancestor-pid
  "The pid at the top of this process's parent chain: init or launchd."
  []
  (loop [^ProcessHandle h (ProcessHandle/current)]
    (if-let [parent (.orElse (.parent h) nil)]
      (recur parent)
      (.pid h))))

(defn- ^{:stratum 0} with-child
  "Call `f` with the handle of a child that waits on its stdin, then end
   the child by closing its stdin."
  [f]
  (let [p (.start (ProcessBuilder. ^java.util.List ["sh" "-c" "read x"]))]
    (try
      (f (.toHandle p))
      (finally
        (.close (.getOutputStream p))
        (.waitFor p)))))

(defn- ^{:stratum 0} start-of
  [^ProcessHandle h]
  (.orElse (.startInstant (.info h)) nil))

(deftest ^{:stratum 0} process-groups-test
  (testing "ps lists this process with a group id"
    (is (pos? (get (sut/process-groups nil sut/listing-timeout-ms) (.pid (ProcessHandle/current)) 0)))))

(deftest ^{:stratum 0} an-unwritable-temp-dir-gives-no-listing-test
  (testing "the listing's temp file cannot be made, in a read-only or a missing directory: nil, which group-refusal refuses as :unlisted"
    (let [dir (.toFile (Files/createTempDirectory "ps-groups-ro" (make-array FileAttribute 0)))]
      (try
        (.setWritable dir false)
        ;; root can still write there
        (when-not (.canWrite dir)
          (is (nil? (sut/process-groups dir sut/listing-timeout-ms))))
        (is (nil? (sut/process-groups (File. dir "missing") sut/listing-timeout-ms)))
        (finally
          (.setWritable dir true)
          (.delete dir))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} group-refusal-test
  (with-child
    (fn [^ProcessHandle child]
      (let [own (.pid (ProcessHandle/current))
            pid (.pid child)
            start (start-of child)
            leader {:pid pid :start start}
            ;; this process listed in a group other than the leader's
            groups {own (oldest-ancestor-pid)}]
        (testing "what may not be stopped"
          (is (= :no-leader (sut/group-refusal nil groups own nil)))
          (is (= :unlisted (sut/group-refusal leader nil own nil)))
          (is (= :unlisted (sut/group-refusal leader {} own nil)))
          (is (= :not-a-group (sut/group-refusal {:pid (oldest-ancestor-pid) :start start} groups own nil)))
          (is (= :own-process (sut/group-refusal {:pid own :start start} groups own nil)))
          (is (= :own-group (sut/group-refusal leader {own pid} own nil)))
          (is (= :leader-unknown (sut/group-refusal {:pid pid :start nil} groups own nil)))
          (is (= :leader-pid-reused (sut/group-refusal {:pid pid :start (.minus start (Duration/ofSeconds 1))}
                                                       groups own {:start start})))
          (is (= :leader-alive (sut/group-refusal leader groups own {:start start}))))
        (testing "an exited leader of a group of its own"
          (is (nil? (sut/group-refusal leader groups own nil))))))))

(deftest ^{:stratum 1} group-members-test
  (with-child
    (fn [^ProcessHandle child]
      (let [own (.pid (ProcessHandle/current))
            pid (.pid child)
            root (oldest-ancestor-pid)]
        (testing "the leader's group only, never the oldest ancestor or this process"
          (is (= [pid] (sut/group-members {pid pid root pid own pid} pid own)))
          (is (= [] (sut/group-members {pid own} pid own))))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.subprocess.termination-guard-test)
  :leave-this-here)
