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
(ns ai.miniforge.sandbox-cli.command-test
  (:require
   [ai.miniforge.sandbox-cli.command :as command]
   [clojure.test :refer [deftest is]])
  (:import (java.io ByteArrayInputStream)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} id (random-uuid))

(def ^{:stratum 0} payload (.getBytes "{\"version\":\"1.0\"}" "UTF-8"))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} read-only-never-consumes-input
  (doseq [[args expected] [[["capabilities"] [:capabilities]]
                           [["catalog"] [:catalog]]
                           [["list" "--cursor" "x"] [:list "x"]]
                           [["inspect" "demo"] [:inspect "demo"]]
                           [["status" (str id)] [:status id]]
                           [["events" (str id)] [:events id]]
                           [["activity" "demo"] [:activity "demo"]]]]
    (let [input (ByteArrayInputStream. payload)]
      (is (= expected (command/read-command args input 100)))
      (is (= (alength payload) (.available input))))))

(deftest ^{:stratum 1} read-mutations-once
  (doseq [[args prefix] [[["plan"] [:plan]] [["create"] [:create]]
                         [["cancel" (str id)] [:cancel id]]
                         [["reset" "E"] [:reset "E"]] [["clone" "E"] [:clone "E"]]
                         [["destroy" "E"] [:destroy "E"]] [["exec" "E"] [:exec "E"]]
                         [["write-file" "E"] [:write-file "E"]] [["preview" "E"] [:preview "E"]]
                         [["revoke-preview" "E"] [:revoke-preview "E"]]]]
    (let [input (ByteArrayInputStream. payload)
          request (command/read-command (conj args "--key" "Case_1") input (alength payload))]
      (is (and request (= (conj prefix "Case_1") (pop request))))
      (is (= (vec payload) (vec (peek request))))
      (is (zero? (.available input))))))

(deftest ^{:stratum 1} reject-unknown-or-ambiguous-arguments-before-reading
  (doseq [args [nil [] ["status" "1-2-3-4-5"] ["cancel" "E" "--key" "k"] ["catalog" "extra"]
                ["--url" "https://example.invalid"] ["list" "--cursor" "x" "--cursor" "y"]
                ["plan" "--key" "key" "file"] ["create" "--key" ""] ["reset" "--key" "k"]
                ["destroy" "E" "--key" "x" "--key" "y"] ["exec" "E" "--key" "k" "sh"]
                ["create" "k"] ["plan" "--key" "bad key"] ["read-file" "E"]]]
    (let [input (ByteArrayInputStream. payload)]
      (is (nil? (command/read-command args input 100)))
      (is (= (alength payload) (.available input))))))

(deftest ^{:stratum 1} bound-standard-input
  (let [input (ByteArrayInputStream. payload)]
    (is (nil? (command/read-command ["plan" "--key" "abc"] input 4)))
    (is (= (- (alength payload) 5) (.available input))))
  (is (nil? (command/read-command ["plan" "--key" "abc"] (ByteArrayInputStream. (byte-array 0)) 4))))

(deftest ^{:stratum 1} require-the-watermark-for-event-resumption
  (let [prefix ["events" (str id) "--cursor" "--help"]
        parse #(command/read-command % (ByteArrayInputStream. payload) 100)]
    (is (nil? (parse prefix)))
    (doseq [n ["-1" "00" "9007199254740992" "0.5" "1e2" " 5" "9223372036854775808"]]
      (is (nil? (parse (conj prefix "--after" n)))))
    (doseq [n [0 1 9007199254740991]]
      (is (= [:events id "--help" n] (parse (conj prefix "--after" (str n))))))))
