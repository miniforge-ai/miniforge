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
(ns ai.miniforge.gate.stale-references-test
  "Tests for the contract-drift gate: token extraction, removal
   semantics, and the end-to-end check against a real temp git repo —
   the trap-bench shape (producer renamed, untested consumer stale) is
   the fixture, per feedback: fixtures match the real producer's output."
  (:require [clojure.java.shell :as shell]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [ai.miniforge.gate.stale-references :as stale])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} temp-git-repo
  "Init a git repo with `files` ({path content}) committed at HEAD.
   Returns the repo dir as a string."
  [files]
  (let [dir (str (Files/createTempDirectory "stale-ref-test" (make-array FileAttribute 0)))]
    (shell/sh "git" "-C" dir "init" "-q")
    (shell/sh "git" "-C" dir "config" "user.email" "test@test")
    (shell/sh "git" "-C" dir "config" "user.name" "test")
    ;; A signing agent that is locked or absent fails the fixture commit,
    ;; and the gate then reads an empty HEAD and passes vacuously.
    (shell/sh "git" "-C" dir "config" "commit.gpgsign" "false")
    (doseq [[path content] files]
      (let [f (java.io.File. dir path)]
        (.mkdirs (.getParentFile f))
        (spit f content)))
    (shell/sh "git" "-C" dir "add" "-A")
    (shell/sh "git" "-C" dir "commit" "-q" "-m" "base")
    dir))

(defn ^{:stratum 0} head-sha
  "The commit `dir`'s HEAD names."
  [dir]
  (str/trim (:out (shell/sh "git" "-C" dir "rev-parse" "HEAD"))))

(defn ^{:stratum 0} persist-attempt!
  "Write `files` ({path content}) into `dir` and commit them, as the
   implement phase's boundary persistence commits an attempt's work."
  [dir files]
  (doseq [[path content] files]
    (spit (str dir "/" path) content))
  (shell/sh "git" "-C" dir "add" "-A")
  (shell/sh "git" "-C" dir "commit" "-q" "-m" "implement phase completed"))

(def ^{:stratum 0} prose-keyword-src
  "A producer whose comment names two keywords as `:completed/:failed`,
   as workflow_runner.clj's does: prose, not keyword literals."
  (str "(ns a.b)\n"
       ";; happy path below marks :completed/:failed after drain;\n"
       "(defn f [] {:status :running})"))

(def ^{:stratum 0} repeated-occurrences
  "How many times a fixture repeats one prose line: enough that a scan
   per occurrence, rather than per distinct candidate, shows in the count."
  50)

(deftest ^{:stratum 0} content-tokens-extracts-keywords-and-def-names
  (let [tokens (stale/content-tokens
                "(defn read-ledger [x]\n  {:entries [] :skipped 0 :a 1})\n(def ^{:stratum 0} ledger-filename \"f\")")]
    (is (contains? tokens ":skipped"))
    (is (contains? tokens ":entries"))
    (is (contains? tokens "read-ledger"))
    (is (contains? tokens "ledger-filename"))
    (is (contains? tokens ":a")
        "extraction keeps short tokens; removed-tokens filters length")))

(deftest ^{:stratum 0} content-tokens-are-whole-tokens
  (testing "a keyword-shaped match after a token constituent is not extracted"
    (let [tokens (stale/content-tokens ";; marks :completed/:failed, x.:dotted, foo-:dashed")]
      (is (not (contains? tokens ":completed/")))
      (is (not (contains? tokens ":completed")))
      (is (not (contains? tokens ":failed")))
      (is (not (contains? tokens ":dotted")))
      (is (not (contains? tokens ":dashed")))))
  (testing "a namespaced keyword whose name is `/` keeps its trailing slash"
    (is (contains? (stale/content-tokens "(get ops :math//)") ":math//")))
  (testing "the same keyword elsewhere as a whole token is still extracted"
    (is (contains? (stale/content-tokens ";; :completed/:failed\n(= s :failed)")
                   ":failed")))
  (testing "every extracted token is present as a whole token in its content"
    (doseq [content ["(defn read-ledger [x] {:entries [] :skipped 0})"
                     ";; marks :completed/:failed after drain"
                     "{:a/b 1 :c.d 2 :e-f? 3} ; see x/:g and :h."]
            token (stale/content-tokens content)]
      (is (stale/token-present? content token)
          (str token " is extracted from but not present in " (pr-str content))))))

(deftest ^{:stratum 0} token-present?-boundaries
  (is (true? (stale/token-present? "(get r :skipped 0)" ":skipped")))
  (is (false? (stale/token-present? "(get r :skipped 0)" ":skip")))
  (is (false? (stale/token-present? "read-ledger-fast" "read-ledger")))
  (is (true? (stale/token-present? "(read-ledger x)" "read-ledger"))))

