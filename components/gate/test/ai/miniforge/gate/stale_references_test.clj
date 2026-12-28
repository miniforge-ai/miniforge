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
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [ai.miniforge.gate.git-fixtures :refer [fifo-link! head-of persist-attempt!
                                                    relative-to-cwd temp-git-repo
                                                    without-blocking]]
            [ai.miniforge.gate.messages :as messages]
            [ai.miniforge.gate.registry :as registry]
            [ai.miniforge.gate.stale-references :as stale]
            [ai.miniforge.gate.stale-references.check :as check]
            [ai.miniforge.gate.stale-references.repo :as repo])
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

(def ^{:stratum 0} family-importer
  "A file that requires the monitor's `ai.m.llm` family and defs its own
   `retry-cap`: it holds the monitor var's name without reading that var."
  "components/agent/src/ai/m/agent/meta.clj")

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

(deftest ^{:stratum 0} content-tokens-skip-a-def-metadata-map
  (testing "a value in the def's metadata map is not its name"
    (let [tokens (stale/content-tokens "(def ^{:private true :stratum 0} ledger-cap 3)")]
      (is (contains? tokens "ledger-cap"))
      (is (not (contains? tokens "true")))))
  (testing "a map before a bare tag is skipped as well"
    (is (contains? (stale/content-tokens "(defn ^{:stratum 1} ^:private ledger-fold [] 1)")
                   "ledger-fold")))
  (testing "a name the capture cannot read gives none, not the map's value"
    (is (not (contains? (stale/content-tokens "(def ^{:dynamic true} *depth* 0)")
                        "true")))))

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
  (testing "no readable content before or after -> fail-open with the
            no-content warning"
    (let [dir (temp-git-repo {"a.clj" "(ns a)"})
          r (check/check-stale-references
             {:code/file-paths ["missing.clj"]}
             {:execution/worktree-path dir})]
      (is (true? (:passed? r)))
      (is (str/includes? (-> r :warnings first :message) "no readable content before or after")))))

(deftest ^{:stratum 0} test-a-worktree-that-is-not-a-git-repository-denies
  (testing "given the gate as registered on a worktree that is not a git repository → denied with the unfinished error"
    (let [dir (str (Files/createTempDirectory "stale-ref-nogit" (make-array FileAttribute 0)))
          r ((:check (registry/get-gate :stale-references))
             {:code/files [{:path "a.clj" :content "x" :action :modify}]}
             {:execution/worktree-path dir})]
      (is (false? (:passed? r)))
      (is (= [:stale-references-git-unfinished] (mapv :type (:errors r)))))))

(deftest ^{:stratum 0} test-a-producer-whose-lookup-fails-denies-as-unfinished
  (let [producer "(ns producer)\n(defn read-ledger [] {:skipped 0})\n"
        dir      (temp-git-repo {"src/producer.clj" producer
                                 "src/report.clj"   "(ns report (:require [producer :as p]))\n(defn n [] (p/read-ledger))\n"})
        locked   (fs/path dir "locked")]
    (try
      (fs/create-dirs locked)
      (spit (str (fs/path locked "producer.clj")) producer)
      (fs/delete (fs/path dir "src/producer.clj"))
      (fs/create-sym-link (fs/path dir "src/producer.clj") (fs/path locked "producer.clj"))
      (fs/set-posix-file-permissions locked "---------")
      (if (fs/executable? locked)
        (println "SKIPPED test-a-producer-whose-lookup-fails-denies-as-unfinished:"
                 "this process can search a directory with mode ---------, as root can")
        (testing "given the only changed file, a producer, made a link to an unchanged copy under a directory the reader cannot search → denied with the unfinished error, not skipped"
          (let [r ((:check (registry/get-gate :stale-references)) {} {:execution/worktree-path dir})]
            (is (false? (:passed? r)))
            (is (= [:stale-references-git-unfinished] (mapv :type (:errors r)))))))
      (finally
        (fs/set-posix-file-permissions locked "rwxr-xr-x")
        (fs/delete-tree dir)))))

