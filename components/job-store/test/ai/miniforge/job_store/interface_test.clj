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
(ns ai.miniforge.job-store.interface-test
  "The interface refuses inputs of the wrong shape before an adapter sees
   them, with scope and key bounds taken from the limits config."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-store.conformance-scenario :as sc]
   [ai.miniforge.job-store.interface :as job-store]
   [ai.miniforge.job-store.interface.protocol :as protocol]
   [ai.miniforge.job-store.limits :as limits]
   [clojure.string :as str]
   [clojure.test :refer [deftest is testing]])
  (:import
   [java.io File]
   [java.util Locale]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} depth (:scope/max-depth limits/loaded))

(def ^{:stratum 0} element (str/join (repeat (:scope/max-element-chars limits/loaded) "e")))

(def ^{:stratum 0} key-chars (:submission/max-idempotency-key-chars limits/loaded))

(defn ^{:stratum 0} invalid? [result] (= :invalid-input (:anomaly/type result)))

(def ^{:stratum 0} outer-bounds
  {:scope/max-depth 16 :scope/max-element-chars 1024 :submission/max-idempotency-key-chars 1024})

(defn ^{:stratum 0} temp-file
  "A temp file holding `text`, deleted when the JVM exits."
  [text]
  (doto (File/createTempFile "limits" ".edn") (spit text) (.deleteOnExit)))

(defn ^{:stratum 0} spy
  "A `JobStore` that records each call in the atom `calls` and answers nil."
  [calls]
  (reify protocol/JobStore
    (create-run! [_ submission] (swap! calls conj [:create-run! submission]) nil)
    (read-run [_ run-id] (swap! calls conj [:read-run run-id]) nil)
    (list-runs [_ scope] (swap! calls conj [:list-runs scope]) nil)
    (append-event! [_ run-id revision event] (swap! calls conj [:append-event! run-id revision event]) nil)
    (run-history [_ run-id] (swap! calls conj [:run-history run-id]) nil)
    (uncommitted-events [_ run-id] (swap! calls conj [:uncommitted-events run-id]) nil)))

(defn ^{:stratum 0} under-locale
  "`(f)` with the JVM's default locale set to `tag`, restored after."
  [tag f]
  (let [before (Locale/getDefault)]
    (Locale/setDefault (Locale/forLanguageTag tag))
    (try (f) (finally (Locale/setDefault before)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} reloaded-answers
  "How the default locale prints 1, then, with `limits` reloaded, what a
   scope at the configured bounds and one past them list as."
  []
  (require 'ai.miniforge.job-store.limits :reload)
  (let [s (job-store/memory-store)
        at-bounds (job-store/list-runs s (vec (repeat depth element)))
        past-bounds (job-store/list-runs s [(str element "e")])]
    [(format "%d" 1) at-bounds (invalid? past-bounds)]))

(deftest ^{:stratum 1} invalid-input-test
  (let [s (job-store/memory-store)]
    (job-store/create-run! s (sc/submission ["t"] "k0" :a 1))
    (doseq [result [(job-store/create-run! s (dissoc (sc/submission ["tenant-a"] "k" :a 1) :submission/scope))
                    (job-store/create-run! s (sc/submission ["tenant-a"] " " :a 1))
                    (job-store/create-run! s (sc/submission ["tenant-a"] (str/join (repeat (inc key-chars) "k")) :a 1))
                    (job-store/create-run! s (assoc-in (sc/submission ["t"] "k" :a 1) [:submission/admission :run/id] "x"))
                    (job-store/read-run s "not-a-uuid")
                    (job-store/append-event! s (sc/id 1) -1 (first sc/path))
                    (job-store/append-event! s (sc/id 1) 0 {:event/to :running})
                    (job-store/append-event! s (sc/id 404) 0 {:event/to :running})
                    (job-store/append-event! s (sc/id 1) 7 {:event/to :running})
                    (job-store/read-run :not-a-store (sc/id 1))]]
      (is (invalid? result)))))

(deftest ^{:stratum 1} admission-test
  (let [calls (atom [])
        s (spy calls)
        submitted #(job-store/create-run! s (assoc (sc/submission ["t"] "k" :a 1) :submission/admission %))]
    (testing "given an admission admit refuses → invalid, and the adapter is not called"
      (is (every? invalid? (map submitted [{} (dissoc (sc/admission 1) :run/policy-revision)
                                           (assoc (sc/admission 1) :run/tenant "t")])))
      (is (= [] @calls)))
    (testing "given an admission admit takes → the adapter is called"
      (submitted (sc/admission 1))
      (is (= [:create-run!] (map first @calls))))))

(deftest ^{:stratum 1} scope-test
  (let [s (job-store/memory-store)]
    (testing "a scope element is visible ASCII: none is empty, blank, spaced or out of range"
      (doseq [scope [[] [""] [" "] ["tenant a"] ["tenant-a" ""] ["tenant\u0000a"] ["ténant"] ["\uD800"]
                     '("tenant-a") [:tenant-a] [(sc/id 1)]]]
        (is (invalid? (job-store/list-runs s scope)) (pr-str scope))
        (is (invalid? (job-store/create-run! s (sc/submission scope "k" :a 1))) (pr-str scope))))
    (testing "depth and element length are the configured ones"
      (is (= [] (job-store/list-runs s (vec (repeat depth element)))))
      (is (invalid? (job-store/list-runs s (vec (repeat (inc depth) "t")))))
      (is (invalid? (job-store/list-runs s [(str element "e")]))))
    (testing "limits at their outer bounds are taken; limits past them, or off their schema, are a fault"
      (is (= outer-bounds (limits/checked outer-bounds)))
      (doseq [[k v] [[:scope/max-depth 0] [:scope/max-depth 17] [:scope/max-element-chars 1025]
                     [:submission/max-idempotency-key-chars 1025]]]
        (is (= :anomalies.job-store/invalid-limits (anomaly/subtype (limits/checked (assoc limits/loaded k v)))) (str k v))))
    (testing "a limits source that is missing or not EDN is a fault, not a throw"
      (doseq [source [nil (temp-file "{:job-store/limits")]]
        (is (= :anomalies.job-store/unreadable-limits (anomaly/subtype (limits/read-limits source))) (str source))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} non-ascii-digit-locale-test
  (testing "under a locale that prints digits outside ASCII, the limits load and bound scopes as configured"
    (is (= ["\u0661" [] true] (under-locale "ar-EG" reloaded-answers)))))
