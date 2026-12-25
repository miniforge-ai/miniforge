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
(ns ai.miniforge.gate.stale-references-produced-test
  "The :stale-references gate counts the keywords a producer writes or
   takes as its API, not the ones it only reads or passes on."
  (:require [clojure.test :refer [deftest is testing]]
            [ai.miniforge.gate.git-fixtures :refer [temp-git-repo]]
            [ai.miniforge.gate.stale-references :as stale]
            [ai.miniforge.gate.stale-references.check :as check]
            [ai.miniforge.gate.stale-references.produced :as produced]
            [ai.miniforge.gate.stale-references.unevaluated :as unevaluated]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} produced-in
  "The tokens of SRC that SRC produces, of those found in its code,
   read without the forms it never evaluates
   (`unevaluated/evaluated-text`), as `stale/removed-tokens` reads them."
  [src]
  (produced/tokens (unevaluated/evaluated-text src) (stale/content-tokens (stale/code-text src))))

(def ^{:stratum 0} unreadable-tails
  "Text edamame cannot read after a readable form: an unclosed form, a bad
   string escape, a regex that does not compile, a radix number with a digit
   its radix lacks, a ratio over zero, a dispatch on a number."
  ["(" "\"\\q\"" "#\"[\"" "2r102" "1/0" "#14"])

(def ^{:stratum 0} sub-workflow-path
  "A producer that reads another component's result, as finding 83's
   dag_sub_workflow.clj did."
  "components/workflow/src/workflow/sub.clj")

(def ^{:stratum 0} sub-workflow-src
  "`sub-workflow-path`'s content at the base: one read of `:data`, beside
   a set of strings that blanked strings (`code-text`) would make a set
   with a duplicate."
  "(ns workflow.sub)\n(def exts #{\"clj\" \"cljs\"})\n(defn branch-of [result] (:branch (:data result)))")

(def ^{:stratum 0} sub-workflow-after
  "`sub-workflow-path` once it reads the result through an accessor."
  "(ns workflow.sub)\n(def exts #{\"clj\" \"cljs\"})\n(defn branch-of [result] (dag/branch result))")

(def ^{:stratum 0} literals-distinct-by-alias-or-tag
  "Producer heads holding a set whose elements differ only by alias or by
   tag, which an unresolving read could collapse into duplicates."
  ["(ns a (:require [x.y :as a] [x.z :as b]))\n(def s #{::a/k ::b/k})"
   "(ns a)\n(def s #{#inst \"2026-01-01\" \"2026-01-01\"})"])

(def ^{:stratum 0} importer-src
  "A file importing the producer's family that builds its own `:data` map."
  "(ns cli.run (:require [workflow.sub :as sub]))\n(defn failure [e] {:data (ex-data e)})")

(def ^{:stratum 0} check-src
  "A producer whose fn destructures `:status` by symbol, which no keyword
   literal names, beside `sub-workflow-src`'s set of strings."
  "(ns workflow.sub)\n(def exts #{\"clj\" \"cljs\"})\n(defn check [{:keys [status]}] status)")

(def ^{:stratum 0} check-renamed
  "`check-src` once its fn destructures `:state` instead."
  "(ns workflow.sub)\n(def exts #{\"clj\" \"cljs\"})\n(defn check [{:keys [state]}] state)")

(def ^{:stratum 0} keys-behind-conditionals
  "Fns whose `:keys` vector a reader conditional chooses, or fills, which
   only each platform's read gives as a vector of symbols."
  ["(defn check [{:keys #?(:clj [status] :cljs [state])}] nil)"
   "(defn check [{:keys [#?(:clj status :cljs state)]}] nil)"])

(def ^{:stratum 0} caller-src
  "A file importing the producer's family that passes `:status` to it."
  "(ns cli.run (:require [workflow.sub :as sub]))\n(defn run [] (sub/check {:status 1}))")

(def ^{:stratum 0} rich-comment-path
  "A producer with a rich comment, as finding 55b's phase interface.clj."
  "components/phase/src/phase/api.clj")

(def ^{:stratum 0} rich-comment-src
  "`rich-comment-path`'s content at the base: a rich comment whose example
   call writes keywords and defs a name, beside one fn."
  (str "(ns phase.api)\n(defn interceptor [m] {:phase m})\n"
       "(comment\n  (interceptor {:gates [:syntax :lint :no-secrets] :budget {:tokens 50000}})\n"
       "  (def workflow {:workflow/id :test}))"))

(def ^{:stratum 0} rich-comment-removed
  "`rich-comment-src` with its rich comment deleted."
  "(ns phase.api)\n(defn interceptor [m] {:phase m})")