(deftest ^{:stratum 0} test-a-change-with-content-before-or-after-is-checked
  (testing "given the only change, a producer deleted while a consumer still calls it → denied with a stale reference, not skipped"
    (let [dir (temp-git-repo {"src/producer.clj" "(ns producer)\n(defn read-ledger [] {:skipped 0})\n"
                              "src/report.clj"   "(ns report (:require [producer :as p]))\n(defn n [] (p/read-ledger))\n"})]
      (try
        (fs/delete (fs/path dir "src/producer.clj"))
        (let [r ((:check (registry/get-gate :stale-references)) {} {:execution/worktree-path dir})]
          (is (false? (:passed? r)))
          (is (= [:stale-reference] (mapv :type (:errors r)))))
        (finally (fs/delete-tree dir)))))
  (testing "given the only change, a new file the base lacks → passed with no skip warning"
    (let [dir (temp-git-repo {"src/report.clj" "(ns report)\n"})]
      (try
        (spit (str (fs/path dir "src/added.clj")) "(ns added)\n(defn f [] 1)\n")
        (is (= {:passed? true} ((:check (registry/get-gate :stale-references)) {} {:execution/worktree-path dir})))
        (finally (fs/delete-tree dir))))))

(deftest ^{:stratum 0} check-does-not-open-a-fifo
  (testing "given an untracked link to a FIFO in the worktree → the gate
            returns without opening it"
    (let [dir    (temp-git-repo {"src/producer.clj" "(ns producer)\n(def ledger {:skipped 0})"})
          fifo   (fifo-link! dir "src/pipe.clj")
          result (without-blocking fifo #(check/check-stale-references {:code/files []}
                                                                       {:execution/worktree-path dir}))]
      (is (true? (:passed? result))))))

(deftest ^{:stratum 0} check-warns-on-stale-consumer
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
      (is (true? (:passed? result)))
      (is (= [":skipped"] (mapv :token (:warnings result))))
      (is (= [[consumer]] (mapv :files (:warnings result)))))))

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
      (is (true? (:passed? result)))
      (is (= [[":ledger/skip" ["tasks/exact.clj"]]]
             (mapv (juxt :token :files) (:warnings result)))))))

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

(deftest ^{:stratum 0} check-lists-an-importer-requiring-through-a-prefix-list
  (testing "given a removed def name and an importer that requires its
            family through a prefix list → the importer is listed"
    (let [producer "components/c/src/ai/m/c/interface.clj"
          importer "components/r/src/ai/m/r/report.clj"
          dir (temp-git-repo
               {producer "(ns ai.m.c.interface)\n(defn read-ledger [] {})"
                importer "(ns ai.m.r.report (:require (ai.m.c [interface :as c])))\n(defn n [] (c/read-ledger))"})
          new-producer "(ns ai.m.c.interface)\n(defn load-ledger [] {})"
          _ (spit (str dir "/" producer) new-producer)
          result (check/check-stale-references
                  {:code/files [{:path producer :content new-producer :action :modify}]}
                  {:execution/worktree-path dir})]
      (is (false? (:passed? result)))
      (is (= [["read-ledger" [importer]]] (mapv (juxt :token :files) (:errors result)))))))

(deftest ^{:stratum 0} import-needles-open-a-prefix-list
  (testing "given a family → a dotted one also opens a prefix list; an undotted one would open calls"
    (is (= ["[a.b" "'a.b" "(a.b"] (stale/import-needles "a.b")))
    (is (= ["[producer" "'producer"] (stale/import-needles "producer")))))

(deftest ^{:stratum 0} check-denies-a-removed-def-and-warns-on-a-removed-keyword
  (testing "given one change that removes a def an importer calls and a key
            it reads → the def is an error, the key a warning"
    (let [producer "src/producer.clj"
          dir (temp-git-repo
               {producer "(ns producer)\n(defn read-ledger [] {:skipped 0})"
                "tasks/report.clj" "(ns report (:require [producer :as p]))\n(:skipped (p/read-ledger))"})
          new-producer "(ns producer)\n(defn load-ledger [] {:torn-lines 0})"
          _ (spit (str dir "/" producer) new-producer)
          result (check/check-stale-references
                  {:code/files [{:path producer :content new-producer :action :modify}]}
                  {:execution/worktree-path dir})]
      (is (false? (:passed? result)))
      (is (= ["read-ledger"] (mapv :token (:errors result))))
      (is (= [":skipped"] (mapv :token (:warnings result))))
      (is (str/starts-with? (-> result :warnings first :message)
                            (messages/t :stale-references/stale-keyword
                                        {:token ":skipped" :files "tasks/report.clj"}))))))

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
      (is (true? (:passed? result)))
      (is (= [[":skipped" [consumer]]]
             (mapv (juxt :token :files) (:warnings result))))
      (is (= [2] (mapv :line (-> result :warnings first :hits)))))))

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
    (is (= {:passed? true} result))))

