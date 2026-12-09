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