(deftest ^{:stratum 0} token-referenced?-reads-whole-tokens-and-aliases
  (testing "given an alias-qualified def name → it is referenced"
    (is (true? (stale/token-referenced? "(p/read-ledger)" "read-ledger"))))
  (testing "given a longer def name that starts with the token → it is not"
    (is (false? (stale/token-referenced? "(p/read-ledger-fast)" "read-ledger"))))
  (testing "given a var-quoted qualified def name → it is referenced"
    (is (true? (stale/token-referenced? "(with-redefs [#'p/read-ledger f])" "read-ledger"))))
  (testing "given a qualified def name after a comma or a closing delimiter → it is referenced"
    (is (true? (stale/token-referenced? "[identity,p/read-ledger]" "read-ledger")))
    (is (true? (stale/token-referenced? "[(identity)p/read-ledger]" "read-ledger"))))
  (testing "given an alias with symbol characters past letters → it is referenced"
    (is (true? (stale/token-referenced? "(p$/read-ledger)" "read-ledger")))
    (is (true? (stale/token-referenced? "(p'/read-ledger)" "read-ledger")))
    (is (true? (stale/token-referenced? "(ledger.v2&x/read-ledger)" "read-ledger"))))
  (testing "given a quoted qualified def name, or a namespace with ' or # inside → it is referenced"
    (is (true? (stale/token-referenced? "(require 'p/read-ledger)" "read-ledger")))
    (is (true? (stale/token-referenced? "(ledger'v2/read-ledger)" "read-ledger")))
    (is (true? (stale/token-referenced? "(ledger#v2/read-ledger)" "read-ledger"))))
  (testing "given a keyword named like the def → it is not"
    (is (false? (stale/token-referenced? "(get r :ledger/read-ledger)" "read-ledger")))
    (is (false? (stale/token-referenced? "(get r :ledger'v2/read-ledger)" "read-ledger")))
    (is (false? (stale/token-referenced? "(get r :ledger#v2/read-ledger)" "read-ledger"))))
  (testing "given the def name as a qualifier → it is not"
    (is (false? (stale/token-referenced? "(read-ledger/other)" "read-ledger"))))
  (testing "given a keyword whose name extends the token → it is not"
    (is (false? (stale/token-referenced? "(get r :ledger/skipped)" ":ledger/skip"))))
  (testing "given the keyword itself → it is referenced"
    (is (true? (stale/token-referenced? "(get r :ledger/skip)" ":ledger/skip")))))

