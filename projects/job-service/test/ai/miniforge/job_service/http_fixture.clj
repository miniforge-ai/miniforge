;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester (christopher@miniforge.ai)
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
(ns ai.miniforge.job-service.http-fixture
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.caller-identity.interface :as caller]
   [ai.miniforge.job-service-http.composition :as hosted]
   [ai.miniforge.job-store.interface :as job-store]
   [ai.miniforge.ledger-store.interface :as ledger]
   [clojure.java.io :as io]
   [clojure.test :refer [is]])
  (:import
   [java.io StringReader]
   [java.net URI]
   [java.net.http HttpClient HttpRequest HttpRequest$BodyPublishers HttpResponse$BodyHandlers]
   [java.nio.charset StandardCharsets]
   [java.security MessageDigest]
   [java.time Duration Instant]
   [java.util HexFormat]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} timeout (Duration/ofSeconds 5))

(def ^{:stratum 0} fixture-time (Instant/parse "2026-12-13T08:00:00Z"))

(def ^{:stratum 0} fixture-keys {"app-a" (format "%064x" 1) "app-b" (format "%064x" 2)})

(def ^{:stratum 0} workflow {:id "implement" :version "1.0.0" :input-schema {}})

(defn ^{:stratum 0} submit-body
  ([value] (submit-body value ""))
  ([value extra]
   (str "{\"api_version\":\"1.0\",\"workflow\":{\"id\":\"implement\",\"version\":\"1.0.0\"},"
        "\"inputs\":{\"task\":\"" value "\"}" extra "}")))

(defn- ^{:stratum 0} authority [actor]
  (let [members (:directory/members caller/conformance-scenario)
        principal-id (some (fn [[id member]]
                             (when (= actor (get-in member [:member/principal :principal/display-name])) id))
                           members)]
    [(if (= actor "erin") "app-b" "app-a") principal-id]))

(def ^{:stratum 0} transport
  {:host "127.0.0.1" :port 0 :max-body-bytes 4096 :max-header-line-bytes 8192 :shutdown-wait-ms 1000})

(defn- ^{:stratum 0} require-success [answer]
  (when (anomaly/anomaly? answer)
    (throw (ex-info "Job service fixture failed" {:subtype (anomaly/subtype answer)})))
  answer)

(defn- ^{:stratum 0} sha256 [^String body]
  (.formatHex (HexFormat/of) (.digest (MessageDigest/getInstance "SHA-256") (.getBytes body StandardCharsets/UTF_8))))

(defn ^{:stratum 0} remove-fixture! [path]
  (doseq [file (reverse (file-seq (io/file path)))]
    (io/delete-file file)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} send!
  [^HttpClient client port actor path & [body {:keys [idempotency-key discard-body?]}]]
  (let [[caller-id principal-id] (authority actor)
        at (str (.getEpochSecond fixture-time))
        content-type "application/json"
        key (or idempotency-key "sample-key")
        method (if (some? body) "POST" "GET")
        signed {:material/caller-id caller-id :material/principal-id principal-id :material/timestamp at
                :material/request (cond-> {:request/method method :request/target path
                                           :request/body-sha256 (sha256 (or body ""))}
                                    body (assoc :request/idempotency-key key :request/content-type content-type))}
        signature (caller/request-signature (fixture-keys caller-id) signed)
        builder (doto (HttpRequest/newBuilder (URI/create (str "http://127.0.0.1:" port path)))
                  (.timeout timeout)
                  (.header "X-Miniforge-Caller" caller-id)
                  (.header "X-Miniforge-Principal" (str principal-id))
                  (.header "X-Miniforge-Timestamp" at)
                  (.header "X-Miniforge-Signature" signature))]
    (when (some? body)
      (.header builder "Content-Type" content-type)
      (.header builder "Idempotency-Key" key)
      (.POST builder (HttpRequest$BodyPublishers/ofString body)))
    (let [body-handler (if discard-body?
                         (HttpResponse$BodyHandlers/discarding)
                         (HttpResponse$BodyHandlers/ofString))
          response (.send client (.build builder) body-handler)]
      {:status (.statusCode response) :body (.body response)})))

(defn ^{:stratum 1} with-service [path calls f]
  (let [directory (assoc caller/conformance-scenario :directory/signing-keys fixture-keys)
        adapter (require-success (caller/signed-reference-adapter directory {:now (constantly fixture-time)}))
        ledger (require-success (ledger/file-ledger path))
        store (require-success (job-store/ledger-backed-store ledger))
        running (require-success
                 (hosted/start! {:ledger ledger
                                 :recovery {:interval-ms 60000 :page-size 16 :shutdown-wait-ms 5000
                                            :read-page! (constantly {:candidates [] :next-cursor nil})
                                            :authorize! (constantly false)}
                                 :listener-settings (StringReader. (pr-str transport))
                                 :service-ports {:authenticator adapter :authorizer adapter
                                                 :workflows [workflow] :paging {:page-size 1}
                                                 :store-write-ready? #(job-store/probe-ledger-write! ledger)
                                                 :ownership-ready? (constantly true)}
                                 :runner-ports {:load-workflow identity
                                                :run-workflow! (fn [_ run-id inputs]
                                                                 (swap! calls conj [run-id inputs])
                                                                 :completed)}}))]
    (try
      (f (:port running) store)
      (finally
        (let [answer ((:stop! running))]
          (is (empty? (get-in answer [:runner/shutdown :job-runner/unfinished])))
          (is (= answer ((:stop! running)))))))))
