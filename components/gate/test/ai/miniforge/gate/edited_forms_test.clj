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
(ns ai.miniforge.gate.edited-forms-test
  "A change edits whole top-level forms in Clojure files, or a namespace's
   or record's parts, whole map entries and vector elements in EDN and
   exact lines elsewhere; forms are found in any source a namespace can
   hold."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.gate.edited-forms :as edited-forms]
            [ai.miniforge.gate.git-change :as git-change]
            [ai.miniforge.gate.written-lines :as written-lines]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private path
  "A Clojure source path, so its content is read as forms."
  "src/demo/core.clj")

(def ^{:stratum 0} ^:private source
  "Forms on lines 1, 3-5, 7 and 8, with reader syntax that needs no alias
   map, reader function or platform to locate."
  (str "(ns demo.core (:require [demo.util :as u]))\n"
       "\n"
       "(defn f\n"
       "  [x]\n"
       "  [::u/k ::unknown/k #inst \"2026-01-01\" #demo/tag 1 `(a ~x) #\"re\" #(inc %)])\n"
       ";; a comment between forms\n"
       "#?(:cljs (def only-cljs 1))\n"
       "(def g 2)\n"))

(def ^{:stratum 0} ^:private data-path
  "An EDN data path, so its maps and vectors are split into their entries
   and elements."
  "resources/demo/messages.edn")

(def ^{:stratum 0} ^:private catalog
  "A message catalog: one top-level map whose nested map holds entries
   :a, :b and :c on lines 2, 3 and 4."
  "{:demo/messages\n {:a \"x\"\n  :b \"y\"\n  :c \"z\"}}\n")

(defn- ^{:stratum 0} edn-units
  "[first-line last-line text] of each unit of CONTENT read as EDN data."
  [content]
  (map (juxt :start :end :text) (edited-forms/form-spans content true)))

(def ^{:stratum 0} ^:private two-forms
  "Form a on line 2, form b on lines 3-5."
  "(ns demo.core)\n(def a 1)\n(defn b\n  []\n  2)\n")

(def ^{:stratum 0} ^:private no-hunks
  "A change read without its hunks: no form counts as cut."
  [])

