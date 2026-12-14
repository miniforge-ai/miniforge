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
(ns ai.miniforge.latency.config-test
  (:require
   [ai.miniforge.latency.config :as config]
   [ai.miniforge.latency.interface :as latency]
   [clojure.test :refer [deftest is testing]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} config-of
  "A config with buckets at `edges`, named a, b, ..., beyond them `:latency/z`."
  [& edges]
  {:latency/buckets (mapv (fn [edge bucket] {:latency/bucket bucket :latency/below-ms edge})
                          edges [:latency/a :latency/b :latency/c])
   :latency/beyond :latency/z})

(deftest ^{:stratum 0} test-the-shipped-buckets-are-the-powers-of-ten
  (is (= [[:latency/instant 100] [:latency/flow 1000] [:latency/attention 10000] [:latency/waiting 100000]]
         (map (juxt :latency/bucket :latency/below-ms) (:latency/buckets @config/shipped))))
  (is (= :latency/away (:latency/beyond @config/shipped))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-bad-config-fails-naming-the-key
  (doseq [[label bad failing]
          [["edges out of order" (config-of 1000 100) :latency/buckets]
           ["equal edges" (config-of 100 100) :latency/buckets]
           ["an edge of 0" (config-of 0 100) :latency/buckets]
           ["a bucket without an edge" (update (config-of 100) :latency/buckets conj {:latency/bucket :latency/b})
            :latency/buckets]
           ["a bucket with an unknown key" (assoc-in (config-of 100) [:latency/buckets 0 :latency/colour] :red)
            :latency/buckets]
           ["an unqualified bucket name" (assoc-in (config-of 100) [:latency/buckets 0 :latency/bucket] :a)
            :latency/buckets]
           ["no buckets" (config-of) :latency/buckets]
           ["buckets as a map" (assoc (config-of) :latency/buckets {:latency/bucket :latency/a}) :latency/buckets]
           ["no name beyond the edges" (dissoc (config-of 100) :latency/beyond) :latency/beyond]
           ["an unknown key" (assoc (config-of 100) :latency/edge 5) :latency/edge]]]
    (testing (str "given " label " → refused, naming " failing)
      (let [thrown (try (config/checked bad) nil (catch clojure.lang.ExceptionInfo e e))]
        (is (contains? (:errors (ex-data thrown)) failing))
        (is (re-find (re-pattern (str failing)) (str (ex-message thrown)))))))
  (testing "given the caller's print limits at 0 → the message still names the failing key"
    (let [thrown (binding [*print-length* 0 *print-level* 0]
                   (try (config/checked (assoc (config-of 100) :latency/edge 5)) nil
                        (catch clojure.lang.ExceptionInfo e e)))]
      (is (re-find #":latency/edge" (str (ex-message thrown))))))
  (testing "given no config at all → refused"
    (is (thrown? clojure.lang.ExceptionInfo (config/checked nil))))
  (testing "given an edge of 0 → refused at that edge, not only as out of order"
    (let [thrown (try (config/checked (config-of 0 100)) nil (catch clojure.lang.ExceptionInfo e e))]
      (is (some? (get-in (:errors (ex-data thrown)) [:latency/buckets 0 :latency/below-ms])))))
  (testing "given good buckets → the config as given"
    (is (= (config-of 100 1000) (config/checked (config-of 100 1000))))))

(deftest ^{:stratum 1} test-a-bad-config-fails-before-timed-work-runs
  (let [ran (atom false)]
    (testing "given bad shipped buckets → timing throws and the work never runs"
      (with-redefs [config/shipped (delay (config/checked (config-of 1000 100)))]
        (is (thrown? clojure.lang.ExceptionInfo
                     (latency/timed (constantly 0) identity identity {:span/name :work} #(reset! ran true)))))
      (is (false? @ran)))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (config/checked (config-of 1000 100))
  :rcf)
