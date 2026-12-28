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
(ns ai.miniforge.sandbox-http.orders-test
  (:require
   [ai.miniforge.sandbox-http.orders :as orders]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} installation []
  {:proof (apply str (repeat 64 "c")) :tenant (random-uuid) :environment (random-uuid) :timeout-ms 7000})

(defn- ^{:stratum 0} reply [body]
  {:exec/exit 0 :exec/stderr ""
   :exec/stdout (str "HTTP/1.0 200 OK\r\nServer: BaseHTTP/0.6 Python/3.13.12\r\n"
                     "Date: Sun, 27 Dec 2026 15:25:00 GMT\r\nContent-Type: application/json\r\n"
                     "Content-Length: " (count body) "\r\n\r\n" body)})

(defn- ^{:stratum 0} sample []
  {:fingerprint (apply str (repeat 64 "e"))
   :customers [{:id 1 :name "Example"}]
   :orders [{:id 1 :customer 1 :paid false :due "2025-12-31T00:00:00Z"}]})

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} bind-the-application-read
  (let [config (installation)
        challenge (random-uuid)
        request {:challenge challenge}
        data (merge (select-keys config [:tenant :environment]) request {:revision 1 :orders []})
        read! #(orders/request! (assoc config :exec! (constantly (reply (json/generate-string %)))) :read request)]
    (is (= data (read! data)))
    (doseq [order [100 4281]]
      (let [row {:order order :customer "Example" :due "2025-12-31T00:00:00Z"}
            expected (assoc data :orders [row])]
        (is (= expected (read! expected)))))
    (doseq [changed [(assoc data :challenge (random-uuid)) (assoc data :tenant (random-uuid))
                     (assoc data :environment (random-uuid)) (assoc data :revision 1.0)
                     (assoc data :revision 0) (assoc data :secret (:proof config))
                     (assoc data :orders [{}]) (assoc data :orders [{:order 1 :customer "X" :due "x"}])]]
      (is (nil? (read! changed))))))

(deftest ^{:stratum 1} check-the-exact-mutation-revision
  (let [config (installation)
        captured (atom [])
        run! (fn [result command] (swap! captured conj command) (reply (json/generate-string result)))
        send! #(orders/request! (assoc config :exec! (partial run! %3)) %1 %2)]
    (doseq [[action args revision] [[:seed (sample) 1]
                                    [:seed (assoc (sample) :orders [] :customers []) 1]
                                    [:pay {:order 1 :revision 1} 2] [:reset {:revision 2} 3]]]
      (is (nil? (send! action args {:revision (inc revision)})))
      (is (= {:revision revision} (send! action args {:revision revision})))
      (let [{:exec/keys [stdin argv timeout-ms]} (last @captured)
            [head payload] (str/split stdin #"\r\n\r\n" 2)]
        (is (= ["nc" "-w" "5" "127.0.0.1" "8080"] argv))
        (is (= 7000 timeout-ms))
        (is (str/starts-with? head (str "POST /" (name action) " HTTP/1.0\r\n")))
        (is (str/includes? head (str "Content-Length: " (count payload) "\r\n")))
        (is (= (:proof config) (get (json/parse-string payload) "proof")))))
    (is (= 8 (count @captured)))))

(deftest ^{:stratum 1} reject-before-dispatch
  (let [calls (atom 0)
        config (assoc (installation) :exec! (fn [_] (swap! calls inc)))
        seed (sample)]
    (doseq [[action args] [[:seed nil] [:seed (sorted-map "bad" 1)] [:seed (assoc seed :caller "x")]
                           [:seed (assoc-in seed [:customers 0 :name] "unknown")]
                           [:seed (assoc-in seed [:orders 0 :paid] true)]
                           [:seed (assoc-in seed [:orders 0 :due] "invalid")]
                           [:reset {:revision 9007199254740991}] [:pay {:order 1 :revision Long/MAX_VALUE}]
                           [:reset {:revision 1 :seed seed}] [:pay {:order 1 :revision false}]
                           [:read {:challenge "foreign"}] [:other seed]]]
      (is (nil? (orders/request! config action args))))
    (doseq [bad [(assoc config :timeout-ms 0) (assoc config :timeout-ms 15001) (assoc config :proof "bad") (dissoc config :tenant)]]
      (is (nil? (orders/request! bad :seed seed))))
    (is (zero? @calls))))

(deftest ^{:stratum 1} ambiguous-or-unavailable-application
  (let [good (reply "{\"revision\":2}")
        request! #(orders/request! (assoc (installation) :exec! %) :reset {:revision 1})]
    (doseq [result [nil {} (assoc good :exec/timed-out? true) (assoc good :exec/exit 1) (assoc good :exec/stderr "bad")
                    (update good :exec/stdout str "x")
                    (update good :exec/stdout str/replace "200 OK" "409 Conflict")
                    (update good :exec/stdout str/replace "Date:" "Content-Length: 14\r\nDate:")
                    (reply "{\"revision\":2,\"revision\":2}") (reply "{\"revision\":2} {}")
                    (reply "{\"revision\":2.0}") (reply "[") (reply (apply str (repeat 8193 "x")))]]
      (is (nil? (request! (constantly result)))))
    (is (nil? (request! (fn [_] (throw (ex-info "private" {}))))))
    (is (thrown? AssertionError (request! (fn [_] (throw (AssertionError. "fatal"))))))))

(deftest ^{:stratum 1} preserve-cancellation-and-fatal-causes
  (let [calls (atom 0)
        run! #(orders/request! (assoc (installation) :exec! %) :read {:challenge (random-uuid)})
        fail! (fn [cause] (run! (fn [_] (throw (java.util.concurrent.ExecutionException. cause)))))]
    (is (thrown? AssertionError (fail! (AssertionError. "fatal"))))
    (let [answer (fail! (InterruptedException.))
          interrupted? (Thread/interrupted)]
      (is interrupted?)
      (is (nil? answer)))
    (let [valid (reply "{\"revision\":2}")
          finish! (fn [_] (.interrupt (Thread/currentThread)) valid)
          [answer flagged?] (try
                              [(orders/request! (assoc (installation) :exec! finish!) :reset {:revision 1})
                               (.isInterrupted (Thread/currentThread))]
                              (finally (Thread/interrupted)))]
      (is (nil? answer))
      (is flagged?))
    (let [answer (try
                   (.interrupt (Thread/currentThread))
                   (run! (fn [_] (swap! calls inc)))
                   (finally (Thread/interrupted)))]
      (is (nil? answer))
      (is (zero? @calls)))))
