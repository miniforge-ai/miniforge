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
(ns ai.miniforge.job-service-http.listener-test
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-service-http.listener :as listener]
   [clojure.test :refer [deftest is testing]]
   [org.httpkit.server :as http])
  (:import [java.io StringReader]
           [java.net BindException]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} settings
  {:host "127.0.0.1" :port 0 :max-body-bytes 128 :max-header-line-bytes 256 :shutdown-wait-ms 25})

(defn- ^{:stratum 0} source [value] (StringReader. (pr-str value)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-listener-uses-edn-limits-and-stops-once
  (testing "given an ephemeral listener → validated limits reach the transport and stop is idempotent"
    (let [options (atom nil)
          stops (atom [])
          server (Object.)
          stopped (doto (promise) (deliver true))]
      (with-redefs [http/run-server (fn [handler transport]
                                      (reset! options transport)
                                      (is (= 204 (:status (handler {:request-method :get :uri "/v1/health/live"}))))
                                      server)
                    http/server-port (constantly 45678)
                    http/server-stop! (fn [instance opts] (swap! stops conj [instance opts]) stopped)]
        (let [bound (listener/start! {} (source settings))]
          (is (= ["127.0.0.1" 45678] ((juxt :host :port) bound)))
          (is (= {:ip "127.0.0.1" :port 0 :max-body 128 :max-line 256
                  :server-header nil :legacy-return-value? false} @options))
          (is ((:stop! bound)))
          (is ((:stop! bound)))
          (is (= [[server {:timeout 25}]] @stops)))))))

(deftest ^{:stratum 1} test-listener-start-refusals
  (testing "given missing limits or a bind failure → the caller gets a typed startup fault"
    (let [calls (atom 0)]
      (with-redefs [http/run-server (fn [& _] (swap! calls inc) (throw (BindException.)))]
        (let [fault (listener/start! {} (source (-> settings (dissoc :max-body-bytes)
                                                    (assoc :port "private bad port setting"))))]
          (is (= :anomalies.job-service-http/invalid-listener (anomaly/subtype fault)))
          (is (= #{[:port] [:max-body-bytes]} (set (get-in fault [:anomaly/data :invalid-fields]))))
          (is (not (.contains (pr-str fault) "private bad port setting"))))
        (doseq [limit [1 65537]]
          (is (= :anomalies.job-service-http/invalid-listener
                 (anomaly/subtype (listener/start! {} (source (assoc settings :max-header-line-bytes limit)))))))
        (is (zero? @calls))
        (is (= :anomalies.job-service-http/listen-failed
               (anomaly/subtype (listener/start! {} (source settings)))))
        (is (= 1 @calls))))))

(comment
  (test-listener-start-refusals))
