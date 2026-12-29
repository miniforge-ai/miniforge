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
(ns ai.miniforge.dag-executor.dir-trust-id-integration-test
  "`dir-trust/process-uid` runs its id program with an empty environment
   and stops one that has not exited within `id-timeout-ms` (N11-delta-2
   §5.8.4 item 5), shown with stand-in programs in a directory each test
   makes and removes."
  (:require
   [ai.miniforge.dag-executor.protocols.impl.runtime.oci-cli.dir-trust :as dir-trust]
   [clojure.test :refer [deftest is testing]])
  (:import
   (java.nio.file Files Path)
   (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} stand-in-id
  "An owner-only executable `id` under `dir` that runs the shell `body`."
  [^Path dir body]
  (let [f (.resolve dir "id")]
    (spit (.toFile f) (str "#!/bin/sh\n" body "\n"))
    (Files/setAttribute f "unix:mode" (int 0700) dir-trust/no-follow)
    (str f)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} with-stand-in-id
  "Calls `f` with `dir-trust/id-program` set to a stand-in that runs
   `body`, in a new directory that is removed afterwards."
  [body f]
  (let [dir (Files/createTempDirectory "dir-trust-id-" (make-array FileAttribute 0))]
    (try
      (with-redefs [dir-trust/id-program (stand-in-id dir body)]
        (f))
      (finally
        (Files/deleteIfExists (.resolve ^Path dir "id"))
        (Files/deleteIfExists dir)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-the-id-program-runs-with-an-empty-environment-and-a-bound
  (testing "given an id program that prints 1 when HOME is set → 0: it runs with an empty environment"
    (with-stand-in-id "[ -z \"${HOME+x}\" ] && echo 0 || echo 1"
      #(is (= 0 (dir-trust/process-uid)))))
  (testing "given an id program that does not exit within the bound → no uid"
    (with-stand-in-id "exec /usr/bin/tail -f /dev/null"
      #(with-redefs [dir-trust/id-timeout-ms 50]
         (is (nil? (dir-trust/process-uid)))))))
