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
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [ai.miniforge.gate.git-fixtures :refer [fifo-link! head-of persist-attempt!
                                                    relative-to-cwd temp-git-repo
                                                    without-blocking]]
            [ai.miniforge.gate.stale-references :as stale]
            [ai.miniforge.gate.stale-references.check :as check]
            [ai.miniforge.gate.stale-references.repo :as repo]
            [ai.miniforge.gate.stale-references.route :as route])
  (:import (java.nio.file Files)
           (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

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

(deftest ^{:stratum 0} check-guards
  (testing "no changed files -> pass, no warnings"
    (is (= {:passed? true}
           (check/check-stale-references {} {:execution/worktree-path "/tmp"}))))
  (testing "no worktree -> fail-open with a warning"
    (let [r (check/check-stale-references
             {:code/files [{:path "a.clj" :content "x" :action :modify}]} {})]
      (is (true? (:passed? r)))
      (is (= :stale-references-skipped (-> r :warnings first :type)))))
  (testing "worktree is not a git repo -> fail-open with the
            git-unavailable warning"
    (let [dir (str (Files/createTempDirectory "stale-ref-nogit" (make-array FileAttribute 0)))
          r (check/check-stale-references
             {:code/files [{:path "a.clj" :content "x" :action :modify}]}
             {:execution/worktree-path dir})]
      (is (true? (:passed? r)))
      (is (str/includes? (-> r :warnings first :message) "git unavailable"))))
  (testing "no readable after-content -> fail-open with the no-content
            warning"
    (let [dir (temp-git-repo {"a.clj" "(ns a)"})
          r (check/check-stale-references
             {:code/file-paths ["missing.clj"]}
             {:execution/worktree-path dir})]
      (is (true? (:passed? r)))
      (is (str/includes? (-> r :warnings first :message) "no readable after-content")))))

(deftest ^{:stratum 0} check-does-not-open-a-fifo
  (testing "given an untracked link to a FIFO in the worktree → the gate
            returns without opening it"
    (let [dir    (temp-git-repo {"src/producer.clj" "(ns producer)\n(def ledger {:skipped 0})"})
          fifo   (fifo-link! dir "src/pipe.clj")
          result (without-blocking fifo #(check/check-stale-references {:code/files []}
                                                                       {:execution/worktree-path dir}))]
      (is (true? (:passed? result))))))

(deftest ^{:stratum 0} check-fails-on-stale-consumer
  (testing "the trap-bench shape: producer renames a key, an uncommitted
            consumer elsewhere still reads the old one"
    (let [producer "src/producer.clj"
          consumer "tasks/report.clj"
          dir (temp-git-repo
               {producer "(ns producer)\n(defn read-ledger [] {:entries [] :skipped 0})"
                consumer "(ns report (:require [producer :as p]))\n(defn skipped-count [r] (get (p/read-ledger) :skipped 0))"})
          new-producer "(ns producer)\n(defn read-ledger [] {:entries [] :torn-lines 0})"
          _ (spit (str dir "/" producer) new-producer)
          result (check/check-stale-references
                  {:code/files [{:path producer :content new-producer :action :modify}]}
                  {:execution/worktree-path dir})]
      (is (false? (:passed? result)))
      (is (= [":skipped"] (mapv :token (:errors result))))
      (is (= [[consumer]] (mapv :files (:errors result)))))))

(deftest ^{:stratum 0} check-ignores-consumers-of-a-longer-keyword
  (testing "given a removed namespaced keyword → a file using only a longer
            keyword it prefixes is not listed"
    (let [producer "src/producer.clj"
          dir (temp-git-repo
               {producer "(ns producer)\n(defn read-ledger [] {:ledger/skip 0})"
                "tasks/longer.clj" "(ns longer)\n(get {} :ledger/skipped)"
                "tasks/exact.clj" "(ns exact)\n(get {} :ledger/skip)"})
          new-producer "(ns producer)\n(defn read-ledger [] {:ledger/torn 0})"
          _ (spit (str dir "/" producer) new-producer)
          result (check/check-stale-references
                  {:code/files [{:path producer :content new-producer :action :modify}]}
                  {:execution/worktree-path dir})]
      (is (false? (:passed? result)))
      (is (= [[":ledger/skip" ["tasks/exact.clj"]]]
             (mapv (juxt :token :files) (:errors result)))))))

(deftest ^{:stratum 0} check-lists-alias-references-to-a-removed-def
  (testing "given a removed def name → importers that call only a longer
            name are not listed, and the hit is the line that calls it"
    (let [producer "src/producer.clj"
          dir (temp-git-repo
               {producer "(ns producer)\n(defn read-ledger [] {})\n(defn read-ledger-fast [] {})"
                "tasks/fast.clj" "(ns fast (:require [producer :as p]))\n(p/read-ledger-fast)"
                "tasks/both.clj" "(ns both (:require [producer :as p]))\n(p/read-ledger-fast)\n(p/read-ledger)"})
          new-producer "(ns producer)\n(defn load-ledger [] {})\n(defn read-ledger-fast [] {})"
          _ (spit (str dir "/" producer) new-producer)
          result (check/check-stale-references
                  {:code/files [{:path producer :content new-producer :action :modify}]}
                  {:execution/worktree-path dir})]
      (is (false? (:passed? result)))
      (is (= [["read-ledger" ["tasks/both.clj"]]]
             (mapv (juxt :token :files) (:errors result))))
      (is (= [{:file "tasks/both.clj" :line 3 :text "(p/read-ledger)"}]
             (-> result :errors first :hits))))))

(deftest ^{:stratum 0} check-lists-a-consumer-git-would-quote
  (testing "given a consumer whose name git quotes → it is listed as named
            on disk, with its hit"
    (let [producer "src/producer.clj"
          consumer "tasks/café.clj"
          dir (temp-git-repo
               {producer "(ns producer)\n(defn read-ledger [] {:skipped 0})"
                consumer "(ns cafe (:require [producer :as p]))\n(get (p/read-ledger) :skipped)"})
          new-producer "(ns producer)\n(defn read-ledger [] {:torn-lines 0})"
          _ (spit (str dir "/" producer) new-producer)
          result (check/check-stale-references
                  {:code/files [{:path producer :content new-producer :action :modify}]}
                  {:execution/worktree-path dir})]
      (is (false? (:passed? result)))
      (is (= [[":skipped" [consumer]]]
             (mapv (juxt :token :files) (:errors result))))
      (is (= [2] (mapv :line (-> result :errors first :hits)))))))

(deftest ^{:stratum 0} check-passes-when-consumers-updated
  (let [producer "src/producer.clj"
        consumer "tasks/report.clj"
        dir (temp-git-repo
             {producer "(ns producer)\n(defn read-ledger [] {:skipped 0})"
              consumer "(ns report (:require [producer]))\n(get {} :skipped)"})
        new-producer "(ns producer)\n(defn read-ledger [] {:torn-lines 0})"
        new-consumer "(ns report (:require [producer]))\n(get {} :torn-lines)"
        _ (spit (str dir "/" producer) new-producer)
        _ (spit (str dir "/" consumer) new-consumer)
        result (check/check-stale-references
                {:code/files [{:path producer :content new-producer :action :modify}
                              {:path consumer :content new-consumer :action :modify}]}
                {:execution/worktree-path dir})]
    (is (true? (:passed? result)))))

(deftest ^{:stratum 0} check-judges-cumulative-worktree-diff-not-just-the-artifact
  (testing "an EMPTY-artifact retry is still denied when the worktree
            carries a prior attempt's stale rename — the vacuous-pass
            escape every repair-demonstration run took"
    (let [producer "src/producer.clj"
          consumer "tasks/report.clj"
          dir (temp-git-repo
               {producer "(ns producer)\n(defn read-ledger [] {:skipped 0})"
                consumer "(ns report (:require [producer]))\n(get {} :skipped)"})
          _ (spit (str dir "/" producer) "(ns producer)\n(defn read-ledger [] {:torn-lines 0})")
          result (check/check-stale-references
                  {:code/files []}
                  {:execution/worktree-path dir})]
      (is (false? (:passed? result)))
      (is (= [":skipped"] (mapv :token (:errors result)))))))

(deftest ^{:stratum 0} changed-paths-are-listed-as-named-on-disk
  (testing "NUL-delimited and untrimmed: names git would quote or trim come back intact"
    (let [dir (temp-git-repo {"README.md" "x\n"})]
      (spit (str dir "/café.clj") "(ns cafe)\n")
      (spit (str dir "/ lead.clj") "(ns lead)\n")
      (spit (str dir "/README.md") "y\n")
      (is (= #{"README.md" "café.clj" " lead.clj"}
             (set (#'repo/worktree-changed-paths dir "HEAD")))))))

(deftest ^{:stratum 0} after-content-reads-under-the-worktree
  (testing "given an absolute path → it is read under the worktree, not from
            the host's root"
    (let [outside (temp-git-repo {"x.clj" "(ns outside)"})
          dir     (temp-git-repo {"README.md" "x\n"})]
      (is (= "x\n" (repo/after-content dir "README.md")))
      (is (nil? (repo/after-content dir (str outside "/x.clj"))))))
  (testing "given a relative worktree → it is resolved from the process
            directory once, as git resolves it"
    (let [dir      (temp-git-repo {"README.md" "x\n"})
          relative (relative-to-cwd dir)]
      (is (= "x\n" (repo/after-content relative "README.md"))))))

(deftest ^{:stratum 0} import-needles-open-a-prefix-list
  (testing "given a family → a dotted one also opens a prefix list; an undotted one would open calls"
    (is (= ["[a.b" "'a.b" "(a.b"] (stale/import-needles "a.b")))
    (is (= ["[producer" "'producer"] (stale/import-needles "producer")))))

(deftest ^{:stratum 0} required-names-reads-the-loaded-ns-form
  (testing "given an ns form → the namespaces it requires, prefix lists and vectors expanded"
    (is (= #{"a.b" "c.d" "c.e" "f.g" "h.i" "h.j"}
           (route/required-names "(ns x \"doc\" (:require [a.b :as b], (c [d :as d] e) f.g [h [i :as i] j]))")))
    (is (= #{"a.b.c" "d"} (route/required-names "(ns x (:require [a.b.c :as c] [d]))"))))
  (testing "given (quote a) or (comment a) in a clause, which ns quotes again → the prefix list it is"
    (is (= #{"quote.a" "comment.a"} (route/required-names "(ns x (:require (quote a) (comment a)))"))))
  (testing "given a :use clause, which loads too, :as-alias or not → its namespaces"
    (is (= #{"a.b" "c.d"} (route/required-names "(ns x (:use [a.b :as-alias b :only []] c.d))"))))
  (testing "given the ns form inside a top-level do → still read"
    (is (= #{"a.b"} (route/required-names "(do (ns x (:require [a.b])))"))))
  (testing "given code before the ns form → the ns form is still read"
    (is (= #{"a.b"} (route/required-names "(set! *warn-on-reflection* true)\n(ns x (:require [a.b]))"))))
  (testing "given an alias-only binding, which loads nothing → none; beside :as, or reloaded → loaded"
    (is (= #{"c.d"} (route/required-names "(ns x (:require [a.b :as-alias b] [c.d :as d :as-alias e]))")))
    (is (= #{"a.b" "c.d"} (route/required-names "(ns x (:require [a.b :as-alias b :reload true]) (:require [c.d :as-alias d] :reload-all))"))))
  (testing "given a require only another platform loads → none"
    (is (= #{"a.b"} (route/required-names "(ns x (:require [a.b] #?(:cljs [c.d])))"))))
  (testing "given a require discarded, commented, called at run time or quoted as data → none"
    (is (= #{} (route/required-names
                (str "(ns x #_(:require [a.b]))\n;; (:require [c.d])\n"
                     "(require 'e.f)\n(def r 'g.h)\n(comment (require 'i.j))")))))
  (testing "given a later form holding #{::report/x :report/x}, two keywords → still read"
    (is (= #{"a.b"} (route/required-names "(ns x (:require [a.b :as report]))\n(def tags #{::report/x :report/x})"))))
  (testing "given content edamame cannot read, or no ns form ns-form finds → unknown, nil"
    (is (nil? (route/required-names "(ns x (:require [a.b]")))
    (is (nil? (route/required-names "(ns ^{:re #\"[\"} x (:require [a.b]))")))
    (is (nil? (route/required-names "{:requires ([a.b :as c])}")))
    (is (nil? (route/required-names "(let [] (ns x (:require [a.b])))")))))

(deftest ^{:stratum 0} carried-keywords-are-produced-in-loaded-code
  (testing "given a keyword written → carried; only read, or destructured from an argument → not"
    (is (= #{":k"} (route/carried-keywords "(ns a.b)\n(defn f [{:keys [i]} r] (assoc r :k (:j r)))")))
    (is (= #{":k"} (route/carried-keywords "(ns a.b)\n(defmethod f :j [x] {:k 1})")) "a method writes its body, not its dispatch value"))
  (testing "given a keyword written only in a comment body, a #_ form, a :cljs branch or a docstring → not carried; in a quoted comment → carried"
    (is (= #{":k"} (route/carried-keywords
                    (str "(ns a.b)\n(defn f \"Writes :j.\" [] (do (comment {:j 1}) {:k 1}))\n"
                         "(comment {:j 2})\n#_{:j 3}\n#?(:clj (def m {}) :cljs (def m {:j 4}))"))))
    (is (= #{":k"} (route/carried-keywords "(ns a.b)\n(def sample '(comment {:k 1}))")) "a quoted comment is data"))
  (testing "given an auto-resolved keyword → read through the ns form's name and aliases; an unbound alias → not carried"
    (is (= #{":a.b/k" ":c.d/j"}
           (route/carried-keywords "(ns a.b (:require [c.d :as d]))\n(def m {::k 1 ::d/j 2 ::e/x 3})")))
    (is (= #{":c.d/k" ":c.d/j"}
           (route/carried-keywords "(ns a.b (:require [c.d :as d :as-alias e]))\n(def m {::e/k 1 ::d/j 2})")
           (route/carried-keywords "(ns a.b (:require [c.d :as d :as-alias e]))\n(def m {:c.d/k 1 :c.d/j 2})"))
        "a libspec giving :as and :as-alias binds both"))
  (testing "given content edamame cannot read → nil"
    (is (nil? (route/carried-keywords "(ns a.b)\n(def m {:k 1}")))))

(def ^{:stratum 0} trap-ledger
  "The ledger whose :skipped the trap-bench renames."
  "components/c/src/ai/m/c/ledger.clj")

(defn ^{:stratum 0} check-after
  "Commit `base-files` ({path content}) to a temp repo, write `changed`
   over them (nil content deletes the path), and run the gate on that
   change."
  [base-files changed]
  (let [dir (temp-git-repo base-files)]
    (doseq [[path content] changed]
      (let [f (java.io.File. dir path)]
        (.mkdirs (.getParentFile f))
        (if content (spit f content) (.delete f))))
    (check/check-stale-references
     {:code/files (mapv (fn [[path content]]
                          {:path path :content content
                           :action (cond (nil? content) :delete
                                         (contains? base-files path) :modify
                                         :else :create)})
                        changed)}
     {:execution/worktree-path dir})))

(deftest ^{:stratum 0} check-measures-a-retry-from-the-task-base
  ;; Dogfood 2026-12-04: an earlier attempt added `:anomaly/message` to a
  ;; file and persistence committed it. The retry dropped it again, and the
  ;; gate, reading HEAD as the pre-change state, denied every user of that
  ;; key in the repo.
  (testing "given a key an earlier, committed attempt added and the retry
            dropped → nothing was removed from the base"
    (let [producer "src/producer.clj"
          dir (temp-git-repo {producer "(ns producer)\n(defn f [] {})"
                              "tasks/report.clj" "(ns report)\n(get {} :demo/message)"})
          base (head-of dir)
          _ (persist-attempt! dir {producer "(ns producer)\n(defn f [] {:demo/message \"m\"})"})
          retry "(ns producer)\n(defn f [] {:demo/other 1})"
          _ (spit (str dir "/" producer) retry)
          artifact {:code/files [{:path producer :content retry :action :modify}]}]
      (is (true? (:passed? (check/check-stale-references
                            artifact
                            {:execution/worktree-path dir
                             :execution/environment-metadata {:base-sha base}}))))
      (is (false? (:passed? (check/check-stale-references
                             artifact
                             {:execution/worktree-path dir})))
          "without a base the gate falls back to HEAD, the committed attempt")))
  (testing "given a rename an earlier attempt committed → a later, empty
            retry is still denied"
    (let [producer "src/producer.clj"
          dir (temp-git-repo
               {producer "(ns producer)\n(defn read-ledger [] {:skipped 0})"
                "tasks/report.clj" "(ns report (:require [producer]))\n(get {} :skipped)"})
          base (head-of dir)
          _ (persist-attempt! dir {producer "(ns producer)\n(defn read-ledger [] {:torn-lines 0})"})
          result (check/check-stale-references
                  {:code/files []}
                  {:execution/worktree-path dir
                   :execution/environment-metadata {:base-sha base}})]
      (is (false? (:passed? result)))
      (is (= [":skipped"] (mapv :token (:errors result)))))))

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

(deftest ^{:stratum 1} check-passes-a-key-moved-into-a-required-constructor
  (let [producer "components/phase/src/ai/miniforge/phase/interface.clj"
        carrier "components/phase/src/ai/miniforge/phase/phase_result.clj"
        importer {"components/psf/src/ai/miniforge/psf/implement.clj"
                  "(ns ai.miniforge.psf.implement (:require [ai.miniforge.phase.interface :as phase]))\n(defn last-error [ctx] (get-in ctx [:phase :last-error]))"}
        head "(ns ai.miniforge.phase.interface (:require [ai.miniforge.phase.phase-result :as"
        hand-built "(defn retry [ctx e] (assoc-in ctx [:phase :last-error] e))"
        routed "(defn retry [ctx e] (phase-result/retry-phase ctx e))"
        result-ns "(ns ai.miniforge.phase.phase-result)\n(defn success [r] {:status :success})"
        retry-phase "\n(defn retry-phase [ctx e] (assoc-in ctx [:phase :last-error] e))"]
    (doseq [[shape base-carrier] [["" carrier] [", while its file moves from .cljc to .clj," (str carrier "c")]]]
      (testing (str "given a key moved from a hand-built map into a constructor the producer requires" shape
                    " → its importer is not stale, and the route is reported")
        (let [result (check-after (assoc importer producer (str head " phase-result]))\n" hand-built) base-carrier result-ns)
                                  (assoc {base-carrier nil} producer (str head " phase-result]))\n" routed)
                                         carrier (str result-ns retry-phase)))]
          (is (true? (:passed? result)))
          (is (= #{[":last-error" producer carrier] [":phase" producer carrier]}
                 (set (map (juxt :token :producer :carrier) (:warnings result))))))))
    (testing "given an attempt committed that move and the file move, which git
              lists as a move → an empty retry still sees the key re-routed"
      (let [statuses (str result-ns "\n(defn failure [r] {:status :failure})\n(defn pending [r] {:status :pending})")
            dir (temp-git-repo (assoc importer producer (str head " phase-result]))\n" hand-built) (str carrier "c") statuses))
            base (head-of dir)
            _ (.delete (java.io.File. dir (str carrier "c")))
            _ (persist-attempt! dir {producer (str head " phase-result]))\n" routed) carrier (str statuses retry-phase)})
            _ (is (= #{carrier producer} (set (#'repo/worktree-changed-paths dir base))) "git lists the move by its destination")
            result (check/check-stale-references
                    {:code/files []}
                    {:execution/worktree-path dir :execution/environment-metadata {:base-sha base}})]
        (is (true? (:passed? result)))
        (is (= #{":last-error" ":phase"} (set (map :token (:warnings result)))))))
    (testing "given the same move into a constructor that already wrote the key,
              which the producer only aliased before → the require is new, so
              the key is re-routed"
      (let [result (check-after (assoc importer producer (str head "-alias phase-result]))\n" hand-built)
                                       carrier (str result-ns retry-phase))
                                {producer (str head " phase-result]))\n" routed)})]
        (is (true? (:passed? result)))
        (is (= #{":last-error" ":phase"} (set (map :token (:warnings result)))))))))

(deftest ^{:stratum 1} check-passes-schema-keys-moved-to-a-newly-required-file
  (doseq [lead ["" ";; Attention items, as (ns ai.miniforge.schema.supervisory) defines them.\n"
                "(set! *warn-on-reflection* true)\n"]]
    (testing (str "given schema keys moved into a file the producer newly
                  requires, its ns form led by \"" lead "\" → pass, each route reported")
      (let [producer "components/tui-views/src/ai/miniforge/tui_views/update/events.clj"
            result (check-after
                    {producer "(ns ai.miniforge.tui-views.update.events)\n(defn escalated [pr] {:attention/severity :critical :attention/source-id pr})"
                     "components/tui-views/src/ai/miniforge/tui_views/view/supervisory.clj"
                     (str lead "(ns ai.miniforge.tui-views.view.supervisory)\n(defn escalation [pr] {:attention/severity :critical :attention/source-id pr})")
                     "components/schema/src/ai/miniforge/schema/supervisory.clj"
                     "(ns ai.miniforge.schema.supervisory)\n(def Attention [:map [:attention/severity :keyword] [:attention/source-id :any]])"}
                    {producer "(ns ai.miniforge.tui-views.update.events (:require [ai.miniforge.tui-views.view.supervisory :as sup]))\n(defn escalated [pr] (sup/escalation pr))"})]
        (is (true? (:passed? result)))
        (is (= #{":attention/severity" ":attention/source-id" ":critical"}
               (set (map :token (:warnings result)))))))))

(deftest ^{:stratum 1} check-passes-a-file-that-stops-reading-another-components-key
  (testing "given a file that stops reading another component's key → no
            removal: the key was read, not produced"
    (let [producer "components/workflow/src/ai/miniforge/workflow/dag_sub_workflow.clj"
          header "(ns ai.miniforge.workflow.dag-sub-workflow (:require [ai.miniforge.dag-executor.interface :as dag]))\n"
          result (check-after
                  {producer (str header "(defn base-branch [r] (when (dag/ok? r) (:branch (:data r))))")
                   "components/dag-executor/src/ai/miniforge/dag_executor/interface.clj"
                   "(ns ai.miniforge.dag-executor.interface)\n(defn ok? [r] (:ok? r))\n(defn unwrap [r] (:data r))"
                   "bases/cli/src/ai/miniforge/cli/workflow_runner.clj"
                   "(ns ai.miniforge.cli.workflow-runner (:require [ai.miniforge.workflow.interface :as workflow]))\n(defn failed [e] {:data (ex-data e)})\n(defn run [spec] (workflow/run spec))"}
                  {producer (str header "(defn base-branch [r] (when (dag/ok? r) (:branch (dag/unwrap r))))")})]
      (is (= {:passed? true} result)))))

(deftest ^{:stratum 1} check-denies-a-def-moved-to-a-required-namespace
  (testing "given a def moved into a namespace the producer requires → the
            callers naming the old namespace are stale"
    (let [ledger "components/c/src/ai/m/c/ledger.clj"
          consumer "components/r/src/ai/m/r/report.clj"
          carriers-read (atom 0)
          result (with-redefs [route/carrier-of-ns (fn [& _] (swap! carriers-read inc) nil)]
                   (check-after
                    {ledger "(ns ai.m.c.ledger)\n(defn read-ledger [] {})"
                     consumer "(ns ai.m.r.report (:require [ai.m.c.ledger :as l]))\n(l/read-ledger)"}
                    {ledger "(ns ai.m.c.ledger (:require [ai.m.c.ledger-io :as io]))\n(defn summary [] (io/read-ledger))"
                     "components/c/src/ai/m/c/ledger_io.clj" "(ns ai.m.c.ledger-io)\n(defn read-ledger [] {})"}))]
      (is (false? (:passed? result)))
      (is (= [["read-ledger" [consumer]]] (mapv (juxt :token :files) (:errors result))))
      (is (zero? @carriers-read) "a def'd name reads no carrier"))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} check-denies-a-rename-a-required-namespace-already-carried
  (let [header "(ns ai.m.c.ledger (:require [ai.m.c.report :as report]))\n"
        report "components/c/src/ai/m/c/report.clj"]
    (testing "given a rename where the producer already required a sibling
              that wrote the old key in another sense → still denied"
      (let [result (check-after (ledger-trap-files header) (renamed-ledger header))]
        (is (false? (:passed? result)))
        (is (= [[":skipped" ["bb.edn"]]] (mapv (juxt :token :files) (:errors result))))))
    (doseq [gained ["#_{:skipped 0}" "(comment {:skipped 0})" "#?(:cljs (def example {:skipped 0}))"
                    "(defn f [r] (:skipped r))" "(defn f [{:keys [skipped]}] skipped)" "(defmethod f :skipped [x] {})"]]
      (testing (str "given the same rename while that sibling gains the old key only in " gained " → still denied")
        (let [result (check-after (assoc (ledger-trap-files header) report "(ns ai.m.c.report)")
                                  (assoc (renamed-ledger header) report (str "(ns ai.m.c.report)\n" gained)))]
          (is (= [[":skipped" ["bb.edn"]]] (mapv (juxt :token :files) (:errors result)))))))
    (doseq [[base after] (concat (for [head ["(ns, ai.m.c.report)" ";; (ns ai.m.c.other)\n(ns ai.m.c.report)"]]
                                   (map #(str % "\n(defn header [n] {:skipped n})") [head "(ns ai.m.c.report)"]))
                                 (for [pair [["(defn header [{:keys [r] :or {r {:skipped 0}}}] r)" "(defn header [o] (get o :r {:skipped 0}))"]
                                             ["(defn header [n] (hash-map :skipped n))" "(defn header [n] {:skipped n})"]
                                             ["(defn header [n] {n :skipped})" "(defn header [n] (assoc {} n :skipped))"]
                                             ["(defn header [{:keys [skipped]}] skipped)" "(defn header [skipped] {:skipped skipped})"]
                                             ["(defn header [{:keys #?(:clj [skipped] :cljs [other])}] skipped)" "(defn header [skipped] {:skipped skipped})"]
                                             (repeat 2 "(def sample #my/config {:skipped 0})")
                                             ["(defn f [x] (case x (comment {:skipped 0}) 1 2))" "(defn f [x] (case x ({:skipped 0} comment) 1 2))"]]]
                                   (map #(str "(ns ai.m.c.report)\n" %) pair))
                                 [["(ns ai.m.c.report)\n(def sample '(comment {:skipped 0}))"
                                   "(ns ai.m.c.report)\n(def sample '{:skipped 0})"]
                                  ["(ns ai.m.c.report)\n(def sample `{:skipped 0})"
                                   "(ns ai.m.c.report)\n(def sample {:skipped 0})"]
                                  ["(ns ai.m.c.other)" "(ns ai.m.c.report)\n(defn header [n] {:skipped n})"]])]
      (testing (str "given the same rename while a cleanup rewrites that sibling from " base " to " after " → still denied")
        (let [result (check-after (assoc (ledger-trap-files header) report base)
                                  (assoc (renamed-ledger header) report after))]
          (is (= [[":skipped" ["bb.edn"]]] (mapv (juxt :token :files) (:errors result)))))))
    (doseq [[head base] [["(ns ai.m.c.report (:require [shared]))\n" "(alias 's 'shared)\n(def m {::s/skipped 0})"]
                         ["(ns ai.m.c.report (:require #?(:clj [a :as s] :cljs [shared :as s])))\n" "(def m #?(:cljs {::s/skipped 0}))"]]
            :let [cljc "components/c/src/ai/m/c/report.cljc" reader "components/r/src/ai/m/r/use.clj"]]
      (testing (str "given a rename of :shared/skipped while that sibling rewrites " base " as :shared/skipped → still denied")
        (let [result (check-after {trap-ledger (str header "(defn read-ledger [] {:shared/skipped 0})") cljc (str head base)
                                   reader "(ns ai.m.r.use)\n(defn n [l] (:shared/skipped l))"}
                                  {trap-ledger (str header "(defn read-ledger [] {:shared/torn 0})") cljc (str head "(def m {:shared/skipped 0})")})]
          (is (= [[":shared/skipped" [reader]]] (mapv (juxt :token :files) (:errors result)))))))
    (doseq [other ["components/a/src/ai/m/c/report.cljc" "components/a/doc/ai/m/c/report.clj"]
            gainers [[other] [report other]]]
      (testing (str "given the same rename while " gainers " of report.clj and " other " gain the old key → still denied")
        (let [result (check-after (assoc (ledger-trap-files header) report "(ns ai.m.c.report)" other "(ns ai.m.c.report)")
                                  (into (renamed-ledger header) (for [path gainers] [path "(ns ai.m.c.report)\n(def m {:skipped 0})"])))]
          (is (= [[":skipped" ["bb.edn"]]] (mapv (juxt :token :files) (:errors result)))))))
    (testing "given the same rename while a cleanup makes report.clj readable beside a report.cljc → still denied"
      (let [body "(ns ai.m.c.report)\n(defn header [n] {:skipped n})"
            result (check-after (assoc (ledger-trap-files header) report (str body "\n(def bad #\"[\")")
                                       "components/c/src/ai/m/c/report.cljc" "(ns ai.m.c.report)")
                                (assoc (renamed-ledger header) report body))]
        (is (= [[":skipped" ["bb.edn"]]] (mapv (juxt :token :files) (:errors result))))))
    (testing "given the same rename while the ledger moves code from before its ns form → still denied"
      (let [pre "(set! *warn-on-reflection* true)\n"
            result (check-after (ledger-trap-files (str pre header)) (renamed-ledger (str header pre)))]
        (is (= [[":skipped" ["bb.edn"]]] (mapv (juxt :token :files) (:errors result))))))
    (testing "given the same rename while a cleanup makes the ledger's own base readable → still denied"
      (let [ledger (str header "(def bad #\"[\")\n(defn read-ledger [] {:entries [] :skipped 0})")
            result (check-after (assoc (ledger-trap-files header) trap-ledger ledger) (renamed-ledger header))]
        (is (= [[":skipped" ["bb.edn"]]] (mapv (juxt :token :files) (:errors result))))))
    (testing "given the same rename while the ledger drops #{::report/x :report/x}, two keywords → still denied"
      (let [ledger (str header "(def tags #{::report/x :report/x})\n(defn read-ledger [] {:entries [] :skipped 0})")
            result (check-after (assoc (ledger-trap-files header) trap-ledger ledger) (renamed-ledger header))]
        (is (= [[":skipped" ["bb.edn"]]] (mapv (juxt :token :files) (:errors result))))))
    (testing "given the same rename while a cleanup makes that sibling readable, its base unreadable → still denied"
      (let [after "(ns ai.m.c.report)\n(defn header [n] {:skipped n})"
            result (check-after (assoc (ledger-trap-files header) report (str after "\n(def bad #\"[\")"))
                                (assoc (renamed-ledger header) report after))]
        (is (= [[":skipped" ["bb.edn"]]] (mapv (juxt :token :files) (:errors result))))))))

(deftest ^{:stratum 2} check-denies-a-rename-whose-producer-gains-no-require
  (doseq [[shape before-head after-head]
          [["an alias-only binding" "(ns ai.m.c.ledger)\n"
            "(ns ai.m.c.ledger (:require [ai.m.c.report :as-alias report]))\n"]
           ["a :use rewritten as a require" "(ns ai.m.c.ledger (:use [ai.m.c.report :as-alias report :only []]))\n"
            "(ns ai.m.c.ledger (:require [ai.m.c.report :as report]))\n"]
           ["an ns form unwrapped from a top-level do"
            "(do (ns ai.m.c.ledger (:require [ai.m.c.report :as report])))\n"
            "(ns ai.m.c.ledger (:require [ai.m.c.report :as report]))\n"]
           ["an ns form unwrapped from a let, which ns-form does not read"
            "(let [] (ns ai.m.c.ledger (:require [ai.m.c.report :as report])))\n"
            "(ns ai.m.c.ledger (:require [ai.m.c.report :as report]))\n"]
           ["a reloaded alias-only binding rewritten as :as"
            "(ns ai.m.c.ledger (:require [ai.m.c.report :as-alias report :reload-all true]))\n"
            "(ns ai.m.c.ledger (:require [ai.m.c.report :as report]))\n"]
           ["a namespace quoted as data" "(ns ai.m.c.ledger)\n"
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
        (is (= [[":skipped" ["bb.edn"]]] (mapv (juxt :token :files) (:errors result)))))))
  (doseq [head ["quote" "comment"]]
    (testing (str "given the same rename while (" head " report), a prefix list loading " head ".report, is
                  rewritten as [" head ".report] → still denied")
      (let [carrier {(str "components/q/src/" head "/report.clj") (str "(ns " head ".report)\n(defn header [n] {:skipped n})")}
            result (check-after (merge (ledger-trap-files (str "(ns ai.m.c.ledger (:require (" head " report)))\n")) carrier)
                                (renamed-ledger (str "(ns ai.m.c.ledger (:require [" head ".report]))\n")))]
        (is (= [[":skipped" ["bb.edn"]]] (mapv (juxt :token :files) (:errors result))))))))

(deftest ^{:stratum 2} check-denies-a-rename-beside-more-routed-keys-than-the-cap
  (testing "given the rename beside 24 longer keys moved to a newly required namespace → :skipped is still searched"
    (let [moved (apply str (for [i (range 24)] (str " :moved-key-number-" i " 0")))
          ledger #(str "(ns ai.m.c.ledger" %1 ")\n(defn read-ledger [] " %2 ")")
          result (check-after (assoc (ledger-trap-files "") trap-ledger (ledger "" (str "{:entries [] :skipped 0" moved "}"))
                                     "components/c/src/ai/m/c/moved.clj" (str "(ns ai.m.c.moved)\n(defn base [] {" moved "})"))
                              {trap-ledger (ledger " (:require [ai.m.c.moved :as moved])" "(merge (moved/base) {:entries [] :torn-lines 0})")})]
      (is (= [[":skipped" ["bb.edn"]]] (mapv (juxt :token :files) (:errors result)))))))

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
            base (head-of dir)
            _ (.delete (java.io.File. dir cljc))
            _ (persist-attempt! dir (assoc (renamed-ledger header) clj report))
            result (check/check-stale-references
                    {:code/files []}
                    {:execution/worktree-path dir :execution/environment-metadata {:base-sha base}})]
        (is (false? (:passed? result)))
        (is (= [[":skipped" ["bb.edn"]]] (mapv (juxt :token :files) (:errors result))))))))

(deftest ^{:stratum 2} check-finds-an-importer-that-requires-through-a-prefix-list
  (testing "given the trap-bench rename and an importer requiring the family
            through a prefix list → it is stale"
    (let [consumer "components/r/src/ai/m/r/report.clj"
          result (check-after
                  (assoc (ledger-trap-files "(ns ai.m.c.ledger)\n")
                         consumer "(ns ai.m.r.report (:require (ai.m.c [interface :as c])))\n(defn n [] (:skipped (c/read-ledger)))")
                  (renamed-ledger "(ns ai.m.c.ledger)\n"))]
      (is (= [[":skipped" ["bb.edn" consumer]]] (mapv (juxt :token (comp sort :files)) (:errors result)))))))
