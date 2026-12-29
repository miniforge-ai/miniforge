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
  "Which file a bare name runs, found as git finds it, and when the
   worktree or a git dir could change that file. Files in a temp layout
   stand in for PATH, git's exec path, the worktree and its git dirs."
  (:require
   [ai.miniforge.pr-lifecycle.fix-helper-paths :as sut]
   [babashka.fs :as fs]
   [clojure.java.io :as io]
   [clojure.string :as str]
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

(defn- ^{:stratum 0} ctx
  "The context of base/`worktree`, with git dirs repo/.git and gitdir,
   PATH the directories `dirs` under base, exec path base/exec and a link
   limit of 40."
  [base worktree & dirs]
  (sut/context (str base "/" worktree) [(str base "/repo/.git") (str base "/gitdir")]
    {"PATH" (str/join ":" (map #(str base "/" %) dirs))} (str base "/exec") 40))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-git-reads-the-owner-execute-bit
  (testing "given a file without, then with, its owner execute bit, and a missing file → owner-executable only with the bit"
    (let [base (layout!)
          f (io/file base "plain")]
      (try
        (spit f "")
        (is (not (sut/owner-executable? f)))
        (.setExecutable f true)
        (is (sut/owner-executable? f))
        (is (not (sut/owner-executable? (io/file base "missing"))))
        (finally (fs/delete-tree base))))))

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

(deftest ^{:stratum 1} test-the-file-system-root-as-a-root-holds-every-path
  (testing "given the worktree or a git dir at / → / and every path below it inside, PATH and the exec path unsafe; given a root /a → /ab is not below it"
    (let [base (layout!)
          at #(str base "/" %)
          c {:roots ["/"] :max-links 40}]
      (try
        (is (sut/under? ["/"] "/tmp/tool"))
        (is (not (sut/under? ["/a"] "/ab")))
        (doseq [p ["/" (at "opt/gh") (at "bin/tool")]]
          (is (sut/inside? c p) p))
        (let [ctx (sut/context "/" [(at "repo/.git")] {"PATH" (at "bin")} (at "exec") 40)]
          (is (and (:unsafe-path? ctx) (:unsafe-exec-path? ctx)))
          (is (nil? (sut/program-path ctx "tool"))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} test-a-name-resolves-as-git-finds-it
  (testing "given a name on the exec path and PATH, on PATH only, in an earlier PATH directory, behind a directory or a file without execute bits, or as a link to a file outside → the first file git runs, as found and as its real path; given no such file or a name with a / → none"
    (let [base (layout!)
          at #(str base "/" %)
          found #(hash-map :program/path (at %) :program/real-path (sut/real-path (at %2)))]
      (try
        (run! #(fs/create-dirs (at %)) ["first" "skipped" "dirs/tool" "bin/sub"])
        (spit (at "skipped/tool") "")
        (doseq [f ["first/tool" "bin/git-credential-osxkeychain" "bin/sub/tool"]]
          (spit (at f) "")
          (.setExecutable (io/file (at f)) true))
        (link! base "lnk/gh" (at "opt/gh"))
        (doseq [[c n want] [[(ctx base "repo" "bin") "git-credential-osxkeychain"
                             (found "exec/git-credential-osxkeychain" "exec/git-credential-osxkeychain")]
                            [(ctx base "repo" "bin") "tool" (found "bin/tool" "bin/tool")]
                            [(ctx base "repo" "first" "bin") "tool" (found "first/tool" "first/tool")]
                            [(ctx base "repo" "skipped" "dirs" "bin") "tool" (found "bin/tool" "bin/tool")]
                            [(ctx base "repo" "lnk") "gh" (found "lnk/gh" "opt/gh")]
                            [(ctx base "repo" "bin") "nosuch" nil]
                            [(ctx base "repo" "bin") "sub/tool" nil]]]
          (is (= want (sut/program-path c n)) n))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} test-an-entry-the-worktree-could-change-refuses-the-name
  (testing "given the file found, or an entry ahead of it that either lookup skips, leading into the worktree, also when the worktree is reached through a link; given lookups by the shell and git that pick different files; given such an entry after the file found → none"
    (let [base (layout!)
          at #(str base "/" %)]
      (try
        (spit (at "repo/plain") "")
        (link! base "linked/tool" (at "repo/scripts/x"))
        (link! base "ahead/tool" (at "repo/later"))
        (link! base "plain/tool" (at "repo/plain"))
        (fs/create-dirs (at "first"))
        (spit (at "first/git-lfs") "")
        (.setExecutable (io/file (at "first/git-lfs")) true)
        (doseq [[c n] [[(ctx base "repo" "linked") "tool"]
                       [(ctx base "wt-link" "linked") "tool"]
                       [(ctx base "repo" "ahead" "bin") "tool"]
                       [(ctx base "repo" "plain" "bin") "tool"]]]
          (is (nil? (sut/program-path c n)) (pr-str (:path c))))
        (is (nil? (sut/program-path (ctx base "repo" "bin" "linked") "tool")))
        (link! base "exec/tool" (at "repo/scripts/x"))
        (is (nil? (sut/program-path (ctx base "repo" "bin") "tool")))
        (with-redefs [sut/owner-executable? #(not (str/starts-with? (str %) (at "first")))]
          (is (nil? (sut/program-path (ctx base "repo" "first" "bin") "git-lfs"))))
        (finally (fs/delete-tree base))))))

(deftest ^{:stratum 1} test-an-unsafe-path-or-exec-path-refuses-every-name
  (testing "given an empty, relative or missing PATH entry, or one in the worktree or a git dir, also not there yet or through a link to the worktree; given an exec path in the worktree, empty, unknown, or holding a : that starts another PATH entry; given a git dir that is relative or does not exist; given the worktree reached through a link and PATH in it → unsafe, and no name resolves; given PATH and the exec path outside → safe"
    (let [base (layout!)
          at #(str base "/" %)
          git-dirs [(at "repo/.git") (at "gitdir")]
          of #(sut/context (at "repo") git-dirs %1 %2 40)]
      (try
        (doseq [env [{"PATH" (str (at "bin") ":")} {"PATH" (str "bin:" (at "bin"))} {}
                     {"PATH" (str (at "repo/missing-bin") ":" (at "bin"))}
                     {"PATH" (str (at "gitdir/hooks") ":" (at "bin"))}
                     {"PATH" (str (at "wt-link/scripts") ":" (at "bin"))}]
                :let [c (of env (at "exec"))]]
          (is (:unsafe-path? c) (pr-str env))
          (is (nil? (sut/program-path c "tool")) (pr-str env)))
        (doseq [exec-path [(at "repo/missing-exec") "" nil (str (at "exec") ":rel") (str (at "exec") ":" (at "bin"))]
                :let [c (of {"PATH" (at "bin")} exec-path)]]
          (is (:unsafe-exec-path? c) (pr-str exec-path))
          (is (nil? (sut/program-path c "tool")) (pr-str exec-path)))
        (doseq [dirs [["."] [(at "missing-gitdir")]]
                :let [c (sut/context (at "repo") dirs {"PATH" (at "bin")} (at "exec") 40)]]
          (is (and (:unsafe-path? c) (:unsafe-exec-path? c)) (pr-str dirs))
          (is (nil? (sut/program-path c "tool")) (pr-str dirs)))
        (is (:unsafe-path? (sut/context (at "wt-link") git-dirs {"PATH" (str (at "repo/scripts") ":" (at "bin"))}
                             (at "exec") 40)))
        (let [c (of {"PATH" (at "bin")} (at "exec"))]
          (is (not (or (:unsafe-path? c) (:unsafe-exec-path? c))))
          (is (some? (sut/program-path c "tool"))))
        (finally (fs/delete-tree base))))))