(defn- ^{:stratum 0} hunks-of
  "The hunks of a diff with these hunk HEADERS, each a header's ranges
   such as \"-5 +4,0\"."
  [& headers]
  (git-change/hunks (str/join "\n" (map #(str "@@ " % " @@") headers))))

(def ^{:stratum 0} ^:private record
  "A record whose head is on line 2, its protocol on line 3 and its methods
   on lines 4-5 and 6-7."
  (str "(ns demo.core)\n"
       "(defrecord R [a b]\n"
       "  P\n"
       "  (m [_]\n"
       "    {:ok a})\n"
       "  (n [_ x]\n"
       "    (str \"raw \" x)))\n"))

(defn- ^{:stratum 0} twin-records
  "Records S and T, each with a method on lines 4-5 and from line 8: S's
   body is `{:ok c}`, T's is BODY's lines."
  [& body]
  (str "(ns demo.core)\n"
       "(defrecord S [c]\n  P\n  (m [_]\n    {:ok c}))\n"
       "(defrecord T [c]\n  P\n  (m [_]\n"
       (str/join "\n" (map #(str "    " %) body))
       "))\n"))

(def ^{:stratum 0} ^:private namespace-source
  "A namespace whose head is on line 1, its docstring on lines 2-3 and its
   :require clause on lines 4-5."
  (str "(ns demo.core\n"
       "  \"Stage 1 framework.\n"
       "   Judged prose.\"\n"
       "  (:require [demo.a :as a]\n"
       "            [demo.b :as b]))\n"))

(deftest ^{:stratum 0} form-spans-of-unreadable-content-is-an-anomaly-test
  (is (anomaly/anomaly? (edited-forms/form-spans "(defn f\n  [x]\n" false)))
  (is (anomaly/anomaly? (edited-forms/form-spans "(def m {:a 1 :a 2})\n" false))
      "a duplicate map key")
  (is (anomaly/anomaly? (edited-forms/form-spans "(def s #{1 1})\n" false))
      "a duplicate set element")
  (is (anomaly/anomaly? (edited-forms/form-spans "(def t #inst \"not-a-date\")\n" false))
      "an invalid #inst")
  (is (anomaly/anomaly? (edited-forms/form-spans "(def u #uuid \"x\")\n" false))
      "an invalid #uuid")
  (is (anomaly/anomaly? (edited-forms/form-spans "(def s \"a \\ b\")\n" false))
      "an unsupported string escape")
  (is (anomaly/anomaly? (edited-forms/form-spans "(def c \\foo)\n" false))
      "an unknown character name"))

(deftest ^{:stratum 0} form-spans-keeps-distinct-literals-distinct-test
  (is (= 2 (count (edited-forms/form-spans "(ns demo.core)\n(def m {:user/k 1 ::k 2})\n" false)))
      "::k is not :user/k")
  (is (= 1 (count (edited-forms/form-spans "(def m {:u/k 1 ::u/k 2})\n" false)))
      "::u/k is not :u/k")
  (is (= 1 (count (edited-forms/form-spans "(def s #{#inst \"2026-01-01\" \"2026-01-01\"})\n" false)))
      "a tagged literal is not its string")
  (is (= 1 (count (edited-forms/form-spans "(def s #{#demo/tag \"x\" \"x\"})\n" false)))
      "an unknown tag is not its value"))

(deftest ^{:stratum 0} other-files-are-edited-on-their-added-lines-test
  (is (= #{2} (edited-forms/edited-lines "docs/notes.md" "# a\nb\nc\n" "# a\nc\n" #{2}))))

(deftest ^{:stratum 0} form-spans-carries-each-form's-own-text-test
  (is (= ["(def x 1)" "(def y 2)"]
         (map :text (edited-forms/form-spans "(def x 1) (def y 2)\n" false)))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} form-spans-carries-each-unit's-columns-test
  (is (= [[1 10] [11 20]]
         (map (juxt :start-col :end-col) (edited-forms/form-spans "(def x 1) (def y 2)\n" false))))
  (is (= [3 9] ((juxt :start-col :end-col) (last (edited-forms/form-spans catalog true))))
      "a catalog's last entry ends before its map's closing delimiters"))

(deftest ^{:stratum 1} form-spans-reads-past-unresolvable-syntax-test
  (is (= [[1 1] [1 1] [3 5] [7 7] [8 8]] (map (juxt :start :end) (edited-forms/form-spans source false)))))

(deftest ^{:stratum 1} namespace-and-record-forms-give-their-head-and-parts-test
  (is (= [[1 1 "(ns demo.core"] [2 3 "\"Stage 1 framework.\n   Judged prose.\""]
          [4 5 "(:require [demo.a :as a]\n            [demo.b :as b])"]]
         (map (juxt :start :end :text) (edited-forms/form-spans namespace-source false)))
      "a namespace's head, docstring and clause")
  (is (= [[1 1] [2 2] [3 3] [4 5] [6 7]] (map (juxt :start :end) (edited-forms/form-spans record false)))
      "a record's head, protocol and methods")
  (is (= ["(extend-protocol P" "String" "(m [s] s)"]
         (map :text (edited-forms/form-spans "(extend-protocol P\n  String\n  (m [s] s))\n" false)))
      "a protocol extension's head, type and method")
  (is (= [[1 3]] (map (juxt :start :end) (edited-forms/form-spans "(defn f\n  [x]\n  (m x))\n" false)))
      "a defn stays whole"))

(deftest ^{:stratum 1} a-record-field-edits-its-head-alone-test
  (is (= #{2} (edited-forms/edited-lines path (str/replace record "[a b]" "[a b c]") record #{2}))
      "an added field leaves the unchanged methods unedited")
  (is (= #{2} (edited-forms/edited-lines path (str/replace record "R [a" "S [a") record #{2}))
      "a renamed record")
  (is (= #{2 3} (edited-forms/edited-lines path (-> record
                                                    (str/replace "[a b]" "[a b c]")
                                                    (str/replace "(defrecord" "(defn h [] 1)\n(defrecord"))
                                           record #{2 3}))
      "a field added beside a function inserted above the record"))

(deftest ^{:stratum 1} a-method-swapped-to-another-record-or-type-is-edited-test
  (let [base    (twin-records ":unsafe")
        swapped (str/replace base #"\{:ok c\}|:unsafe" {"{:ok c}" ":unsafe" ":unsafe" "{:ok c}"})]
    (is (= #{4 5 8 9} (edited-forms/edited-lines path swapped base #{5 9}))
        "bodies swapped between two records"))
  (let [base    "(extend-protocol P\n  String\n  (m [x] :safe)\n  Long\n  (m [x] :unsafe))\n"
        swapped (str/replace base #":safe|:unsafe" {":safe" ":unsafe" ":unsafe" ":safe"})]
    (is (= #{3 5} (edited-forms/edited-lines path swapped base #{3 5}))
        "methods swapped between two types of one extension")))

(deftest ^{:stratum 1} an-edited-method-is-edited-whole-test
  (is (= #{4 5} (edited-forms/edited-lines path (str/replace record "{:ok a}" "{:ok b}") record #{5}))
      "its sibling method and the record's head stay unedited")
  (is (= #{8} (edited-forms/edited-lines path (str/replace record "x)))" "x))\n  (o [_] 1))")
                                         record #{7 8}))
      "an appended method, whose record's closing delimiter moves off the method above"))

(deftest ^{:stratum 1} nothing-inside-a-form-the-base-vouches-for-is-edited-test
  (let [commented (str/replace record "  (n [_ x]" "  ;; why\n  (n [_ x]")
        moved     (str/replace commented "(ns demo.core)\n" "(ns demo.core)\n(def a 1)\n")]
    (is (= #{} (edited-forms/edited-lines path moved (str commented "(def a 1)\n") #{3 4 5 6 7 8 9}))
        "a comment between the methods of a record the diff reports as moved"))
  (is (= #{8 9} (edited-forms/edited-lines path (twin-records "{:ok c}") (twin-records "(log)" "{:ok c}") #{}))
      "a method a deleted line made like the one in another record leaves that one unedited"))

(deftest ^{:stratum 1} a-namespace's-clause-and-docstring-are-edited-apart-test
  (is (= #{4 5 6} (edited-forms/edited-lines path (str/replace namespace-source "b]))"
                                                               "b]\n            [demo.c :as c]))")
                                             namespace-source #{5 6})))
  (is (= #{2 3} (edited-forms/edited-lines path (str/replace namespace-source "prose" "text") namespace-source #{3}))
      "a docstring edit leaves the clauses after it unedited"))

(deftest ^{:stratum 1} a-changed-form-is-edited-whole-test
  (is (= #{2} (edited-forms/edited-lines path (str/replace two-forms "(def a 1)" "(def a 2)") two-forms #{2}))
      "b, directly below, is unchanged"))

(deftest ^{:stratum 1} written-lines-are-the-lines-a-change-wrote-test
  (let [b-edited  (str/replace two-forms "  2)" "  3)")
        tmp-base  (str/replace two-forms "  2)" "  ;; tmp\n  2)")
        gone-base (str/replace two-forms "(defn b" "(def gone 0)\n(defn b")
        meta-base (str/replace two-forms "(defn b" "^:private\n(defn b")]
    (testing "given a line written inside a form → that line alone, where edited-lines takes the form"
      (is (= #{5} (written-lines/written-lines path b-edited two-forms #{5} (hunks-of "-5 +5"))))
      (is (= #{3 4 5} (edited-forms/edited-lines path b-edited two-forms #{5}))))
    (testing "given a form the change only deleted a line from → the whole form, as edited-lines"
      (is (= #{3 4 5} (written-lines/written-lines path two-forms tmp-base #{} (hunks-of "-5 +4,0"))))
      (is (= #{3 4 5} (edited-forms/edited-lines path two-forms tmp-base #{}))))
    (testing "given one form written in and another only deleted from → the written line and the other form"
      (is (= #{2 3 4 5} (written-lines/written-lines path (str/replace two-forms "(def a 1)" "(def a 2)")
                                                     tmp-base #{2} (hunks-of "-2 +2" "-5 +4,0")))))
    (testing "given a form the change cut a line from and wrote a line in → the whole form"
      (is (= #{3 4 5} (written-lines/written-lines path (str/replace two-forms "(defn b" "(defn bb")
                                                   tmp-base #{3} (hunks-of "-3 +3" "-5 +4,0"))))
      (is (= #{3} (written-lines/written-lines path (str/replace two-forms "(defn b" "(defn bb")
                                               tmp-base #{3} no-hunks))
          "without the hunks, only the written line"))
    (testing "given a form removed from between two others → neither of them whole"
      (is (= #{5} (written-lines/written-lines path b-edited gone-base #{5} (hunks-of "-3 +2,0" "-6 +5"))))
      (is (= #{3} (written-lines/written-lines path (str/replace two-forms "(defn b" "(defn bb")
                                               gone-base #{3} (hunks-of "-3,2 +3")))
          "one hunk removes gone and rewrites b's first line: b loses no line"))
    (testing "given a form in which the change rewrote two lines as one → the whole form"
      (is (= #{3 4} (written-lines/written-lines path "(ns demo.core)\n(def a 1)\n(defn b\n  [] 2)\n" two-forms
                                                 #{4} (hunks-of "-4,2 +4")))))
    (testing "given a form whose metadata line the change removed and that it wrote in → the whole form"
      (is (= #{3 4 5} (written-lines/written-lines path b-edited meta-base #{5} (hunks-of "-3 +2,0" "-6 +5"))))
      (is (= #{2 3 4 5} (written-lines/written-lines path (str/replace b-edited "(def a 1)" "(def a 2)")
                                                     meta-base #{2 5} (hunks-of "-2,2 +2" "-6 +5")))
          "one hunk rewrites a and removes b's metadata line: b loses it")
      (is (= #{4 5 6} (written-lines/written-lines path (str/replace b-edited "(defn b" "\n(defn b")
                                                   (str/replace meta-base "(defn b" "\n(defn b")
                                                   #{6} (hunks-of "-3 +2,0" "-7 +6")))
          "a blank line between the metadata and the form")
      (is (= #{3 4 5} (written-lines/written-lines path b-edited
                                                   (str/replace meta-base "(def a 1)" "(def gone\n  0)\n(def a 1)")
                                                   #{5} (hunks-of "-2,2 +1,0" "-5 +2,0" "-8 +5")))
          "a form removed above moves b up three lines"))
    (testing "given a written unit sharing a line with a unit edited without one → the shared line counts"
      (is (= #{1 2 3 4} (written-lines/written-lines data-path (str/replace catalog ":demo/messages" ":demo/notes")
                                                     catalog #{1} (hunks-of "-1 +1")))
          "renaming the key above :a edits every entry under it")
      (is (= #{2 3 4} (written-lines/written-lines path "(ns demo.core)\n(def aa\n  1) (defn b []\n  2)\n"
                                                   "(ns demo.core)\n(def a\n  1) (defn b []\n  ;; tmp\n  2)\n"
                                                   #{2} (hunks-of "-2 +2" "-4 +3,0")))
          "b, cut from, starts on the last line of a, which the change wrote in"))
    (testing "given EDN data, or a file not read as forms → the written lines"
      (is (= #{3} (written-lines/written-lines data-path (str/replace catalog "\"y\"" "\"w\"") catalog #{3}
                                               (hunks-of "-3 +3"))))
      (is (= #{2} (written-lines/written-lines "README.md" "a\nb\n" "a\n" #{2} (hunks-of "-1,0 +2")))))
    (testing "given content that cannot be read → an anomaly"
      (is (anomaly/anomaly? (written-lines/written-lines path (str two-forms "(defn c\n") two-forms #{6}
                                                         (hunks-of "-5,0 +6")))))))

(deftest ^{:stratum 1} a-form-whose-prefix-was-removed-is-edited-test
  (is (= #{3 4 5} (edited-forms/edited-lines path two-forms
                                             (str/replace two-forms "(defn b" "^:private\n(defn b") #{}))
      "a removed ^:private")
  (is (= #{3 4 5} (edited-forms/edited-lines path two-forms
                                             (str/replace two-forms "(defn b" "#_\n(defn b") #{}))
      "a removed #_"))

(deftest ^{:stratum 1} removing-a-whole-form-above-leaves-the-next-unedited-test
  (is (= #{} (edited-forms/edited-lines path two-forms
                                        (str/replace two-forms "(defn b" "#_(def unused 1)\n(defn b") #{}))
      "a removed discarded form")
  (is (= #{} (edited-forms/edited-lines path two-forms
                                        (str/replace two-forms "(defn b" "^:private\n(def x 1)\n(defn b") #{}))
      "a removed metadata-prefixed form"))

(deftest ^{:stratum 1} an-unwrapped-comment-form-is-edited-test
  (is (= #{2 3 4} (edited-forms/edited-lines path "(ns demo.core)\n(defn f\n  []\n  1)\n"
                                             "(ns demo.core)\n(comment\n(defn f\n  []\n  1)\n)\n" #{}))))

(deftest ^{:stratum 1} a-pasted-copy-of-a-form-is-edited-test
  (is (= #{3} (edited-forms/edited-lines path "(ns demo.core)\n(def a 1)\n(def a 1)\n"
                                         "(ns demo.core)\n(def a 1)\n" #{3}))))

(deftest ^{:stratum 1} a-copy-inserted-above-its-original-is-the-edited-one-test
  (is (= #{2} (edited-forms/edited-lines path "(ns demo.core)\n(def b 2)\n(def a 1)\n(def b 2)\n"
                                         "(ns demo.core)\n(def a 1)\n(def b 2)\n" #{2}))))

(deftest ^{:stratum 1} a-form-moved-with-its-text-unchanged-is-unedited-test
  (is (= #{} (edited-forms/edited-lines path "(ns demo.core)\n(def b 2)\n(def a 1)\n"
                                        "(ns demo.core)\n(def a 1)\n(def b 2)\n" #{3}))))

(deftest ^{:stratum 1} copies-the-base-cannot-tell-apart-are-all-edited-test
  (is (= #{2 3} (edited-forms/edited-lines path "(ns demo.core)\n(def a (f))\n(def a (f))\n"
                                           "(ns demo.core)\n#_\n(def a (f))\n(def a (f))\n" #{}))
      "removing a #_ line activates a second copy without adding a line"))

(deftest ^{:stratum 1} lines-outside-forms-count-only-when-added-test
  (is (= #{6} (edited-forms/edited-lines path source source #{6}))
      "an added comment line between forms")
  (is (= #{} (edited-forms/edited-lines path source source #{}))
      "an unchanged file"))

(deftest ^{:stratum 1} a-new-file-is-edited-whole-test
  (is (= #{1 2 3 4 5} (edited-forms/edited-lines path two-forms nil #{1 2 3 4 5}))))

(deftest ^{:stratum 1} an-unreadable-base-is-an-anomaly-test
  (is (anomaly/anomaly? (edited-forms/edited-lines path two-forms "(defn b\n" #{}))))

(deftest ^{:stratum 1} an-edited-catalog-entry-leaves-its-siblings-unedited-test
  (is (= #{3} (edited-forms/edited-lines data-path (str/replace catalog "\"y\"" "\"w\"") catalog #{3}))
      "a changed value")
  (is (= #{4} (edited-forms/edited-lines data-path (str/replace catalog "  :c" "  :d \"v\"\n  :c")
                                         catalog #{4}))
      "an added key")
  (is (= #{} (edited-forms/edited-lines data-path (str/replace catalog "  :b \"y\"\n" "") catalog #{}))
      "a removed key"))

(deftest ^{:stratum 1} an-edn-entry-is-edited-whole-test
  (is (= #{1 2} (edited-forms/edited-lines data-path "{:a \"1\n     4\"\n :b 3}\n"
                                           "{:a \"1\n     2\"\n :b 3}\n" #{2}))
      "a changed line of a multi-line value")
  (is (= #{1 2} (edited-forms/edited-lines data-path "{:a \"1\n     3\"\n :b 4}\n"
                                           "{:a \"1\n     2\n     3\"\n :b 4}\n" #{}))
      "a removed line of a multi-line value"))

(deftest ^{:stratum 1} edn-units-hold-tagged-values-and-other-top-level-forms-test
  (is (= [[1 1 "{"] [1 1 ":a #inst \"2026-01-01\""] [2 2 ":b #demo/tag {"] [2 2 ":c 1"] [3 3 ":d 2"]]
         (edn-units "{:a #inst \"2026-01-01\"\n :b #demo/tag {:c 1\n              :d 2}}\n"))
      "a tagged value is its entry's value; a tagged map gives its own head and entries")
  (is (= [[1 2 "#:demo{:a 1\n :b 2}"]] (edn-units "#:demo{:a 1\n :b 2}\n"))
      "a namespaced map, whose keys carry no location, stays one unit")
  (is (= [[1 1 "{"] [1 1 ":a 1"] [2 3 ":x ^:m {:y 1\n         :z 2}"]]
         (edn-units "{:a 1\n :x ^:m {:y 1\n         :z 2}}\n"))
      "a metadata-prefixed map stays one unit, its entry's value")
  (is (= [[1 1 "["] [1 2 "{:a 1\n  :b 2}"] [3 3 "{:c 3}"]] (edn-units "[{:a 1\n  :b 2}\n {:c 3}]\n"))
      "a vector gives its head and its elements, each whole")
  (is (= [[1 1 "{"] [1 2 ":x ^:m [1\n     2]"]] (edn-units "{:x ^:m [1\n     2]}\n"))
      "a metadata-prefixed vector stays one unit, its entry's value"))

(deftest ^{:stratum 1} an-added-vector-element-leaves-its-siblings-unedited-test
  (is (= #{3 4} (edited-forms/edited-lines data-path
                                           "[{:a 1\n  :b 2}\n {:a 1\n  :c 4}\n ;; note\n {:a 1\n  :b 3}]\n"
                                           "[{:a 1\n  :b 2}\n ;; note\n {:a 1\n  :b 3}]\n" #{3 4}))
      "an element added above a comment")
  (is (= #{2} (edited-forms/edited-lines data-path "{:r [{:id 1}\n     {:id 2}\n     {:id 3}]}\n"
                                         "{:r [{:id 1}\n     {:id 3}]}\n" #{2}))
      "an element of a vector value")
  (is (= #{} (edited-forms/edited-lines data-path "[1\n 3]\n" "[1\n 2\n 3]\n" #{}))
      "a removed element")
  (is (= #{1 2} (edited-forms/edited-lines data-path "{:b [1\n     2]}\n" "{:a [1\n     2]}\n" #{1}))
      "a renamed key edits every element of its vector"))

(deftest ^{:stratum 1} vector-elements-merged-by-deleted-lines-are-edited-test
  (is (= #{1 2} (edited-forms/edited-lines data-path "[{:a 1\n  :c 3}]\n"
                                           "[{:a 1\n  :x 9}\n {:b 2\n  :c 3}]\n" #{}))
      "two elements merged by deleting the lines between them"))

(deftest ^{:stratum 1} an-edited-map-head-edits-every-unit-inside-test
  (is (= #{1 2 3 4} (edited-forms/edited-lines data-path (str/replace catalog ":demo/messages" ":demo/other")
                                               catalog #{1}))
      "a renamed parent key")
  (is (= #{1 2} (edited-forms/edited-lines data-path "{:a \"x\"\n :b \"y\"}\n"
                                           "#demo/tag\n{:a \"x\"\n :b \"y\"}\n" #{}))
      "a deleted tag-only line")
  (is (= #{1 2 3} (edited-forms/edited-lines data-path "{[:k\n  ]\n {:a \"x\"}}\n"
                                             "{[:k\n  :j\n  ]\n {:a \"x\"}}\n" #{}))
      "a deleted line of a multi-line parent key"))

(deftest ^{:stratum 1} an-edit-beside-an-unchanged-unit-leaves-it-unedited-test
  (is (= #{2} (edited-forms/edited-lines data-path (str/replace catalog "\"x\"" "\"q\"") catalog #{2}))
      "an entry on its map head's last line leaves the head unedited")
  (is (= #{} (edited-forms/edited-lines data-path (str/replace catalog "\n  :c \"z\"" "") catalog #{3}))
      "a removed last entry moves its map's closing delimiters onto the entry above")
  (let [spaced (str/replace catalog "\"y\"" "\"y\" ")]
    (is (= #{} (edited-forms/edited-lines data-path (str/replace spaced "\n  :c \"z\"" "") spaced #{3}))
        "the reader's non-ASCII whitespace beside the entry above is residue too"))
  (is (= #{5} (edited-forms/edited-lines data-path (str/replace catalog "\"z\"}}" "\"z\"\n  :d \"w\"}}")
                                         catalog #{4 5}))
      "an appended entry moves them off the entry above")
  (is (= #{3} (edited-forms/edited-lines data-path "[1\n 2\n 3]\n" "[1\n 2]\n" #{2 3}))
      "an appended vector element"))

(deftest ^{:stratum 1} text-added-beside-an-unchanged-unit-is-edited-on-its-line-test
  (is (= #{3} (edited-forms/edited-lines data-path (str/replace catalog "\"y\"" "\"y\" ;; note") catalog #{3}))
      "a trailing comment beside a catalog entry")
  (is (= #{2} (edited-forms/edited-lines path "(ns demo.core)\n(def a 1) ;; note\n(def b 2)\n"
                                         "(ns demo.core)\n(def a 1)\n(def b 2)\n" #{2}))
      "a trailing comment beside a top-level form"))

(deftest ^{:stratum 1} an-entry-moved-to-another-top-level-map-is-edited-test
  (is (= #{3} (edited-forms/edited-lines data-path "{\n :a 1\n :b 2}\n" "{\n :a 1\n}\n{\n :b 2}\n" #{}))
      "two top-level maps merged by deleting the lines between them")
  (is (= #{1} (edited-forms/edited-lines data-path "{:b 2}\n" "{:a 1}\n{:b 2}\n" #{}))
      "removing a top-level map moves the next one's entries up a position")
  (is (= #{1 2} (edited-forms/edited-lines data-path "{:a 1}\n{:a 1}\n" "#_\n{:a 1}\n{:a 1}\n" #{}))
      "removing a #_ line activates a second copy at another position: both copies are edited"))

(deftest ^{:stratum 1} a-map-in-clojure-source-is-one-form-test
  (is (= #{1 2 3} (edited-forms/edited-lines path "(def m\n  {:a 1\n   :b 3})\n"
                                             "(def m\n  {:a 1\n   :b 2})\n" #{3}))))
