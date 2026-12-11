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
(ns ai.miniforge.content-hash.interface.printer-bindings-test
  "A digest is a hash of printed text, so a printer var the caller has
   bound must not reach it. Under `*print-length*` 1, `[:tag {:a 1}]` and
   `[:tag {:a 2}]` both print `[:tag ...]`; unpinned, they shared a digest.
   A map whose keys share one namespace prints as `#:ns{...}` under either
   `*print-namespace-maps*`, as the released CLI printed it under babashka."
  (:require
   [clojure.test :refer [deftest is testing]]
   [ai.miniforge.content-hash.interface :as ch]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private sample
  "Each printer var below changes how `pr-str` prints this value: it has a
   string, a collection longer than one, nesting deeper than one, and a
   symbol carrying metadata that the canonical walk passes through."
  {:label  "two words"
   :items  [1 2 3]
   :nested {:outer {:inner 1}}
   :symbol (with-meta 'tagged {:note "metadata"})})

(def ^{:stratum 0} ^:private caller-bindings
  "Printer settings a caller might hold, one var each."
  [{#'*print-length* 1}
   {#'*print-level* 1}
   {#'*print-meta* true}
   {#'*print-dup* true}
   {#'*print-readably* nil}])

(deftest ^{:stratum 0} values-that-differ-past-the-first-element-stay-distinct
  (binding [*print-length* 1]
    (testing "a vector whose second element differs"
      (is (not= (ch/content-hash [:tag {:a 1}]) (ch/content-hash [:tag {:a 2}]))))
    (testing "a map whose second entry differs"
      (is (not= (ch/content-hash {:a 1 :b 2}) (ch/content-hash {:a 1 :b 3}))))))

(deftest ^{:stratum 0} map-keys-that-print-alike-when-truncated-stay-distinct
  ;; Maps are not Comparable, so the canonical comparator orders map keys
  ;; by their printed text. Truncated, both keys print `{:a 1, ...}`,
  ;; compare equal, and the sorted map keeps one entry.
  (let [keyed  {{:a 1 :b 2} :x, {:a 1 :b 3} :y}
        digest (ch/content-hash keyed)]
    (binding [*print-length* 1]
      (is (= digest (ch/content-hash keyed))))))

(def ^{:stratum 0} ^:private one-namespace
  "A map whose keys share one namespace, built out of key order."
  {:a/y 2
   :a/x 1})

(def ^{:stratum 0} ^:private two-namespaces
  "A map whose keys are in two namespaces, which prints without a prefix."
  {:b/y 2
   :a/x 1})

(def ^{:stratum 0} ^:private released-cli-digest
  "The digest of `one-namespace` from the released CLI, which runs under
   babashka with `*print-namespace-maps*` true on every thread."
  "25a105f1313fd600fbc8be092daeea3bb3adc98b690c4eb269896685087c2009")

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-namespace-maps-print-as-the-released-cli-printed-them
  (doseq [setting [true false]]
    (testing (str "given *print-namespace-maps* " setting " → the #:ns{...} form and the released CLI's digest")
      (binding [*print-namespace-maps* setting]
        (is (= "#:a{:x 1, :y 2}" (ch/canonical-edn one-namespace)))
        (is (= released-cli-digest (ch/content-hash one-namespace)))
        (is (= "{:a/x 1, :b/y 2}" (ch/canonical-edn two-namespaces)))))))

(deftest ^{:stratum 1} caller-printer-bindings-do-not-reach-the-digest
  (let [bare   (pr-str sample)
        edn    (ch/canonical-edn sample)
        digest (ch/content-hash sample)]
    (doseq [bindings caller-bindings]
      (testing (str (ffirst bindings) " " (pr-str (val (first bindings))))
        (with-bindings bindings
          (is (not= bare (pr-str sample)) "the binding does change plain pr-str")
          (is (= edn (ch/canonical-edn sample)))
          (is (= digest (ch/content-hash sample))))))))
