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
(ns ai.miniforge.agent.implementer-session-cache-integration-test
  "The implementer's session seeds the context cache with whole bodies
   only, so `context_read` reads a truncated file from disk. Starting a
   session takes over 100 ms, so this runs with the integration tests."
  (:require
   [ai.miniforge.agent.artifact-session :as session]
   [ai.miniforge.agent.implementer.session :as impl-session]
   [ai.miniforge.llm.interface :as llm]
   [babashka.fs :as fs]
   [clojure.edn :as edn]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} test-the-session-cache-holds-only-whole-bodies
  (testing "given a whole file and a truncated one → only the whole one is cached, so context_read reads the other from disk"
    (let [s (session/create-session! {})]
      (try
        (with-redefs [session/cursor-allowlist-refusal (constantly nil)
                      llm/chat (fn [& _] {:success true :content ""})]
          (impl-session/invoke-implementer-session
           s nil "p" "s" {} {} nil
           [{:path "src/whole.clj" :content "whole"}
            {:path "src/cut.clj" :content "cut" :truncated? true}]
           nil))
        (is (= {"src/whole.clj" "whole"}
               (:files (edn/read-string (slurp (str (:dir s) "/context-cache.edn"))))))
        (finally (fs/delete-tree (:dir s))))))
  (testing "given only truncated files → no cache file"
    (let [s (session/create-session! {})]
      (try
        (with-redefs [session/cursor-allowlist-refusal (constantly nil)
                      llm/chat (fn [& _] {:success true :content ""})]
          (impl-session/invoke-implementer-session
           s nil "p" "s" {} {} nil [{:path "src/cut.clj" :content "cut" :truncated? true}] nil))
        (is (not (fs/exists? (str (:dir s) "/context-cache.edn"))))
        (finally (fs/delete-tree (:dir s)))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
