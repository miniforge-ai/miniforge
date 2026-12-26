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
   only and evicts the truncated ones, so `context_read` reads a truncated
   file from disk, even one an earlier phase cached cut. Starting a session
   takes over 100 ms, so this runs with the integration tests."
  (:require
   [ai.miniforge.agent.artifact-session :as session]
   [ai.miniforge.agent.implementer.session :as impl-session]
   [ai.miniforge.llm.interface :as llm]
   [ai.miniforge.mcp-context-server.context-cache :as cache]
   [babashka.fs :as fs]
   [clojure.edn :as edn]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} invoke-with-files!
  "Run `invoke-implementer-session` on session `s` with `existing-files`,
   against a stubbed model."
  [s existing-files]
  (with-redefs [session/cursor-allowlist-refusal (constantly nil)
                llm/chat (fn [& _] {:success true :content ""})]
    (impl-session/invoke-implementer-session s nil "p" "s" {} {} nil existing-files nil)))

(defn- ^{:stratum 0} seeded-cache
  "The context cache file session `s` wrote, read back."
  [s]
  (edn/read-string (slurp (str (:dir s) "/context-cache.edn"))))

(defn- ^{:stratum 0} persist-cut-body!
  "Write `whole` to `path` under `root`, and the cross-phase cache holding
   only `cut` for it at the file's own mtime, in the shape
   `context-cache/save-cache!` writes: what a phase that cached a
   truncated body leaves, not stale while the file is unchanged."
  [root path whole cut]
  (let [f      (fs/file root path)
        stored (fs/file root ".miniforge" "context-cache.edn")]
    (fs/create-dirs (fs/parent f))
    (spit f whole)
    (fs/create-dirs (fs/parent stored))
    (spit stored (pr-str {:files {path cut} :mtimes {path (.lastModified f)}}))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-the-session-cache-holds-only-whole-bodies
  (testing "given a whole file and a truncated one → the whole one is cached and the other evicted"
    (let [s (session/create-session! {})]
      (try
        (invoke-with-files! s [{:path "src/whole.clj" :content "whole"}
                               {:path "src/cut.clj" :content "cut" :truncated? true}])
        (is (= {:files {"src/whole.clj" "whole"} :evict ["src/cut.clj"]} (seeded-cache s)))
        (finally (fs/delete-tree (:dir s))))))
  (testing "given only truncated files → a cache with no bodies that evicts them"
    (let [s (session/create-session! {})]
      (try
        (invoke-with-files! s [{:path "src/cut.clj" :content "cut" :truncated? true}])
        (is (= {:files {} :evict ["src/cut.clj"]} (seeded-cache s)))
        (finally (fs/delete-tree (:dir s)))))))

(deftest ^{:stratum 1} test-a-body-an-earlier-phase-cached-cut-is-read-whole
  (testing "given a cut body an earlier phase persisted for an unchanged file → context_read gives the whole file"
    (let [root (str (fs/create-temp-dir))
          s    (session/create-session! {})
          [path whole cut] ["src/cut.clj" "head\ntail" "head"]]
      (try
        (persist-cut-body! root path whole cut)
        (invoke-with-files! s [{:path path :content cut :truncated? true}])
        (cache/load-cache! (:dir s) root)
        (is (= whole (get-in (cache/handle-context-read {"path" path}) [:content 0 :text])))
        (finally
          (cache/reset-state!)
          (fs/delete-tree root)
          (fs/delete-tree (:dir s)))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (clojure.test/run-tests)
  :leave-this-here)
