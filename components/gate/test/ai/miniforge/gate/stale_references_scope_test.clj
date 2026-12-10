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
(ns ai.miniforge.gate.stale-references-scope-test
  "Consumer scoping and per-family removal for the contract-drift gate.
   The end-to-end fixture is trap-bench repair series 3, rep rs1, as
   recorded: producer renamed, a changed test keeping the old keyword
   in another sense, the bb.edn consumer requiring the interface and
   still reading the old key, and an unrelated file using the same bare
   keyword with no import of the family."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [ai.miniforge.gate.git-fixtures :refer [temp-git-repo]]
            [ai.miniforge.gate.stale-references :as stale]
            [ai.miniforge.gate.stale-references.check :as check]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} ns-name-and-family
  (is (= "ai.miniforge.codex-gap.ledger"
         (stale/ns-name-of "(ns ai.miniforge.codex-gap.ledger\n  \"doc\"\n  (:require [x]))")))
  (is (= "ai.miniforge.codex-gap.ledger"
         (stale/ns-name-of "(ns ^{:stratum 0} ai.miniforge.codex-gap.ledger)")))
  (is (nil? (stale/ns-name-of "{:tasks {codex-gap-report {:doc \"x\"}}}")))
  (is (= "ai.miniforge.codex-gap" (stale/namespace-family "ai.miniforge.codex-gap.ledger")))
  (is (= "producer" (stale/namespace-family "producer"))))

(deftest ^{:stratum 0} test-path-detection
  (is (true? (stale/test-path? "components/codex-gap/test/ai/miniforge/codex_gap/interface_test.clj")))
  (is (true? (stale/test-path? "src/foo_test.clj")))
  (is (false? (stale/test-path? "components/codex-gap/src/ai/miniforge/codex_gap/ledger.clj")))
  (is (false? (stale/test-path? "bb.edn"))))

(deftest ^{:stratum 0} namespaced-keyword-detection
  (is (true? (stale/namespaced-keyword? ":ledger/skipped")))
  (is (false? (stale/namespaced-keyword? ":skipped")))
  (is (false? (stale/namespaced-keyword? "read-ledger"))))

(deftest ^{:stratum 0} producer-families-groups-non-test-namespaced-files
  (let [before-of {"components/c/src/ai/m/c/ledger.clj" "(ns ai.m.c.ledger)"
                   "components/c/src/ai/m/c/report.clj" "(ns ai.m.c.report)"
                   "components/c/test/ai/m/c/ledger_test.clj" "(ns ai.m.c.ledger-test)"
                   "bb.edn" "{:tasks {}}"}
        families (stale/producer-families (keys before-of) before-of)]
    (is (= ["ai.m.c"] (keys families)))
    (is (= 2 (count (get-in families ["ai.m.c" :befores]))))
    (is (= #{"components/c/src/ai/m/c/ledger.clj" "components/c/src/ai/m/c/report.clj"}
           (set (get-in families ["ai.m.c" :paths]))))))

(deftest ^{:stratum 0} component-dir-of-paths
  (is (= "components/codex-gap/" (stale/component-dir "components/codex-gap/src/ai/miniforge/codex_gap/ledger.clj")))
  (is (= "bases/cli/" (stale/component-dir "bases/cli/src/x.clj")))
  (is (nil? (stale/component-dir "bb.edn"))))

