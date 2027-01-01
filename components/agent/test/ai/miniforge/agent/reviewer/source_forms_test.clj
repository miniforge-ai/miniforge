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
(ns ai.miniforge.agent.reviewer.source-forms-test
  (:require
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.agent.reviewer.source-forms :as forms]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private typed-template
  "(defmacro m [] `(extend-type String P (stop [s#] s#))) (defmacro n [] `(defrecord R [a#] P (stop [s#] a#)))")

(defn- ^{:stratum 0} places [text cited]
  (map (juxt :row :col) (forms/uses (forms/read-forms text) (symbol cited))))

(deftest ^{:stratum 0} read-forms-test
  (testing "text that does not read as Clojure reads as nil"
    (is (nil? (forms/read-forms "(f"))))
  (testing "a file reads once for each platform its reader conditionals name, a platform without a branch taking the :default one"
    (is (= '[(f) (h) (g) (h)] (forms/read-forms "#?(:clj (f) :cljs (g)) (h)")))
    (is (= '[(f) (h) (g) (h)] (forms/read-forms "#?(:clj (f) :default (g)) (h)"))))
  (testing "a discard drops the next form a platform reads: after a conditional it reads as nothing, the form that follows"
    (is (= '[(f) (h) (g) (h)] (forms/read-forms "#?(:clj (f)) #_#?(:cljs (x)) (g) (h)")))
    (is (= '[(f (h))] (forms/read-forms "(f #_#?@(:clj []) (g) (h))")))
    (is (= '[(f) (i) (h) (i)] (forms/read-forms "#?(:clj (f)) #_#_ #?(:cljs (x)) (g) (h) (i)")))
    (is (= '[[a]] (forms/read-forms "[a #_b]"))))
  (testing "a discard before a conditional's key leaves the key, and a reader prefix takes the next form a platform reads"
    (is (= '[(a) (c) (b) (d)] (forms/read-forms "#?(#_:x :clj (a) :cljs (b)) #?(:clj (c) :cljs (d))")))
    (is (= '[(quote (f)) (quote (run x))] (forms/read-forms "'#?(:clj (f)) #?(:cljs (run x))")))
    (is (= ['(f) (tagged-literal 'x '(g)) (tagged-literal 'x '(y)) '(g)] (forms/read-forms "#?(:clj (f)) #x #?(:cljs (y)) (g)"))))
  (testing "a file's kind comes from its extension"
    (is (forms/clojure-path? "src/a/b.cljc"))
    (is (not (forms/clojure-path? "scripts/check.py")))))

(deftest ^{:stratum 0} test-names-test
  (testing "only live deftests are named, past their metadata"
    (is (= #{"real-test" "slow-test"}
           (forms/test-names
            (forms/read-forms (str "(deftest real-test)\n(t/deftest ^:slow slow-test)\n;; (deftest ghost-test)\n"
                                   "#_(deftest ghost-test)\n(comment (deftest ghost-test))\n\"(deftest ghost-test)\"")))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} uses-test
  (testing "only live code uses a name: not a comment, string, #_ form or rich comment block"
    (is (= [[5 2]] (places ";; (run ctx)\n\"(run ctx)\"\n#_(run ctx)\n(comment (run ctx))\n(run ctx)" "run"))))
  (testing "the name's definition, a require and a declare do not use it"
    (is (empty? (places "(ns a (:require [b :refer [run]]))\n(declare run)\n(defn ^String run [x] (run x))" "run"))))
  (testing "an interface signature, a generated class's methods and a deftest are no use, and with-local-vars binds"
    (is (empty? (places "(definterface I (run [x])) (gen-interface :name I :methods [[run [] void]]) (with-local-vars [run 1] (run 1)) (deftest t (run))" "run"))))
  (testing "a longer or dotted name is another symbol; an alias must match when given"
    (is (empty? (places "(run+checks x) (run.checks x) (run/checks x)" "run")))
    (is (= [[1 2]] (places "(a/run! x) (b/run! x)" "a/run!")))
    (is (= [[1 2] [1 13]] (places "(a/run! x) (b/run! x)" "run!"))))
  (testing "a keyword is used whole, namespace and all, and only a keyword uses it"
    (is (= [[1 8]] (places "(get m :config/key :config/key-id ::config/key)" ":config/key")))
    (is (empty? (places "(get m :config/key)" "key"))))
  (testing "an auto-resolved keyword reads in the namespace its ns form names, even a form the parser refuses"
    (is (= [[1 40]] (places "(ns a.b (:require [c.d :as d])) (def x ::k)" ":a.b/k")))
    (is (= [[1 40]] (places "(ns a.b (:require [c.d :as d])) (def x ::d/k)" ":c.d/k")))
    (is (= [[1 49]] (places "(ns a.b (:require #?(:clj [c.d :as d]))) (def x ::k)" ":a.b/k")))
    (is (= [[1 76]] (places "(ns a.b (:require #?(:clj [c.d :as d] :cljs [e.f :as d]))) #?(:cljs (def x ::d/k))" ":e.f/k")))
    (is (empty? (places "(ns a.b (:require #?(:clj [c.d :as d] :cljs [e.f :as d]))) #?(:cljs (def x ::d/k))" ":c.d/k")))
    (is (= [[1 62]] (places "(ns a.b (:require #?(#_:x :clj [c.d :as d]))) #?(:clj (def x ::d/k))" ":c.d/k")))
    (is (= [[1 25]] (places "(ns a.b) (def x [::e/k (run)])" "run"))))
  (testing "a quote holds no symbol use, though a keyword in it counts and a syntax-quote's template is code, where no local hides a name, a skipped form, a definition's name or a method's name is no use, and each unquote is code in the scope around it"
    (is (empty? (places "(def a '(run ctx)) (def b (quote (run ctx)))" "run")))
    (is (= [[1 10]] (places "(def a '[:config/key])" ":config/key")))
    (is (= [[1 19]] (places "(defmacro m [x] `(run ~x))" "run")))
    (is (= [[1 29]] (places "(defmacro m [ctx] `(quote ~(run ctx)))" "run")))
    (is (= [[1 30]] (places "(ns app) (defmacro m [run] `(run ~run))" "run")))
    (is (empty? (places "(defmacro spawn [ctx] `(defn spawned [c#] ~ctx))" "spawned")))
    (is (empty? (places typed-template "stop")))
    (is (empty? (places typed-template "R")))
    (is (= [[1 42]] (places "(defmacro m [ctx] `(reify P (stop [s#] ~(stop ctx))))" "stop")))
    (is (= [[1 38]] (places "(defmacro m [x] `(comment (run ~x) ~(run x)))" "run")))
    (is (empty? (places "(defmacro m [ctx] `(do #_(run ~ctx) nil))" "run"))))
  (testing "a skipped head may be qualified with clojure.core or cljs.core, and a definition holds no use wherever it sits"
    (is (empty? (places "(clojure.core/comment (run ctx)) (do (defn run [ctx] (run ctx)))" "run")))
    (is (empty? (places "(cljs.core/comment (run ctx)) (cljs.core/let [run inc] (run 1))" "run"))))
  (testing "a qualified name is used inside a definition of its bare name"
    (is (= [[1 19]] (places "(defn run! [ctx] (core/run! ctx))" "core/run!"))))
  (testing "a binding is no use, and a local hides the name in its scope but not before it"
    (is (empty? (places "(defn f [run] (run 1)) (fn [{:keys [run]}] (run)) (catch E run (run))" "run")))
    (is (empty? (places "(letfn [(run [x] (run x))] (run 1)) (defrecord R [run] P (m [_] (run)))" "run")))
    (is (empty? (places "(reify P (m [run] (run))) (defmethod mm :k [run] (run)) (as-> 1 run (run))" "run")))
    (is (= [[1 12]] (places "(let [run (run cfg)] (run 2))" "run")))
    (is (= [[1 23]] (places "(let [{v :ns/run} m] (run v))" "run")))
    (is (= [[1 23]] (places "(for [x xs :let [run (run x)]] (run x))" "run")))
    (is (= [[1 15]] (places "(defn f ([x] (run x)) ([x run] (run x)))" "run"))))
  (testing "a primitive let, a map pattern's symbol key and a namespaced map pattern bind too, but a quoted lookup key binds nothing"
    (is (empty? (places "(let* [run f] (run 1)) (loop* [run 1] (run 1))" "run")))
    (is (empty? (places "(let [{run :k} m] (run 1))" "run")))
    (is (empty? (places "(let [#:api{:keys [run]} m] (run 1)) (let [#:api{:as run} m] (run 1))" "run")))
    (is (= [[1 20]] (places "(let [{x 'run} m] (run x))" "run"))))
  (testing "a qualified name stays a use in a local's scope and in a definition of its bare name"
    (is (= [[1 16] [1 41]] (places "(defn f [run] (a/run 1)) (defn run [x] (a/run x))" "run")))
    (is (= [[1 16]] (places "(let [run 1 y (a/run 2) z (run 3)] (run y))" "run"))))
  (testing "a defmethod's target is a use of its multimethod, and a method body does not bind its method's name"
    (is (= [[1 12]] (places "(defmethod api/run :k [x] x)" "api/run")))
    (is (= [[1 28]] (places "(extend-type T P (run [x] (run x)))" "run"))))
  (testing "a method a reader conditional holds, spliced, nested or not, is a method and not a call of it"
    (is (empty? (places "(extend-type T P #?(:clj (run [x] x)) #?@(:cljs [(run [y] y)]))" "run")))
    (is (empty? (places "(extend-type T P #?(:clj #?(:clj (run [x] x))) #?@(:cljs [#?(:cljs (run [y] y))]))" "run")))
    (is (empty? (places "(extend-type T P #?@(:clj #?(:clj [(run [x] x)])) (run #?(:clj [x] :cljs [y]) x))" "run"))))
  (testing "a reader conditional binds and names as each platform reads it, and a use every platform reads is one place"
    (is (= [[1 25]] (places "#?(:clj (a) :cljs (b)) (run 1)" "run")))
    (is (= [[1 33]] (places "(defn f [#?(:clj run :cljs x)] (run 1))" "run")))
    (is (empty? (places "(defn #?(:clj run :cljs go) [x] x)" "run")))))
