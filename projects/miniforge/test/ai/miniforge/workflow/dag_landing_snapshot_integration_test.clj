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
(ns ai.miniforge.workflow.dag-landing-snapshot-integration-test
  "A landing's snapshot puts back a link whose target is not UTF-8, byte
   for byte. Here, not in the workflow component: the test runs /bin/sh
   to make the link and read its target, as a Java string cannot hold
   bytes that are not UTF-8."
  (:require
   [ai.miniforge.workflow.dag-landing-snapshot :as sut]
   [babashka.fs :as fs]
   [clojure.java.shell :as shell]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} sh-in
  "What /bin/sh, run in ROOT, gives for SCRIPT: `{:exit :out :err}`."
  [root script]
  (shell/sh "/bin/sh" "-c" script :dir (str root)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-link-target-that-is-not-utf-8-comes-back-byte-for-byte
  (testing "given a link whose target holds byte 0xff, which is not UTF-8, re-pointed by a
            landing → the restore writes back the same target bytes"
    (let [root (fs/create-temp-dir {:prefix "dag-landing-link-"})]
      (try
        (is (zero? (:exit (sh-in root "ln -s \"$(printf 'a\\377b')\" link"))))
        (let [before (sut/snapshot root ["link"])]
          (fs/delete (fs/path root "link"))
          (fs/create-sym-link (fs/path root "link") "kept.txt")
          (is (= :link (get-in before ["link" :kind])))
          (is (= [] (sut/restore! root before)))
          (is (= ["61" "ff" "62" "0a"]
                 (str/split (str/trim (:out (sh-in root "readlink link | od -An -tx1"))) #"\s+"))))
        (finally (fs/delete-tree root))))))

(comment ::dag-landing-snapshot-integration-test)
