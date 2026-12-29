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
(ns ai.miniforge.release-executor.config-listing-test
  "`config-listing/repository-config-keys`: the keys of the repository's
   own config, from one listing."
  (:require
   [ai.miniforge.release-executor.config-listing :as config-listing]
   [ai.miniforge.release-executor.git :as git]
   [ai.miniforge.release-executor.shell :as shell]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-the-listing-holds-the-repository-s-own-keys
  (let [out (str "global\u0000filter.g.clean\u0000local\u0000filter.l.clean\u0000"
                 "worktree\u0000merge.w.driver\u0000system\u0000core.pager\u0000command\u0000hook.c.command\u0000")]
    (with-redefs [shell/run-bounded (constantly {:exit 0 :out out})]
      (testing "given keys in every scope → the local and worktree ones, in order"
        (is (= {:success? true :config/keys ["filter.l.clean" "merge.w.driver"]}
               (config-listing/repository-config-keys "/r" []))))
      (testing "given the same listing → config-hooks-failure finds no hook key"
        (is (nil? (git/config-hooks-failure "/r" [])))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests 'ai.miniforge.release-executor.config-listing-test)
  :leave-this-here)