(def ^{:stratum 0} gates-caller-src
  "A file importing the producer's family that writes `:gates`, `:budget`,
   `:tokens` and `:syntax` in its own data, and defs a `workflow` of its
   own."
  "(ns cli.gates (:require [phase.api :as api]))\n(def workflow {:gates [:syntax] :budget {:tokens 1}})")

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} names-hold-every-keyword-and-destructured-key
  (testing "given keys destructured in a let or behind a reader conditional → each is named"
    (is (= #{":keys" ":class"} (produced/names "(defn render [opts] (let [{:keys [class]} opts] class))")))
    (is (= #{":clj" ":keys" ":status"} (produced/names "#?(:clj (defn f [{:keys [status]}] status))")))
    (doseq [src keys-behind-conditionals]
      (is (= #{":clj" ":cljs" ":keys" ":status" ":state"} (produced/names src)))))
  (testing "given content edamame cannot read → no keyword is named"
    (is (= #{} (produced/names "(defn f [{:keys [status]}] status")))))

(def ^{:stratum 1} check-extended
  "`check-src` with a fn added beside the unchanged one."
  (str check-src "\n(defn ready? [m] (check m))"))

(deftest ^{:stratum 1} written-keywords-are-produced
  (testing "given keywords written as data → each is produced"
    (is (= #{":status" ":skipped"} (produced-in "(defn f [] {:status :skipped})")))
    (is (= #{":skipped" ":count"}
           (produced-in "(defn f [m] (-> m (assoc :skipped 1) (update :count inc)))")))
    (is (= #{":handler" "register!"} (produced-in "(defn register! [f] (swap! registry assoc :handler f))")))
    (is (= #{":pending" ":done" "statuses"} (produced-in "(def statuses #{:pending :done})")))
    (is (= #{":one" ":two"} (produced-in "(defn f ([a] {:one a}) ([a b] {:two b}))")))
    (is (= #{":klj" ":kljs"} (produced-in "#?(:clj {:klj 1} :cljs {:kljs 2})")))
    (is (= #{":kind" ":fast" ":slow"} (produced-in "{:kind #?(:clj :fast :default :slow)}"))))
  (testing "given quoted data written as a value → its keywords are produced"
    (is (= #{":pending" ":done" "statuses"} (produced-in "(def statuses '[:pending :done])")))
    (is (= #{":first" ":second" "order"} (produced-in "(def order '(:first :second))"))))
  (testing "given a branch written as a value → its values are produced, its tests and test constants not"
    (is (= #{":status" ":pending" ":done"} (produced-in "(defn f [ok?] {:status (if ok? :pending :done)})")))
    (is (= #{":skipped" ":entries"} (produced-in "(defn f [m ok?] (assoc m (if ok? :skipped :entries) 0))")))
    (is (= #{":size" ":big" ":none"} (produced-in "(defn f [n] {:size (cond (pos? n) :big :else :none)})")))
    (is (= #{":status" ":ready" ":fallback"} (produced-in "(defn f [x] {:status (condp = x :first :>> identity :second :ready :fallback)})")))
    (is (= #{":v" ":alpha" ":omega"} (produced-in "(defn f [k] {:v (case k :key :alpha :omega)})"))))
  (testing "given a written map whose entries look like destructuring → its keywords are produced"
    (is (= #{":keys" ":skipped" ":status" ":ready" "options"}
           (produced-in "(def options {:keys [:skipped] :status :ready})")))
    (is (= #{":durable" ":fsync" "observers"} (produced-in "(def observers {[:durable :fsync] identity})")))
    (is (= #{":roles" ":verifier"} (produced-in "(defn f [reader] {:roles {reader :verifier}})"))))
  (testing "given a returned map with a symbol key beside other keys, which no destructuring map can have → its keywords are produced"
    (is (= #{":success?" ":error" "failure"} (produced-in "(defn failure [data-key e] {:success? false data-key nil :error e})"))))
  (testing "given a tagged literal's payload or a map that is a fn's whole body → its keywords are produced"
    (is (= #{":mode" ":fast" "config"} (produced-in "(def config #my/config {:mode :fast})")))
    (is (= #{":pre"} (produced-in "(defn f [x] {:pre [(some? x)]})")))
    (is (= #{":pending" ":done" "statuses"} (produced-in "(def statuses #my/statuses (:pending :done))"))))
  (testing "given reader conditionals around a signature, arities, clauses or each other → each platform's keys are produced"
    (is (= #{":skipped" ":ignored" ":result"} (produced-in "(defn f #?(:clj [{x :skipped}] :cljs [{x :ignored}]) {:result x})")))
    (is (= #{":one" ":two"} (produced-in "(defn g #?@(:clj [([x] {:one x}) ([x y] {:two y})] :cljs [([x] {:one x})]))")))
    (is (= #{":v" ":ready" ":done" ":fallback"} (produced-in "(defn f [ok?] {:v (cond #?@(:clj [ok? :ready] :cljs [ok? :done]) :else :fallback)})")))
    (is (= #{":v" ":ready" ":idle" ":fallback"} (produced-in "(defn f [k] {:v (case k #?@(:clj [:on :ready]) :off :idle :fallback)})")))
    (is (= #{":solo" ":both"} (produced-in "#?(:clj #?(:bb {:both 1} :clj {:solo 2}))"))))
  (testing "given a `#?@` whose branch is no list, which Clojure refuses to splice → it is read as one form"
    (is (= #{":solo" "modes"} (produced-in "(def modes [#?@(:clj :solo)])")))))

(deftest ^{:stratum 1} private-def-names-are-not-produced
  (testing "given a name def'd privately → it is not produced; a public def beside it is"
    (is (= #{"run-all"} (produced-in "(defn- helper [] 1)\n(defn run-all [] (helper))")))
    (is (= #{"run-all"} (produced-in "(def ^{:stratum 0} ^:private cap 3)\n(defn run-all [] cap)")))
    (is (= #{"run-all"} (produced-in "(def ^{:stratum 0 :private true} cap 3)\n(defn ^:private load! [] cap)\n(defn run-all [] (load!))"))))
  (testing "given a fn made private by an attr map, after a docstring or its arities, or by a reader
            conditional every platform reads as true → it is not produced"
    (is (= #{"run-all"} (produced-in "(defn helper {:private true} [] 1)\n(defn run-all [] (helper))")))
    (is (= #{"run-all"} (produced-in "(defmacro helper \"Doc.\" {:private true} [] 1)\n(defn run-all [] (helper))")))
    (is (= #{"run-all"} (produced-in "(defn helper ([] 1) {:private true})\n(defn run-all [] (helper))")))
    (is (= #{"run-all"} (produced-in "(defn helper {:private #?(:clj true :default true)} [] 1)\n(defn run-all [] (helper))"))))
  (testing "given metadata Clojure merges to public: an attr map's :private false over the name's, a
            platform that reads false, or a single-arity body map → the name is produced"
    (is (contains? (produced-in "(defn ^:private helper {:private false} [] 1)") "helper"))
    (is (contains? (produced-in "(defn- helper {:private false} [] 1)") "helper"))
    (is (contains? (produced-in "(defn helper {:private #?(:clj false :default false)} [] 1)") "helper"))
    (is (contains? (produced-in "(defn helper {:private #?(:clj true :default false)} [] 1)") "helper"))
    (is (contains? (produced-in "(defn helper [] {:private true})") "helper")))
  (testing "given :private written as an expression Clojure evaluates, or as a reader conditional in
            the name's metadata → the name is produced, whatever the value evaluates to"
    (is (contains? (produced-in "(defn ^{:stratum 0 :private #?(:clj false :default false)} helper [] 1)") "helper"))
    (is (contains? (produced-in "(defn helper {:private (identity false)} [] 1)") "helper"))
    (is (contains? (produced-in "(def ^{:private (identity false)} helper 1)") "helper"))
    (is (contains? (produced-in "(defn helper {:private (identity true)} [] 1)") "helper")))
  (testing "given a private def inside a reader conditional → it is not produced"
    (is (= #{"run-all"} (produced-in "#?(:clj (defn- helper [] 1))\n(defn run-all [] 1)"))))
  (testing "given a name also def'd publicly, in another branch or beside quoted data, or a def whose value is a map → it is produced"
    (is (= #{"helper"} (produced-in "#?(:clj (defn- helper [] 1) :cljs (defn helper [] 1))")))
    (is (= #{"helper" "example"} (produced-in "(defn helper [] 1)\n(def example '(defn- helper [] 2))")))
    (is (= #{"cap" ":private"} (produced-in "(def cap {:private true})")))))

(deftest ^{:stratum 1} api-keywords-are-produced
  (testing "given keys a fn destructures and a defmethod dispatch value → each is produced"
    (is (= #{":name" ":id"} (produced-in "(defn f [{n :name :keys [:id] :as m}] n)")))
    (is (= #{":status" "check"} (produced-in "(defn check [{:keys [status]}] status)")))
    (is (= #{":run/id" ":run/kind"} (produced-in "(defn f [{:keys [run/id] :run/keys [kind]}] [id kind])")))
    (is (= #{":skipped"} (produced-in "(defmethod handle :skipped [x] x)")))
    (is (= #{":skipped" ":ignored"} (produced-in "(defn f [#?(:clj {x :skipped} :cljs {x :ignored})] x)"))))
  (testing "given a :keys vector holding a string and a number → only its symbol's key is produced"
    (is (= #{":id"} (produced-in "(defn f [{:keys [\"s\" 1 id]}] (get m :id id))"))))
  (testing "given keys a namespaced map writes → each is produced, an auto-resolved key not"
    (is (= #{":run/kind" ":batch" "defaults"} (produced-in "(def defaults #:run{:kind :batch})")))
    (is (= #{} (produced-in "(defn f [{::keys [id] :keys [::kind]}] [id kind])")))))

(deftest ^{:stratum 1} read-keywords-are-not-produced
  (testing "given keywords only read or passed to a function → none is produced"
    (is (= #{"branch-of" "exts"} (produced-in sub-workflow-src)))
    (is (= #{} (produced-in "(defn f [r] (get-in r [:alpha :beta]))")))
    (is (= #{} (produced-in "(let [{d :data} r] d)")))
    (is (= #{} (produced-in "(response/throw-anomaly! :anomalies/fault \"x\")")))
    (is (= #{} (produced-in "(ns a.b {:no-doc true} (:require [c.d :as e]))"))))
  (testing "given a branch, a case or quoted data that is only read → no keyword is produced"
    (is (= #{} (produced-in "(defn f [m ok?] (get m (if ok? :alpha :beta)))")))
    (is (= #{":v"} (produced-in "(defn f [k] {:v (case k :alpha 1 2)})")))
    (is (= #{} (produced-in "(defn f [k] (contains? '#{:alpha :beta} k))")))
    (is (= #{} (produced-in "(defn f [k] (contains? #my/statuses (:alpha :beta) k))"))))
  (testing "given a fn's attr map and condition map → their keys are not produced"
    (is (= #{"check"} (produced-in "(defn check {:no-doc true} [x] x)")))
    (is (= #{"check"} (produced-in "(defn check [x] {:pre [(some? x)]} x)")))))

(deftest ^{:stratum 1} rich-comment-produces-nothing
  (testing "given keywords written and a name def'd only in a rich comment → none is produced"
    (is (= #{":phase" "interceptor"} (produced-in rich-comment-src))))
  (testing "given a keyword and a def both in the code and in a rich comment → each is produced"
    (is (= #{":kind" "limits"} (produced-in "(def limits {:kind 1})\n(comment (def limits {:kind 2}))"))))
  (testing "given a rich comment deleted → no token is removed"
    (is (= [] (stale/removed-tokens [rich-comment-src] [rich-comment-removed]))))
  (testing "given a rich comment holding a discarded def deleted → its name is not removed"
    (is (= [] (stale/removed-tokens ["(ns a)\n(defn run [] 1)\n(comment #_(def workflow {}))"]
                                    ["(ns a)\n(defn run [] 1)"]))))
  (testing "given rich comments deleted, one holding a char outside the BMP → no token is removed"
    (is (= [] (stale/removed-tokens ["(ns a)\n(comment \"\uD83D\uDE00\")\n(comment (def workflow {}))"] ["(ns a)"]))))
  (testing "given a key the code stops writing beside a deleted rich comment → that key is removed"
    (is (= [":phase"] (stale/removed-tokens [rich-comment-src]
                                            ["(ns phase.api)\n(defn interceptor [m] {:stage m})"])))))

(deftest ^{:stratum 1} unreadable-content-keeps-every-token
  (testing "given content edamame cannot read → every token counts"
    (is (= #{":kind" ":data"} (produced-in "(defn g [r] (:kind (:data r)"))))
  (testing "given each kind of text edamame cannot read → every token counts, none is named, none removed"
    (doseq [src (map #(str "(defn g [r] (:kind (:data r)))\n" %) unreadable-tails)]
      (is (= #{":kind" ":data"} (produced-in src)))
      (is (= #{} (produced/names src)))
      (is (= [] (stale/removed-tokens [src] [src]))))))

(deftest ^{:stratum 1} removed-read-is-not-removed
  (testing "given a producer that stops reading a key → no token is removed"
    (is (= [] (stale/removed-tokens [sub-workflow-src] [sub-workflow-after]))))
  (testing "given a set distinct only by alias or tag beside a removed read → no token is removed"
    (doseq [head literals-distinct-by-alias-or-tag]
      (is (= [] (stale/removed-tokens [(str head "\n(defn g [r] (:data r))")] [(str head "\n(defn g [r] r)")])))))
  (testing "given a producer that renames a key it writes → the old key is removed"
    (is (= [":skipped"] (stale/removed-tokens ["(defn f [] {:skipped 0})"]
                                              ["(defn f [] {:torn-lines 0})"]))))
  (testing "given renames behind reader conditionals → a renamed key or value is removed, a renamed test not"
    (is (= [":skipped" ":status"] (stale/removed-tokens ["(defn f #?(:clj [{x :skipped}] :cljs [x]) {:status x})"]
                                                        ["(defn f #?(:clj [{x :torn}] :cljs [x]) {:state x})"])))
    (is (= [":ready"] (stale/removed-tokens ["(defn f [k] {:v (case k #?@(:clj [:on :ready]) :off :idle)})"]
                                            ["(defn f [k] {:v (case k #?@(:clj [:on :armed]) :off :idle)})"])))
    (is (= [] (stale/removed-tokens ["(defn f [k] {:v (case k #?@(:clj [:on :ready]) :off :idle)})"]
                                    ["(defn f [k] {:v (case k #?@(:clj [:on :ready]) :disabled :idle)})"])))))

(deftest ^{:stratum 1} check-passes-a-removed-read
  (testing "given finding 83's shape, a removed read of a key that importers
            build in their own maps → the gate passes"
    (let [dir    (temp-git-repo {sub-workflow-path sub-workflow-src
                                 "components/cli/src/cli/run.clj" importer-src})
          _      (spit (str dir "/" sub-workflow-path) sub-workflow-after)
          result (check/check-stale-references
                  {:code/files [{:path sub-workflow-path :content sub-workflow-after :action :modify}]}
                  {:execution/worktree-path dir})]
      (is (= {:passed? true} result)))))

(deftest ^{:stratum 1} check-passes-a-deleted-rich-comment
  (testing "given finding 55b's shape, a deleted rich comment whose keywords and
            def an importer also writes → the gate passes"
    (let [dir    (temp-git-repo {rich-comment-path rich-comment-src
                                 "components/cli/src/cli/gates.clj" gates-caller-src})
          _      (spit (str dir "/" rich-comment-path) rich-comment-removed)
          result (check/check-stale-references
                  {:code/files [{:path rich-comment-path :content rich-comment-removed :action :modify}]}
                  {:execution/worktree-path dir})]
      (is (= {:passed? true} result)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} removed-api-keywords
  (testing "given a fn that renames a key it destructures by symbol → the old key is removed"
    (is (= [":status"] (stale/removed-tokens [check-src] [check-renamed]))))
  (testing "given unchanged keys no keyword literal names → none is removed"
    (is (= [] (stale/removed-tokens [check-src] [check-src])))
    (is (= [] (stale/removed-tokens [check-src] [check-extended])))
    (is (= [] (stale/removed-tokens ["(def defaults #:run{:kind :batch})"] ["(def defaults #:run{:kind :batch})"])))
    (doseq [src keys-behind-conditionals]
      (is (= [] (stale/removed-tokens [src] [src])))))
  (testing "given a destructured key the fn moves from its parameters into a let → it is not removed"
    (is (= [] (stale/removed-tokens ["(defn render [{:keys [class]}] class)"]
                                    ["(defn render [opts] (let [{:keys [class]} opts] class))"])))))

(deftest ^{:stratum 2} check-reads-destructured-keys
  (testing "given a renamed destructured key an importer still passes → the gate warns on it"
    (let [dir    (temp-git-repo {sub-workflow-path check-src
                                 "components/cli/src/cli/run.clj" caller-src})
          _      (spit (str dir "/" sub-workflow-path) check-renamed)
          result (check/check-stale-references
                  {:code/files [{:path sub-workflow-path :content check-renamed :action :modify}]}
                  {:execution/worktree-path dir})]
      (is (true? (:passed? result)))
      (is (= [":status"] (mapv :token (:warnings result))))))
  (testing "given a fn added beside an unchanged destructured key, in a file whose blanked strings repeat → the gate passes"
    (let [dir    (temp-git-repo {sub-workflow-path check-src
                                 "components/cli/src/cli/run.clj" caller-src})
          _      (spit (str dir "/" sub-workflow-path) check-extended)
          result (check/check-stale-references
                  {:code/files [{:path sub-workflow-path :content check-extended :action :modify}]}
                  {:execution/worktree-path dir})]
      (is (= {:passed? true} result)))))
