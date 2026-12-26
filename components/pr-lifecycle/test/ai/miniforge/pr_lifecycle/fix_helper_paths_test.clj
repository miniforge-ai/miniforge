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
(ns ai.miniforge.pr-lifecycle.fix-helper-paths-test
  "Whether a path leads into the worktree or a git dir, through each hop
   of its link chain. Files in a temp layout stand in for the worktree
   and its git dirs."
  (:require
   [ai.miniforge.pr-lifecycle.fix-helper-paths :as sut]
   [babashka.fs :as fs]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} layout!
  "A temp directory, returned as a string, holding the worktree repo/ with
   repo/.git/HEAD and repo/scripts/x, a git dir gitdir/hooks/x, a sibling
   repo-other/x, PATH programs bin/tool and bin/git-lfs, an exec path
   exec/git-credential-osxkeychain, opt/gh, and wt-link, a link to repo.
   Every file is executable by its owner."
  []
  (let [base (str (fs/create-temp-dir {:prefix "fix-helper-paths-"}))]
    (doseq [rel ["repo/.git/HEAD" "repo/scripts/x" "gitdir/hooks/x" "repo-other/x"
                 "bin/tool" "bin/git-lfs" "exec/git-credential-osxkeychain" "opt/gh"]
            :let [f (io/file base rel)]]
      (io/make-parents f)
      (spit f "")
      (.setExecutable f true))
    (fs/create-sym-link (fs/path base "wt-link") (fs/path base "repo"))
    base))

(defn- ^{:stratum 0} link!
  "A symbolic link base/`from` to `target`, its directory made first."
  [base from target]
  (fs/create-dirs (fs/parent (fs/path base from)))
  (fs/create-sym-link (fs/path base from) (fs/path target)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-a-link-chain-is-followed-hop-by-hop
  (testing "given a two-hop chain, a relative link and a `..` after a link → each hop and the target are passed through; given a loop, a link to no file or more links than the limit → nil"
    (let [base (layout!)
          rb (sut/real-path base)
          walk #(set (map str (sut/followed-paths %1 (str rb "/" %2))))]
      (try
        (link! rb "repo/shim" (str rb "/opt/gh"))
        (link! rb "chain/helper" (str rb "/repo/shim"))
        (link! rb "rel" "repo/shim")
        (link! rb "far/d" (str rb "/opt"))
        (link! rb "loop" (str rb "/loop"))
        (link! rb "dangling" (str rb "/nowhere/x"))
        (is (every? (walk 40 "chain/helper") (map #(str rb %) ["/chain/helper" "/repo/shim" "/opt/gh"])))
        (is (contains? (walk 40 "rel") (str rb "/repo/shim")))
        (is (contains? (walk 40 "far/d/../repo/scripts/x") (str rb "/repo/scripts/x")))
        (is (some? (sut/followed-paths 2 (str rb "/chain/helper"))))
        (doseq [[n p] [[40 "loop"] [40 "dangling"] [1 "chain/helper"]]]
          (is (nil? (sut/followed-paths n (str rb "/" p))) p))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} test-a-path-is-inside-by-where-it-is-written
  (testing "given a path in the worktree or a git dir, also one not there yet or reached through a link, a link either way between them and outside, a relative path, a `..`, a loop or a link to no file → inside; given a file outside, a sibling sharing the worktree's name as a prefix, a chain that stays outside → not"
    (let [base (layout!)
          at #(str base "/" %)
          c {:roots (mapv #(sut/real-path (at %)) ["repo" "repo/.git" "gitdir"]) :max-links 40}]
      (try
        (link! base "link" (at "repo/scripts/x"))
        (link! base "repo/bin/x" (at "opt/gh"))
        (link! base "repo/shim" (at "opt/gh"))
        (link! base "chain/helper" (at "repo/shim"))
        (link! base "hop1" (at "hop2"))
        (link! base "hop2" (at "opt/gh"))
        (link! base "loop" (at "loop"))
        (link! base "dangling" (at "nowhere/x"))
        (doseq [p (concat (map at ["repo" "repo/scripts/x" "gitdir/hooks/x" "repo/missing" "wt-link/scripts/x"
                                   "link" "repo/bin/x" "chain/helper" "opt/../opt/gh" "loop" "dangling"])
                          ["repo/scripts/x" ""])]
          (is (sut/inside? c p) p))
        (doseq [p (map at ["opt/gh" "repo-other/x" "hop1" "bin"])]
          (is (not (sut/inside? c p)) p))
        (finally (fs/delete-tree base))))))
