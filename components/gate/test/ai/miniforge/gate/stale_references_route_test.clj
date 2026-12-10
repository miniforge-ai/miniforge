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
(ns ai.miniforge.gate.stale-references-route-test
  "The :stale-references gate reports a keyword the change re-routed into
   a namespace the producer requires, and still denies the trap-bench
   rename beside a required namespace that already produced the key."
  (:require [clojure.test :refer [deftest is testing]]
            [ai.miniforge.gate.git-fixtures :refer [temp-git-repo]]
            [ai.miniforge.gate.stale-references.check :as check]
            [ai.miniforge.gate.stale-references.route :as route]))

;------------------------------------------------------------------------------ Layer 0

(deftest ^{:stratum 0} required-names-reads-the-ns-form-as-clojure-does
  (testing "given an ns form → the namespaces it requires, prefix lists and vectors expanded"
    (is (= #{"a.b" "c.d" "c.e" "f.g" "h.i" "h.j"}
           (route/required-names "(ns x \"doc\" (:require [a.b :as b], (c [d :as d] e) f.g [h [i :as i] j]))")))
    (is (= #{"a.b.c" "d"} (route/required-names "(ns x (:require [a.b.c :as c] [d]))")))
    (is (= #{"a.b"} (route/required-names "(ns x (:require #?(:clj [a.b] :cljs [c.d])))"))))
  (testing "given a require discarded, commented, called at run time or quoted as data → none"
    (is (= #{} (route/required-names
                (str "(ns x #_(:require [a.b]))\n;; (:require [c.d])\n"
                     "(require 'e.f)\n(def r 'g.h)\n(comment (require 'i.j))")))))
  (testing "given a set holding an auto-resolved keyword and its explicit spelling → the ns form still reads"
    (is (= #{"ai.m.c.report"}
           (route/required-names "(ns ai.m.c.ledger (:require [ai.m.c.report :as report]))\n(def ks #{::report/x :report/x})"))))
  (testing "given content edamame cannot read, or no ns form → none"
    (is (= #{} (route/required-names "(ns x (:require [a.b]")))
    (is (= #{} (route/required-names "(ns ^{:re #\"[\"} x (:require [a.b]))")))
    (is (= #{} (route/required-names "{:requires ([a.b :as c])}")))))

(deftest ^{:stratum 0} removed-per-file-holds-a-token-some-producer-still-owes
  (testing "given one token re-routed by one producer and removed outright by another, and one only re-routed
            → the first is a candidate, the second a route"
    (let [routing    "{:skipped 0 :entries []}"
          carrier-of (fn [before _] (fn [_] (when (= routing before) "carrier.clj")))
          judged     (check/removed-per-file [routing "{:skipped 1}"]
                                             ["a.clj" "b.clj"]
                                             {"a.clj" "{}" "b.clj" "{}"}
                                             carrier-of)]
      (is (= [":skipped"] (:candidates judged)))
      (is (= [{:token ":entries" :producer "a.clj" :carrier "carrier.clj"}] (:rerouted judged))))))

(defn ^{:stratum 0} artifact-of
  "The implement artifact for CHANGED ({path content}, nil content a
   deletion) over BASE-FILES."
  [base-files changed]
  {:code/files (mapv (fn [[path content]]
                       (let [action (cond (nil? content)               :delete
                                          (contains? base-files path) :modify
                                          :else                       :create)]
                         {:path path :content content :action action}))
                     changed)})

(defn ^{:stratum 0} write-change!
  "Write CHANGED ({path content}) over DIR, nil content deleting the path."
  [dir changed]
  (doseq [[path content] changed]
    (let [f (java.io.File. dir path)]
      (.mkdirs (.getParentFile f))
      (if content (spit f content) (.delete f)))))

(defn ^{:stratum 0} token-files
  "Each error of RESULT as [token files]."
  [result]
  (mapv (juxt :token :files) (:errors result)))

(defn ^{:stratum 0} routes-of
  "Each warning of RESULT as [type token producer carrier]."
  [result]
  (set (map (juxt :type :token :producer :carrier) (:warnings result))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} check-after
  "Commit BASE-FILES ({path content}) to a temp repo, write CHANGED over
   them (nil content deletes the path), and run the gate on that change."
  [base-files changed]
  (let [dir (temp-git-repo base-files)]
    (write-change! dir changed)
    (check/check-stale-references (artifact-of base-files changed) {:execution/worktree-path dir})))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} check-reports-a-key-moved-into-a-required-constructor
  (let [producer  "components/phase/src/ai/miniforge/phase/interface.clj"
        carrier   "components/phase/src/ai/miniforge/phase/phase_result.clj"
        importer  "components/psf/src/ai/miniforge/psf/implement.clj"
        header    "(ns ai.miniforge.phase.interface (:require [ai.miniforge.phase.phase-result :as phase-result]))\n(def states #{\"open\" \"merged\"})\n"
        result-ns "(ns ai.miniforge.phase.phase-result)\n(defn success [r] {:status :success})"
        base      {producer (str header "(defn retry [ctx e] (assoc-in ctx [:phase :last-error] e))")
                   carrier  result-ns
                   importer (str "(ns ai.miniforge.psf.implement (:require [ai.miniforge.phase.interface :as phase]))\n"
                                 "(defn last-error [ctx] (get-in ctx [:phase :last-error]))\n(defn again [ctx e] (phase/retry ctx e))")}
        moved     (str result-ns "\n(defn retry-phase [ctx e] (assoc-in ctx [:phase :last-error] e))")
        routes    #{[:stale-references-rerouted ":last-error" producer carrier]
                    [:stale-references-rerouted ":phase" producer carrier]}]
    (testing "given a key moved from a hand-built map into a constructor the
              producer requires (run 30) → its importer is not stale, and
              the route is reported"
      (let [result (check-after base {producer (str header "(defn retry [ctx e] (phase-result/retry-phase ctx e))")
                                      carrier  moved})]
        (is (true? (:passed? result)))
        (is (= routes (routes-of result)))))
    (testing "given the same move beside a renamed fn the importer still
              calls → denied, and the route still reported"
      (let [result (check-after base {producer (str header "(defn retry! [ctx e] (phase-result/retry-phase ctx e))")
                                      carrier  moved})]
        (is (= [["retry" [importer]]] (token-files result)))
        (is (= routes (routes-of result)))))))

(deftest ^{:stratum 2} check-passes-schema-keys-moved-to-a-newly-required-file
  (testing "given schema keys moved into a file the producer newly
            requires (run 39) → pass, each route reported"
    (let [producer "components/tui-views/src/ai/miniforge/tui_views/update/events.clj"
          result   (check-after
                    {producer "(ns ai.miniforge.tui-views.update.events)\n(defn escalated [pr] {:attention/severity :critical :attention/source-id pr})"
                     "components/tui-views/src/ai/miniforge/tui_views/view/supervisory.clj"
                     "(ns ai.miniforge.tui-views.view.supervisory)\n(defn escalation [pr] {:attention/severity :critical :attention/source-id pr})"
                     "components/schema/src/ai/miniforge/schema/supervisory.clj"
                     "(ns ai.miniforge.schema.supervisory)\n(def Attention [:map [:attention/severity :keyword] [:attention/source-id :any]])"}
                    {producer "(ns ai.miniforge.tui-views.update.events (:require [ai.miniforge.tui-views.view.supervisory :as sup]))\n(defn escalated [pr] (sup/escalation pr))"})]
      (is (true? (:passed? result)))
      (is (= #{":attention/severity" ":attention/source-id" ":critical"}
             (set (map :token (:warnings result))))))))
