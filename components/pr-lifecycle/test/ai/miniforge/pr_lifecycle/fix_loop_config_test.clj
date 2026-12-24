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
(ns ai.miniforge.pr-lifecycle.fix-loop-config-test
  "The fix loop's git commands never run an ext:: remote's command, even
   when the checkout's configuration allows the transport. Real git
   repositories, with origin set to an ext:: URL."
  (:require
   [ai.miniforge.dag-executor.interface :as dag]
   [ai.miniforge.pr-lifecycle.fix-head :as fix-head]
   [ai.miniforge.pr-lifecycle.fix-loop :as fix]
   [ai.miniforge.pr-lifecycle.fix-loop-fixtures :refer [checkout! git!]]
   [ai.miniforge.release-executor.interface :as release]
   [babashka.fs :as fs]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} an-ext-remote-never-runs-test
  (testing "protocol.ext.allow=always and an ext:: origin: the fix loop's git does not run its command"
    (let [{:keys [base dir]} (checkout!)
          script (str (fs/path base "ext.sh"))
          marker (str (fs/path base "ext-ran"))]
      (try
        (spit script (str "#!/bin/sh\ntouch '" marker "'\n"))
        (fs/set-posix-file-permissions script "rwx------")
        (git! dir "config" "protocol.ext.allow" "always")
        (git! dir "remote" "set-url" "origin" (str "ext::" script))
        (is (nil? (fix-head/git-out dir (release/local-git-env) "ls-remote" "origin")))
        (is (not (fs/exists? marker)) "fix-head's git")
        (is (:error (fix-head/remote-tip dir "fix/x")))
        (is (not (fs/exists? marker)) "the tip the fix loop pins first")
        (is (dag/err? (fix/push-fix dir (git! dir "rev-parse" "HEAD") "fix/x")))
        (is (not (fs/exists? marker)) "the fix's push")
        (finally (fs/delete-tree base))))))