(deftest ^{:stratum 0} rs1-shape-flags-only-the-importing-consumer
  (testing "a changed test keeping :skipped in another sense does not
            hide the producer's removal, and a stranger using :skipped
            without importing the family is not reported"
    (let [producer "components/codex-gap/src/ai/miniforge/codex_gap/ledger.clj"
          test-file "components/codex-gap/test/ai/miniforge/codex_gap/interface_test.clj"
          consumer "bb.edn"
          stranger "components/gate/src/ai/miniforge/gate/other.clj"
          dir (temp-git-repo
               {producer "(ns ai.miniforge.codex-gap.ledger)\n(defn read-ledger [] {:entries [] :skipped 0})"
                test-file "(ns ai.miniforge.codex-gap.interface-test)\n(is (= {:status :skipped} (pin)))\n(is (= 0 (:skipped (read))))"
                consumer "{:tasks {report {:requires ([ai.miniforge.codex-gap.interface :as codex-gap])\n :task (:skipped (codex-gap/read-ledger d))}}}"
                stranger "(ns ai.miniforge.gate.other)\n(def r {:status :skipped})"})
          new-producer "(ns ai.miniforge.codex-gap.ledger)\n(defn read-ledger [] {:entries [] :torn-lines 0})"
          new-test "(ns ai.miniforge.codex-gap.interface-test)\n(is (= {:status :skipped} (pin)))\n(is (= 0 (:torn-lines (read))))"
          _ (spit (str dir "/" producer) new-producer)
          _ (spit (str dir "/" test-file) new-test)
          result (check/check-stale-references
                  {:code/files [{:path producer :content new-producer :action :modify}
                                {:path test-file :content new-test :action :modify}]}
                  {:execution/worktree-path dir})]
      (is (false? (:passed? result)))
      (is (= [{:token ":skipped" :family "ai.miniforge.codex-gap" :files [consumer]}]
             (mapv #(select-keys % [:token :family :files]) (:errors result))))
      (testing "the message carries the consumer's first matching line"
        (let [{:keys [hits message]} (first (:errors result))]
          (is (= [{:file consumer :line 2 :text ":task (:skipped (codex-gap/read-ledger d))}}}"}] hits))
          (is (str/includes? message (str "  - " consumer ":2: :task (:skipped"))))))))

(deftest ^{:stratum 0} same-component-siblings-and-tests-are-not-importers
  (testing "rt3: a sibling in the producer's component using the keyword in
            another sense, and a test fixture quoting the require form,
            kept denying after the real consumer was fixed"
    (let [producer "components/c/src/ai/m/c/ledger.clj"
          sibling "components/c/src/ai/m/c/classify.clj"
          fixture "components/gate/test/ai/m/gate/scope_test.clj"
          consumer "components/other/src/ai/m/other/report.clj"
          dir (temp-git-repo
               {producer "(ns ai.m.c.ledger)\n(defn read [] {:skipped 0})"
                sibling "(ns ai.m.c.classify (:require [ai.m.c.ledger]))\n(def r {:status :skipped})"
                fixture "(ns ai.m.gate.scope-test)\n(def s \"[ai.m.c.interface :as c] :skipped\")"
                consumer "(ns ai.m.other.report (:require [ai.m.c.ledger :as l]))\n(:skipped (l/read))"})
          new-producer "(ns ai.m.c.ledger)\n(defn read [] {:torn-lines 0})"
          _ (spit (str dir "/" producer) new-producer)
          result (check/check-stale-references
                  {:code/files [{:path producer :content new-producer :action :modify}]}
                  {:execution/worktree-path dir})]
      (is (false? (:passed? result)))
      (is (= [[consumer]] (mapv :files (:errors result)))))))

(deftest ^{:stratum 0} prose-mention-of-the-family-is-not-an-import
  (testing "rt1: a docstring naming the namespace and a fixture quoting it
            were listed next to the real consumer; only require forms count"
    (let [producer "src/ai/m/c/ledger.clj"
          prose "src/ai/other/gate.clj"
          quoted "src/ai/other/loader.clj"
          dir (temp-git-repo
               {producer "(ns ai.m.c.ledger)\n(defn read [] {:skipped 0})"
                prose "(ns ai.other.gate\n  \"Enforces ai.m.c contracts\")\n(def r {:status :skipped})"
                quoted "(ns ai.other.loader)\n(require 'ai.m.c.ledger)\n(get (read) :skipped)"})
          new-producer "(ns ai.m.c.ledger)\n(defn read [] {:torn-lines 0})"
          _ (spit (str dir "/" producer) new-producer)
          result (check/check-stale-references
                  {:code/files [{:path producer :content new-producer :action :modify}]}
                  {:execution/worktree-path dir})]
      (is (false? (:passed? result)))
      (is (= [[quoted]] (mapv :files (:errors result)))))))

(deftest ^{:stratum 0} namespaced-keyword-is-searched-repo-wide
  (let [producer "src/ai/m/c/ledger.clj"
        consumer "src/ai/m/other/reader.clj"
        dir (temp-git-repo
             {producer "(ns ai.m.c.ledger)\n(defn read [] {:ledger/skipped 0})"
              consumer "(ns ai.m.other.reader)\n(get {} :ledger/skipped)"})
        new-producer "(ns ai.m.c.ledger)\n(defn read [] {:ledger/torn-lines 0})"
        _ (spit (str dir "/" producer) new-producer)
        result (check/check-stale-references
                {:code/files [{:path producer :content new-producer :action :modify}]}
                {:execution/worktree-path dir})]
    (is (false? (:passed? result)))
    (is (= [":ledger/skipped"] (mapv :token (:errors result))))
    (is (= [[consumer]] (mapv :files (:errors result))))))

(deftest ^{:stratum 0} family-without-importers-passes
  (let [producer "src/ai/m/c/ledger.clj"
        stranger "src/ai/m/other/x.clj"
        dir (temp-git-repo
             {producer "(ns ai.m.c.ledger)\n(defn read [] {:skipped 0})"
              stranger "(ns ai.m.other.x)\n(def r {:status :skipped})"})
        new-producer "(ns ai.m.c.ledger)\n(defn read [] {:torn-lines 0})"
        _ (spit (str dir "/" producer) new-producer)
        result (check/check-stale-references
                {:code/files [{:path producer :content new-producer :action :modify}]}
                {:execution/worktree-path dir})]
    (is (true? (:passed? result)))))

(deftest ^{:stratum 0} renamed-family-with-no-remaining-mention-does-not-go-repo-wide
  (testing "the old family string vanishes from the worktree with the
            rename, so its consumer search has no matches at all; that
            is an empty scope, not a repo-wide one"
    (let [producer "src/ai/old/c/ledger.clj"
          stranger "src/ai/other/x.clj"
          dir (temp-git-repo
               {producer "(ns ai.old.c.ledger)\n(defn read [] {:skipped 0})"
                stranger "(ns ai.other.x)\n(def r {:status :skipped})"})
          new-producer "(ns ai.new.c.ledger)\n(defn read [] {:torn-lines 0})"
          _ (spit (str dir "/" producer) new-producer)
          result (check/check-stale-references
                  {:code/files [{:path producer :content new-producer :action :modify}]}
                  {:execution/worktree-path dir})]
      (is (true? (:passed? result))))))

(deftest ^{:stratum 0} key-kept-in-a-sibling-in-another-sense-still-flags-the-consumer
  (testing "ru3d: report.clj kept :skipped as a message-template key while
            ledger.clj renamed its result key; the consumer is still stale
            and the error says where the token survives"
    (let [ledger "components/c/src/ai/m/c/ledger.clj"
          report "components/c/src/ai/m/c/report.clj"
          consumer "bb.edn"
          dir (temp-git-repo
               {ledger "(ns ai.m.c.ledger)\n(defn read-ledger [] {:entries [] :skipped 0})"
                report "(ns ai.m.c.report (:require [ai.m.c.ledger :as l]))\n(defn header [] (t :h {:skipped (:skipped (l/read-ledger))}))"
                consumer "{:tasks {r {:requires ([ai.m.c.interface :as c]) :task (:skipped (c/read-ledger d))}}}"})
          new-ledger "(ns ai.m.c.ledger)\n(defn read-ledger [] {:entries [] :torn-lines 0})"
          new-report "(ns ai.m.c.report (:require [ai.m.c.ledger :as l]))\n(defn header [] (t :h {:skipped (:torn-lines (l/read-ledger))}))"
          _ (spit (str dir "/" ledger) new-ledger)
          _ (spit (str dir "/" report) new-report)
          result (check/check-stale-references
                  {:code/files [{:path ledger :content new-ledger :action :modify}
                                {:path report :content new-report :action :modify}]}
                  {:execution/worktree-path dir})
          err (first (:errors result))]
      (is (false? (:passed? result)))
      (is (= ":skipped" (:token err)))
      (is (= [consumer] (:files err)))
      (is (= [report] (:survives-in err)))
      (is (str/includes? (:message err) "still appears in")))))

(deftest ^{:stratum 0} import-needles-open-a-prefix-list-for-a-dotted-family
  (is (= ["[a.b" "'a.b" "(a.b"] (stale/import-needles "a.b")))
  (is (= ["[producer" "'producer"] (stale/import-needles "producer"))
      "an undotted family would also open every call to a function of that name"))

(deftest ^{:stratum 0} prefix-list-importer-is-a-consumer
  (testing "given a consumer that requires the family through a prefix list → it is stale"
    (let [producer "src/ai/m/c/ledger.clj"
          consumer "src/ai/m/other/report.clj"
          dir (temp-git-repo
               {producer "(ns ai.m.c.ledger)\n(defn read [] {:skipped 0})"
                consumer "(ns ai.m.other.report (:require (ai.m.c [ledger :as l])))\n(:skipped (l/read))"})
          new-producer "(ns ai.m.c.ledger)\n(defn read [] {:torn-lines 0})"
          _ (spit (str dir "/" producer) new-producer)
          result (check/check-stale-references
                  {:code/files [{:path producer :content new-producer :action :modify}]}
                  {:execution/worktree-path dir})]
      (is (false? (:passed? result)))
      (is (= [[consumer]] (mapv :files (:errors result)))))))

(defn ^{:stratum 0} candidate-tokens
  "The tokens `check/removed-per-file` keeps as candidates when the change
   re-routed none."
  [befores paths after-of]
  (:candidates (check/removed-per-file befores paths after-of (constantly (constantly nil)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} removed-per-file-judges-each-producer-alone
  (is (= [":skipped"]
         (candidate-tokens ["{:skipped 0}" "{:x 1 :skipped 2}"]
                           ["a.clj" "b.clj"]
                           {"a.clj" "{:torn-lines 0}" "b.clj" "{:x 1 :skipped 2}"}))
      "removed from a.clj even though b.clj still has it"))

(deftest ^{:stratum 1} deleted-producer-loses-every-token
  (is (= [":skipped"]
         (candidate-tokens ["{:skipped 0}"] ["gone.clj"] {}))
      "no after-content means every token of the before is removed"))
