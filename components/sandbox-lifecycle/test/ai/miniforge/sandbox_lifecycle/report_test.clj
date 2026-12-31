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
(ns ai.miniforge.sandbox-lifecycle.report-test
  (:require
   [ai.miniforge.sandbox-lifecycle.report :as report]
   [clojure.test :refer [deftest is]])
  (:import
   (java.nio.charset StandardCharsets)
   (java.security MessageDigest)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} report-limit
  "Allow 64 KiB so the full orders inventory fits when the test is about content."
  (* 64 1024))

(def ^{:stratum 0} sample
  {:report/version "sandbox/v1.0" :target :synthetic :revision "test" :inventory-revision "exercise"
   :adapters {"orders" "fixture"} :observer "observer" :configuration-digest (apply str (repeat 64 "a"))
   :started-at "2026-01-01T00:00:00Z" :ended-at "2026-01-01T00:01:00Z"
   :checks [{:scope "fixture" :check "initial" :expected "refused" :source "test" :status :pass :evidence-ref "one"}]})

(defn ^{:stratum 0} sha [data]
  (let [digest (.digest (MessageDigest/getInstance "SHA-256") data)]
    (apply str (map #(format "%02x" %) digest))))

(defn ^{:stratum 0} utf8 [text] (.getBytes ^String text StandardCharsets/UTF_8))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} inspect [raw]
  (report/decode report-limit raw (sha raw)))

(deftest ^{:stratum 1} bind-exact-bytes-and-size
  (let [data (utf8 (pr-str sample))
        size (alength data)
        valid #(report/decode %1 %2 (sha data))]
    (is (= sample (valid size data)))
    (is (nil? (valid (dec size) data)))
    (is (nil? (valid (inc size) (utf8 (str (pr-str sample) " ")))))
    (is (nil? (report/decode size data nil)))
    (is (nil? (valid size nil)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} require-one-data-only-document
  (let [text (pr-str sample)]
    (doseq [invalid ["" "{}" (str text " {}") (str "#_ {} " text) (str text " #inst \"2026\"")
                     (str "{:revision \"test\" " (subs text 1))
                     (str "{:metadata {\"note\" \"a\" \"note\" \"b\"} " (subs text 1))
                     (str "{:metadata {\"note\" \"\\ud800\"} " (subs text 1))
                     (str "{:metadata {\"note\" #uuid \"00000000-0000-0000-0000-000000000000\"} " (subs text 1))]]
      (is (nil? (inspect (utf8 invalid)))))
    (is (nil? (inspect (byte-array (concat (utf8 ";") [-61 40] (utf8 (str "\n" text)))))))
    (is (= sample (inspect (utf8 (str "; ignored {} #tag\n" text)))))))

(deftest ^{:stratum 2} reject-invalid-fields
  (doseq [invalid [(assoc sample :report/version "sandbox/v1.1") (assoc sample :observer " ")
                   (assoc sample :ended-at "2025-12-31T23:59:59Z")
                   (assoc sample :ended-at "2026-01-01T00:01:00.000Z") (assoc sample :adapters {})
                   (assoc sample :target :local) (assoc sample :metadata {"note" 1})
                   (assoc sample :checks []) (assoc sample :private "x") (assoc sample :started-at "unknown")
                   (assoc sample :configuration-digest (apply str (repeat 64 "G")))
                   (assoc-in sample [:checks 0 :status] :passed) (assoc-in sample [:checks 0 :unexpected] "x")
                   (assoc-in sample [:checks 0 :missing-reason] "also passed")
                   (update-in sample [:checks 0] dissoc :evidence-ref)]]
    (is (nil? (inspect (utf8 (pr-str invalid)))))))

(deftest ^{:stratum 2} bound-depth-without-counting-quoted-text
  (let [value (assoc sample :metadata {"note" "[]#[{; \"\\λ"})]
    (is (= value (inspect (utf8 (pr-str value)))))
    (is (nil? (inspect (utf8 (str (apply str (repeat 4000 "[")) (apply str (repeat 4000 "]")))))))))

(deftest ^{:stratum 2} keep-failed-and-unrun-checks
  (doseq [target [:real-local :synthetic :hosted]
          status [:fail :unrun]]
    (let [row (-> (first (:checks sample)) (dissoc :evidence-ref) (assoc :status status))
          result #(assoc sample :target target :checks [%])
          read-row #(inspect (utf8 (pr-str (result %))))
          missing (assoc row :missing-reason (apply str (repeat 256 "a")))]
      (is (= (result missing) (read-row missing)))
      (is (nil? (read-row (update missing :missing-reason str "a"))))
      (is (nil? (read-row row))))))

(comment (inspect (utf8 (pr-str sample))))