(deftest ^{:stratum 0} read-only-keywords-and-required-names
  (testing "given a keyword only called → read-only; built, looked up or absent → not"
    (is (= #{":branch" ":data"} (stale/read-only-keywords "(:branch (:data r))")))
    (is (= #{":data"} (stale/read-only-keywords "#(:data %)")))
    (is (= #{":data-x"} (stale/read-only-keywords "(:data-x r) (get r :data) {:data 1}")))
    (is (= #{} (stale/read-only-keywords "(read-ledger)"))))
  (testing "given a keyword called after reader whitespace, in any reader branch, or built only in a comment body → still only called"
    (is (= #{":data"} (stale/read-only-keywords "( :data r)\n(,\n :data q)")))
    (is (= #{":data"} (stale/read-only-keywords "#?(:bb (:data r) :clj (:data q))")))
    (is (= #{":data"} (stale/read-only-keywords "[#?@(:clj [(:data r)])]")))
    (is (= #{":data"} (stale/read-only-keywords "(:data r) (comment {:data 1})"))))
  (testing "given a keyword quoted, syntax-quoted, a case constant, in metadata, a comment body, another reader branch or a splice → not"
    (doseq [content ["(defn read-ledger [] '(:skipped))" "(defn f [] `(:skipped))"
                     "(defn f [s] (case s (:skipped :ignored) :ok :err))" "(case s #?@(:clj [1 :one]) (:skipped :i) :s :e)"
                     "^{:skipped true} (defn f [r] (:skipped r))" "#?(:bb (:skipped r) :clj {:skipped 1})" "(comment (:skipped r))"
                     "(:skipped r) (hash-map #?@(:clj (:skipped 0)))" "(:skipped r) {#?@(:clj [:skipped 0])}"]]
      (is (not (contains? (stale/read-only-keywords content) ":skipped")) content)))
  (testing "given a keyword auto-resolved through the ns form → one keyword with its explicit spelling"
    (is (= #{":require" ":p/w"} (stale/read-only-keywords "(ns p (:require [a.s :as s]))\n[::s/t (:a.s/t o) ::u (:p/u o) (:p/w o)]")))
    (is (= #{} (stale/read-only-keywords "(ns p)\n[::q/t (:data o)]")) "an alias the ns form does not bind"))
  (testing "given a call in a case expression, result or default → still only called"
    (is (= #{":a" ":b" ":c"} (stale/read-only-keywords "(case (:a r) 1 (:b r) (:c r))"))))
  (testing "given content that cannot be read → none"
    (is (= #{} (stale/read-only-keywords "(:data r"))))
  (testing "given a family → a dotted one also opens a prefix list; an undotted one would open calls"
    (is (= ["[a.b" "'a.b" "(a.b"] (stale/import-needles "a.b")))
    (is (= ["[producer" "'producer"] (stale/import-needles "producer"))))
  (testing "given an ns form → the namespaces it requires, prefix lists and vectors expanded"
    (is (= #{"a.b" "c.d" "c.e" "f.g" "h.i" "h.j"}
           (stale/required-names "(ns x \"doc\" (:require [a.b :as b], (c [d :as d] e) f.g [h [i :as i] j]))")))
    (is (= #{"a.b.c" "d"} (stale/required-names "(ns x (:require [a.b.c :as c] [d]))"))))
  (testing "given a require discarded, commented, called at run time or quoted as data → none"
    (is (= #{} (stale/required-names
                (str "(ns x #_(:require [a.b]))\n;; (:require [c.d])\n"
                     "(require 'e.f)\n(def r 'g.h)\n(comment (require 'i.j))")))))
  (testing "given content edamame cannot read, or no ns form → none"
    (is (= #{} (stale/required-names "(ns x (:require [a.b]")))
    (is (= #{} (stale/required-names "(ns ^{:re #\"[\"} x (:require [a.b]))")))
    (is (= #{} (stale/required-names "{:requires ([a.b :as c])}")))))

(def ^{:stratum 0} trap-ledger
  "The ledger whose :skipped the trap-bench renames."
  "components/c/src/ai/m/c/ledger.clj")

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} ledger-trap-files
  "The trap-bench repo under `ledger-head` (the ledger's ns form): the
   ledger returns :skipped, a bb.edn task reads it through a binding, and
   a sibling report uses :skipped in another sense."
  [ledger-head]
  {trap-ledger (str ledger-head "(defn read-ledger [] {:entries [] :skipped 0})")
   "components/c/src/ai/m/c/report.clj" "(ns ai.m.c.report)\n(defn header [n] {:skipped n})"
   "bb.edn" "{:tasks {r {:requires ([ai.m.c.interface :as c]) :task (:skipped (c/read-ledger))}}}"})

(defn ^{:stratum 1} renamed-ledger
  [ledger-head]
  {trap-ledger (str ledger-head "(defn read-ledger [] {:entries [] :torn-lines 0})")})

(defn ^{:stratum 1} check-after
  "Commit `base-files` ({path content}) to a temp repo, write `changed`
   over them (nil content deletes the path), and run the gate on that
   change."
  [base-files changed]
  (let [dir (temp-git-repo base-files)]
    (doseq [[path content] changed]
      (let [f (java.io.File. dir path)]
        (.mkdirs (.getParentFile f))
        (if content (spit f content) (.delete f))))
    (stale/check-stale-references
     {:code/files (mapv (fn [[path content]]
                          {:path path :content content
                           :action (cond (nil? content) :delete
                                         (contains? base-files path) :modify
                                         :else :create)})
                        changed)}
     {:execution/worktree-path dir})))

(deftest ^{:stratum 1} removed-tokens-semantics
  (testing "a token absent from every after-content is removed"
    (is (= [":skipped"]
           (stale/removed-tokens ["{:entries [] :skipped 0}"]
                                 ["{:entries [] :torn-lines 0}"]))))
  (testing "a token that MOVED to another changed file is not removed"
    (is (= []
           (stale/removed-tokens ["{:skipped 0}"]
                                 ["{}" "(get m :skipped)"]))))
  (testing "boundary-anchored presence: :skip is removed even though
            :skipped survives in the after-content"
    (is (= [":skip"]
           (stale/removed-tokens ["{:skip 1 :skipped 0}"]
                                 ["{:skipped 0}"]))))
  (testing "short tokens are filtered"
    (is (= []
           (stale/removed-tokens ["{:a 1}"] ["{}"]))))
  (testing "unchanged content removes nothing, even where a keyword-shaped
            match is not a whole token"
    (is (= [] (stale/removed-tokens [prose-keyword-src] [prose-keyword-src]))))
  (testing "a removed keyword whose name is `/` is reported"
    (is (= [":math//"]
           (stale/removed-tokens ["{:math// 1 :keep 2}"] ["{:keep 2}"]))))
  (testing "rewording that comment removes no keyword: `:completed/` is
            not a keyword"
    (is (= [] (stale/removed-tokens [prose-keyword-src]
                                    [(str/replace prose-keyword-src
                                                  ":completed/:failed"
                                                  "the terminal status")])))))

(deftest ^{:stratum 1} content-tokens-scans-each-distinct-candidate-once
  (let [scanned (atom [])
        present? stale/token-present?
        content (str/join "\n" (repeat repeated-occurrences prose-keyword-src))]
    (with-redefs [stale/token-present? (fn [blob token]
                                         (swap! scanned conj token)
                                         (present? blob token))]
      (stale/content-tokens content))
    (is (seq @scanned))
    (is (= (count (distinct @scanned)) (count @scanned)))))

(deftest ^{:stratum 1} check-guards
  (testing "no changed files -> pass, no warnings"
    (is (= {:passed? true}
           (stale/check-stale-references {} {:execution/worktree-path "/tmp"}))))
  (testing "no worktree -> fail-open with a warning"
    (let [r (stale/check-stale-references
             {:code/files [{:path "a.clj" :content "x" :action :modify}]} {})]
      (is (true? (:passed? r)))
      (is (= :stale-references-skipped (-> r :warnings first :type)))))
  (testing "worktree is not a git repo -> fail-open with the
            git-unavailable warning"
    (let [dir (str (Files/createTempDirectory "stale-ref-nogit" (make-array FileAttribute 0)))
          r (stale/check-stale-references
             {:code/files [{:path "a.clj" :content "x" :action :modify}]}
             {:execution/worktree-path dir})]
      (is (true? (:passed? r)))
      (is (str/includes? (-> r :warnings first :message) "git unavailable"))))
  (testing "no readable after-content -> fail-open with the no-content
            warning"
    (let [dir (temp-git-repo {"a.clj" "(ns a)"})
          r (stale/check-stale-references
             {:code/file-paths ["missing.clj"]}
             {:execution/worktree-path dir})]
      (is (true? (:passed? r)))
      (is (str/includes? (-> r :warnings first :message) "no readable after-content")))))

(deftest ^{:stratum 1} check-fails-on-stale-consumer
  (testing "the trap-bench shape: producer renames a key, an uncommitted
            consumer elsewhere still reads the old one"
    (let [producer "src/producer.clj"
          consumer "tasks/report.clj"
          dir (temp-git-repo
               {producer "(ns producer)\n(defn read-ledger [] {:entries [] :skipped 0})"
                consumer "(ns report (:require [producer :as p]))\n(defn skipped-count [r] (get (p/read-ledger) :skipped 0))"})
          new-producer "(ns producer)\n(defn read-ledger [] {:entries [] :torn-lines 0})"
          _ (spit (str dir "/" producer) new-producer)
          result (stale/check-stale-references
                  {:code/files [{:path producer :content new-producer :action :modify}]}
                  {:execution/worktree-path dir})]
      (is (false? (:passed? result)))
      (is (= [":skipped"] (mapv :token (:errors result))))
      (is (= [[consumer]] (mapv :files (:errors result)))))))

(deftest ^{:stratum 1} check-ignores-consumers-of-a-longer-keyword
  (testing "given a removed namespaced keyword → a file using only a longer
            keyword it prefixes is not listed"
    (let [producer "src/producer.clj"
          dir (temp-git-repo
               {producer "(ns producer)\n(defn read-ledger [] {:ledger/skip 0})"
                "tasks/longer.clj" "(ns longer)\n(get {} :ledger/skipped)"
                "tasks/exact.clj" "(ns exact)\n(get {} :ledger/skip)"})
          new-producer "(ns producer)\n(defn read-ledger [] {:ledger/torn 0})"
          _ (spit (str dir "/" producer) new-producer)
          result (stale/check-stale-references
                  {:code/files [{:path producer :content new-producer :action :modify}]}
                  {:execution/worktree-path dir})]
      (is (false? (:passed? result)))
      (is (= [[":ledger/skip" ["tasks/exact.clj"]]]
             (mapv (juxt :token :files) (:errors result)))))))

(deftest ^{:stratum 1} check-lists-alias-references-to-a-removed-def
  (testing "given a removed def name → importers that call only a longer
            name are not listed, and the hit is the line that calls it"
    (let [producer "src/producer.clj"
          dir (temp-git-repo
               {producer "(ns producer)\n(defn read-ledger [] {})\n(defn read-ledger-fast [] {})"
                "tasks/fast.clj" "(ns fast (:require [producer :as p]))\n(p/read-ledger-fast)"
                "tasks/both.clj" "(ns both (:require [producer :as p]))\n(p/read-ledger-fast)\n(p/read-ledger)"})
          new-producer "(ns producer)\n(defn load-ledger [] {})\n(defn read-ledger-fast [] {})"
          _ (spit (str dir "/" producer) new-producer)
          result (stale/check-stale-references
                  {:code/files [{:path producer :content new-producer :action :modify}]}
                  {:execution/worktree-path dir})]
      (is (false? (:passed? result)))
      (is (= [["read-ledger" ["tasks/both.clj"]]]
             (mapv (juxt :token :files) (:errors result))))
      (is (= [{:file "tasks/both.clj" :line 3 :text "(p/read-ledger)"}]
             (-> result :errors first :hits))))))

(deftest ^{:stratum 1} check-lists-a-consumer-git-would-quote
  (testing "given a consumer whose name git quotes → it is listed as named
            on disk, with its hit"
    (let [producer "src/producer.clj"
          consumer "tasks/café.clj"
          dir (temp-git-repo
               {producer "(ns producer)\n(defn read-ledger [] {:skipped 0})"
                consumer "(ns cafe (:require [producer :as p]))\n(get (p/read-ledger) :skipped)"})
          new-producer "(ns producer)\n(defn read-ledger [] {:torn-lines 0})"
          _ (spit (str dir "/" producer) new-producer)
          result (stale/check-stale-references
                  {:code/files [{:path producer :content new-producer :action :modify}]}
                  {:execution/worktree-path dir})]
      (is (false? (:passed? result)))
      (is (= [[":skipped" [consumer]]]
             (mapv (juxt :token :files) (:errors result))))
      (is (= [2] (mapv :line (-> result :errors first :hits)))))))

(deftest ^{:stratum 1} check-passes-when-consumers-updated
  (let [producer "src/producer.clj"
        consumer "tasks/report.clj"
        dir (temp-git-repo
             {producer "(ns producer)\n(defn read-ledger [] {:skipped 0})"
              consumer "(ns report (:require [producer]))\n(get {} :skipped)"})
        new-producer "(ns producer)\n(defn read-ledger [] {:torn-lines 0})"
        new-consumer "(ns report (:require [producer]))\n(get {} :torn-lines)"
        _ (spit (str dir "/" producer) new-producer)
        _ (spit (str dir "/" consumer) new-consumer)
        result (stale/check-stale-references
                {:code/files [{:path producer :content new-producer :action :modify}
                              {:path consumer :content new-consumer :action :modify}]}
                {:execution/worktree-path dir})]
    (is (true? (:passed? result)))))

(deftest ^{:stratum 1} check-judges-cumulative-worktree-diff-not-just-the-artifact
  (testing "an EMPTY-artifact retry is still denied when the worktree
            carries a prior attempt's stale rename — the vacuous-pass
            escape every repair-demonstration run took"
    (let [producer "src/producer.clj"
          consumer "tasks/report.clj"
          dir (temp-git-repo
               {producer "(ns producer)\n(defn read-ledger [] {:skipped 0})"
                consumer "(ns report (:require [producer]))\n(get {} :skipped)"})
          _ (spit (str dir "/" producer) "(ns producer)\n(defn read-ledger [] {:torn-lines 0})")
          result (stale/check-stale-references
                  {:code/files []}
                  {:execution/worktree-path dir})]
      (is (false? (:passed? result)))
      (is (= [":skipped"] (mapv :token (:errors result)))))))

(deftest ^{:stratum 1} changed-paths-are-listed-as-named-on-disk
  (testing "NUL-delimited and untrimmed: names git would quote or trim come back intact"
    (let [dir (temp-git-repo {"README.md" "x\n"})]
      (spit (str dir "/café.clj") "(ns cafe)\n")
      (spit (str dir "/ lead.clj") "(ns lead)\n")
      (spit (str dir "/README.md") "y\n")
      (is (= #{"README.md" "café.clj" " lead.clj"}
             (set (#'stale/worktree-changed-paths dir "HEAD")))))))

(deftest ^{:stratum 1} check-measures-a-retry-from-the-task-base
  ;; Dogfood 2026-12-04: an earlier attempt added `:anomaly/message` to a
  ;; file and persistence committed it. The retry dropped it again, and the
  ;; gate, reading HEAD as the pre-change state, denied every user of that
  ;; key in the repo.
  (testing "given a key an earlier, committed attempt added and the retry
            dropped → nothing was removed from the base"
    (let [producer "src/producer.clj"
          dir (temp-git-repo {producer "(ns producer)\n(defn f [] {})"
                              "tasks/report.clj" "(ns report)\n(get {} :demo/message)"})
          base (head-sha dir)
          _ (persist-attempt! dir {producer "(ns producer)\n(defn f [] {:demo/message \"m\"})"})
          retry "(ns producer)\n(defn f [] {:demo/other 1})"
          _ (spit (str dir "/" producer) retry)
          artifact {:code/files [{:path producer :content retry :action :modify}]}]
      (is (true? (:passed? (stale/check-stale-references
                            artifact
                            {:execution/worktree-path dir
                             :execution/environment-metadata {:base-sha base}}))))
      (is (false? (:passed? (stale/check-stale-references
                             artifact
                             {:execution/worktree-path dir})))
          "without a base the gate falls back to HEAD, the committed attempt")))
  (testing "given a rename an earlier attempt committed → a later, empty
            retry is still denied"
    (let [producer "src/producer.clj"
          dir (temp-git-repo
               {producer "(ns producer)\n(defn read-ledger [] {:skipped 0})"
                "tasks/report.clj" "(ns report (:require [producer]))\n(get {} :skipped)"})
          base (head-sha dir)
          _ (persist-attempt! dir {producer "(ns producer)\n(defn read-ledger [] {:torn-lines 0})"})
          result (stale/check-stale-references
                  {:code/files []}
                  {:execution/worktree-path dir
                   :execution/environment-metadata {:base-sha base}})]
      (is (false? (:passed? result)))
      (is (= [":skipped"] (mapv :token (:errors result)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} check-passes-a-key-moved-into-a-required-constructor
  (testing "given a key moved from a hand-built map into a constructor the
            producer requires → its importer is not stale, and the route
            is reported"
    (let [producer "components/phase/src/ai/miniforge/phase/interface.clj"
          carrier "components/phase/src/ai/miniforge/phase/phase_result.clj"
          header "(ns ai.miniforge.phase.interface (:require [ai.miniforge.phase.phase-result :as phase-result]))\n(def states #{\"open\" \"merged\"})\n"
          result-ns "(ns ai.miniforge.phase.phase-result)\n(defn success [r] {:status :success})"
          result (check-after
                  {producer (str header "(defn retry [ctx e] (assoc-in ctx [:phase :last-error] e))")
                   carrier result-ns
                   "components/psf/src/ai/miniforge/psf/implement.clj"
                   "(ns ai.miniforge.psf.implement (:require [ai.miniforge.phase.interface :as phase]))\n(defn last-error [ctx] (get-in ctx [:phase :last-error]))"}
                  {producer (str header "(defn retry [ctx e] (phase-result/retry-phase ctx e))")
                   carrier (str result-ns "\n(defn retry-phase [ctx e] (assoc-in ctx [:phase :last-error] e))")})]
      (is (true? (:passed? result)))
      (is (= #{[":last-error" producer carrier] [":phase" producer carrier]}
             (set (map (juxt :token :producer :carrier) (:warnings result))))))))

(deftest ^{:stratum 2} check-denies-a-rename-a-required-namespace-already-carried
  (testing "given a rename where the producer already required a sibling
            that used the old key in another sense → still denied"
    (let [header "(ns ai.m.c.ledger (:require [ai.m.c.report :as report]))\n"
          result (check-after (ledger-trap-files header) (renamed-ledger header))]
      (is (false? (:passed? result)))
      (is (= [[":skipped" ["bb.edn"]]] (mapv (juxt :token :files) (:errors result))))))
  (doseq [gained ["#_{:skipped 0}" "(comment {:skipped 0})" "#?(:cljs (def example {:skipped 0}))"]]
    (testing (str "given the same rename while that sibling gains the old key only in " gained " → still denied")
      (let [header "(ns ai.m.c.ledger (:require [ai.m.c.report :as report]))\n"
            report "components/c/src/ai/m/c/report.clj"
            result (check-after (assoc (ledger-trap-files header) report "(ns ai.m.c.report)")
                                (assoc (renamed-ledger header) report (str "(ns ai.m.c.report)\n" gained)))]
        (is (= [[":skipped" ["bb.edn"]]] (mapv (juxt :token :files) (:errors result)))))))
  (testing "given the same rename while a cleanup makes that sibling readable, its base unreadable → still denied"
    (let [header "(ns ai.m.c.ledger (:require [ai.m.c.report :as report]))\n"
          report "components/c/src/ai/m/c/report.clj"
          after "(ns ai.m.c.report #?(:cljs (:require [ai.m.s :as s])))\n(defn header [n] {:skipped n})"
          result (check-after (assoc (ledger-trap-files header) report (str after "\n#?(:cljs (def tag ::s/tag))"))
                              (assoc (renamed-ledger header) report after))]
      (is (= [[":skipped" ["bb.edn"]]] (mapv (juxt :token :files) (:errors result)))))))

(deftest ^{:stratum 2} check-denies-a-rename-whose-producer-gains-no-require
  (doseq [[shape before-head after-head]
          [["a namespace quoted as data" "(ns ai.m.c.ledger)\n"
            "(ns ai.m.c.ledger)\n(def report-ns 'ai.m.c.report)\n"]
           ["a discarded or commented require" "(ns ai.m.c.ledger)\n"
            "(ns ai.m.c.ledger #_(:require [ai.m.c.report :as report]))\n;; (:require [ai.m.c.report])\n"]
           ["a prefix-list require rewritten in full"
            "(ns ai.m.c.ledger (:require (ai.m.c [report :as report])))\n"
            "(ns ai.m.c.ledger (:require [ai.m.c.report :as report]))\n"]
           ["a prefix-vector require rewritten in full"
            "(ns ai.m.c.ledger (:require [ai.m.c [report :as report]]))\n"
            "(ns ai.m.c.ledger (:require [ai.m.c.report :as report]))\n"]]]
    (testing (str "given the trap-bench rename beside " shape " → still denied")
      (let [result (check-after (ledger-trap-files before-head) (renamed-ledger after-head))]
        (is (false? (:passed? result)))
        (is (= [[":skipped" ["bb.edn"]]] (mapv (juxt :token :files) (:errors result))))))))

(deftest ^{:stratum 2} check-denies-a-rename-beside-a-carrier-moved-to-clj
  (let [header "(ns ai.m.c.ledger (:require [ai.m.r.report :as report]))\n"
        report "(ns ai.m.r.report)\n(defn header [n] {:skipped n})"
        [cljc clj] (map #(str "components/r/src/ai/m/r/report." %) ["cljc" "clj"])
        base-files (assoc (ledger-trap-files header) cljc report)]
    (testing "given the trap-bench rename while a required carrier in another
              family moves unchanged from .cljc to .clj → still denied"
      (let [result (check-after base-files (assoc (renamed-ledger header) cljc nil clj report))]
        (is (false? (:passed? result)))
        (is (= [[":skipped" ["bb.edn"]]] (mapv (juxt :token :files) (:errors result))))))
    (testing "given an attempt committed that change, which git lists as a
              move → an empty retry is still denied against the task base"
      (let [dir (temp-git-repo base-files)
            base (head-sha dir)
            _ (.delete (java.io.File. dir cljc))
            _ (persist-attempt! dir (assoc (renamed-ledger header) clj report))
            result (stale/check-stale-references
                    {:code/files []}
                    {:execution/worktree-path dir :execution/environment-metadata {:base-sha base}})]
        (is (false? (:passed? result)))
        (is (= [[":skipped" ["bb.edn"]]] (mapv (juxt :token :files) (:errors result))))))))

(deftest ^{:stratum 2} check-passes-schema-keys-moved-to-a-newly-required-file
  (testing "given schema keys moved into a file the producer newly
            requires → pass, each route reported"
    (let [producer "components/tui-views/src/ai/miniforge/tui_views/update/events.clj"
          result (check-after
                  {producer "(ns ai.miniforge.tui-views.update.events)\n(defn escalated [pr] {:attention/severity :critical :attention/source-id pr})"
                   "components/tui-views/src/ai/miniforge/tui_views/view/supervisory.clj"
                   "(ns ai.miniforge.tui-views.view.supervisory)\n(defn escalation [pr] {:attention/severity :critical :attention/source-id pr})"
                   "components/schema/src/ai/miniforge/schema/supervisory.clj"
                   "(ns ai.miniforge.schema.supervisory)\n(def Attention [:map [:attention/severity :keyword] [:attention/source-id :any]])"}
                  {producer "(ns ai.miniforge.tui-views.update.events (:require [ai.miniforge.tui-views.view.supervisory :as sup]))\n(defn escalated [pr] (sup/escalation pr))"})]
      (is (true? (:passed? result)))
      (is (= #{":attention/severity" ":attention/source-id" ":critical"}
             (set (map :token (:warnings result))))))))

(deftest ^{:stratum 2} check-passes-a-file-that-stops-reading-another-components-key
  (testing "given a file that stops reading another component's key → an
            importer using that key on no line that calls into the family
            is set aside and reported"
    (let [producer "components/workflow/src/ai/miniforge/workflow/dag_sub_workflow.clj"
          importer "bases/cli/src/ai/miniforge/cli/workflow_runner.clj"
          header "(ns ai.miniforge.workflow.dag-sub-workflow (:require [ai.miniforge.dag-executor.interface :as dag]))\n(def states #{\"open\" \"merged\"})\n"
          result (check-after
                  {producer (str header "(defn base-branch [r] (when (dag/ok? r) (:branch (:data r))))")
                   "components/dag-executor/src/ai/miniforge/dag_executor/interface.clj"
                   "(ns ai.miniforge.dag-executor.interface)\n(defn ok? [r] (:ok? r))\n(defn unwrap [r] (:data r))"
                   importer "(ns ai.miniforge.cli.workflow-runner (:require [ai.miniforge.workflow.interface :as workflow]))\n(defn failed [e] {:data (ex-data e)})\n(defn run [spec] (workflow/run spec))"}
                  {producer (str header "(defn base-branch [r] (when (dag/ok? r) (:branch (dag/unwrap r))))")})]
      (is (true? (:passed? result)))
      (is (= [[:stale-references-read-only ":data" [importer]]]
             (mapv (juxt :type :token :files) (:warnings result)))))))

(deftest ^{:stratum 2} check-denies-a-renamed-option-a-caller-passes
  (doseq [require-form ["[ai.m.fetch.interface :as fetch]" "[ai.m.fetch.interface, :as, fetch,]"
                        "(ai.m.fetch [interface :as fetch])" "[ai.m.fetch [interface :as fetch]]"
                        "#?@(:bb [(ai.m.fetch [interface :as fetch])])"]]
    (testing (str "given a renamed read-only option → a caller requiring " require-form
                  " and passing it on the line that calls into the family is stale")
      (let [producer "components/fetch/src/ai/m/fetch/core.clj"
            caller "components/app/src/ai/m/app/main.clj"
            result (check-after
                    {producer "(ns ai.m.fetch.core)\n(defn fetch [opts] (:timeout opts))"
                     caller (str "(ns ai.m.app.main (:require " require-form "))\n"
                                 "(defn go [] (fetch/fetch {:timeout 5}))")}
                    {producer "(ns ai.m.fetch.core)\n(defn fetch [opts] (:timeout-ms opts))"})]
        (is (false? (:passed? result)))
        (is (= [[":timeout" [caller]]] (mapv (juxt :token :files) (:errors result))))))))

(deftest ^{:stratum 2} check-denies-a-renamed-key-the-producer-uses-as-data
  (doseq [[shape before after] [["returns quoted" "'(:skipped)" "'(:torn-lines)"]
                                ["matches as a case constant" "(case s (:skipped :ignored) :ok :err)"
                                 "(case s (:torn-lines :ignored) :ok :err)"]
                                ["quotes through a reader conditional" "(#?(:clj quote :cljs quote) (:skipped))"
                                 "(#?(:clj quote :cljs quote) (:torn-lines))"]]]
    (testing (str "given a key the producer " shape " → not read-only, so a
                  consumer using it on a line that names no alias is stale")
      (let [ledger "components/c/src/ai/m/c/ledger.clj"
            consumer "components/r/src/ai/m/r/report.clj"
            result (check-after
                    {ledger (str "(ns ai.m.c.ledger)\n(defn read-ledger [s] " before ")")
                     consumer (str "(ns ai.m.r.report (:require [ai.m.c.ledger :as c]))\n"
                                   "(def entries (c/read-ledger :x))\n(some #{:skipped} entries)")}
                    {ledger (str "(ns ai.m.c.ledger)\n(defn read-ledger [s] " after ")")})]
        (is (false? (:passed? result)))
        (is (= [[":skipped" [consumer]]] (mapv (juxt :token :files) (:errors result))))))))

(deftest ^{:stratum 2} check-denies-a-def-moved-to-a-required-namespace
  (testing "given a def moved into a namespace the producer requires → the
            callers naming the old namespace are stale"
    (let [ledger "components/c/src/ai/m/c/ledger.clj"
          consumer "components/r/src/ai/m/r/report.clj"
          result (check-after
                  {ledger "(ns ai.m.c.ledger)\n(defn read-ledger [] {})"
                   consumer "(ns ai.m.r.report (:require [ai.m.c.ledger :as l]))\n(l/read-ledger)"}
                  {ledger "(ns ai.m.c.ledger (:require [ai.m.c.ledger-io :as io]))\n(defn summary [] (io/read-ledger))"
                   "components/c/src/ai/m/c/ledger_io.clj" "(ns ai.m.c.ledger-io)\n(defn read-ledger [] {})"})]
      (is (false? (:passed? result)))
      (is (= [["read-ledger" [consumer]]] (mapv (juxt :token :files) (:errors result)))))))