(deftest ^{:stratum 0} check-judges-cumulative-worktree-diff-not-just-the-artifact
  (testing "an EMPTY-artifact retry is still flagged when the worktree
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
      (is (true? (:passed? result)))
      (is (= [":skipped"] (mapv :token (:warnings result)))))))

(deftest ^{:stratum 0} test-changed-paths-are-listed-as-named-on-disk
  (testing "given names git would quote or trim → they come back intact, NUL-delimited and untrimmed"
    (let [dir (temp-git-repo {"README.md" "x\n"})]
      (spit (str dir "/café.clj") "(ns cafe)\n")
      (spit (str dir "/ lead.clj") "(ns lead)\n")
      (spit (str dir "/README.md") "y\n")
      (is (= #{"README.md" "café.clj" " lead.clj"}
             (set (#'repo/worktree-changed-paths {} dir "HEAD")))))))

(deftest ^{:stratum 0} test-after-content-reads-under-the-worktree
  (testing "given an absolute path → it is read under the worktree, not from
            the host's root"
    (let [outside (temp-git-repo {"x.clj" "(ns outside)"})
          dir     (temp-git-repo {"README.md" "x\n"})]
      (is (= "x\n" (repo/after-content {} dir "README.md")))
      (is (nil? (repo/after-content {} dir (str outside "/x.clj"))))))
  (testing "given a relative worktree → it is resolved from the process
            directory once, as git resolves it"
    (let [dir      (temp-git-repo {"README.md" "x\n"})
          relative (relative-to-cwd dir)]
      (is (= "x\n" (repo/after-content {} relative "README.md"))))))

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
      (is (= {:passed? true}
             (check/check-stale-references
              artifact
              {:execution/worktree-path dir
               :execution/environment-metadata {:base-sha base}})))
      (is (= [":demo/message"]
             (mapv :token (:warnings (check/check-stale-references
                                      artifact
                                      {:execution/worktree-path dir}))))
          "without a base the gate falls back to HEAD, the committed attempt")))
  (testing "given a rename an earlier attempt committed → a later, empty
            retry is still flagged"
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
      (is (true? (:passed? result)))
      (is (= [":skipped"] (mapv :token (:warnings result)))))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} check-removed-retry-cap
  "Run the gate on a change that removes the monitor's `retry-cap`, def'd
   by DEF-FORM, while `family-importer` defs a `retry-cap` of its own."
  [def-form]
  (let [producer "components/llm/src/ai/m/llm/monitor.clj"
        before (str "(ns ai.m.llm.monitor)\n" def-form "\n(defn create [] retry-cap)")
        after "(ns ai.m.llm.monitor)\n(defn create [] 3)"
        importer (str "(ns ai.m.agent.meta (:require [ai.m.llm.monitor :as m]))\n"
                      "(def retry-cap 3)\n(defn start [] (m/create))")
        dir (temp-git-repo {producer before family-importer importer})]
    (spit (str dir "/" producer) after)
    (check/check-stale-references
     {:code/files [{:path producer :content after :action :modify}]}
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
                                                  "the terminal status")]))))
  (testing "deleting a def with a metadata map does not remove the map's value"
    (is (not-any? #{"true"}
                  (stale/removed-tokens ["(def ^{:private true :stratum 0} ledger-cap 3)"]
                                        [""])))))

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

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} check-passes-a-removed-private-def
  (testing "given a removed private def and an importer of its family that
            defs its own var of that name → nothing is listed"
    (doseq [def-form ["(def ^:private retry-cap 3)"
                      "(def ^{:stratum 0 :private true} retry-cap 3)"
                      "(defn retry-cap {:private true} [] 3)"
                      "(defn retry-cap ([] 3) {:private true})"]]
      (is (= {:passed? true} (check-removed-retry-cap def-form)) def-form)))
  (testing "given the same removal of a def Clojure makes public, or whose :private is an
            expression Clojure evaluates → the importer is listed"
    (doseq [def-form ["(def retry-cap 3)"
                      "(defn ^:private retry-cap {:private false} [] 3)"
                      "(def ^{:private (identity false)} retry-cap 3)"]]
      (is (= [["retry-cap" [family-importer]]]
             (mapv (juxt :token :files) (:errors (check-removed-retry-cap def-form))))
          def-form))))
