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
(ns ai.miniforge.event-stream.sinks.fleet
  "The fleet sink: batches events and POSTs each batch to fleet command
   over HTTP."
  (:require
   [ai.miniforge.event-stream.messages :as messages]
   [ai.miniforge.logging.interface :as logging]
   [cheshire.core :as json]
   [slingshot.slingshot :refer [try+]])
  (:import
   [java.net.http HttpClient HttpResponse$BodyHandlers]
   [java.util.concurrent CompletableFuture TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private default-fleet-sink-batch-size
  "Events buffered before the fleet HTTP sink flushes a batch. 10 keeps
   request overhead low without holding events long enough to lose many on a
   crash between flushes."
  10)

(def ^{:stratum 0} ^:private default-fleet-sink-flush-interval-ms
  "Maximum time the fleet HTTP sink holds a partial batch before flushing it
   regardless of size — bounds delivery latency for low event rates. 5s."
  5000)

(def ^{:stratum 0} ^:private default-fleet-sink-timeout-ms
  "HTTP request timeout for a fleet-sink batch POST. 10s — generous for a
   batched upload over a slow link, short enough that a hung endpoint doesn't
   stall the flush loop indefinitely."
  10000)

(defn- ^{:stratum 0} nonfatal? [value] (not (instance? Error value)))

(defn- ^{:stratum 0} rejected? [endpoint status]
  (when (>= status java.net.HttpURLConnection/HTTP_BAD_REQUEST)
    (binding [*out* *err*] (println (messages/t :fleet-sink.system/http-error {:url endpoint :status status})))
    true))

(defn- ^{:stratum 0} drain-batch! [state {:keys [timeout-ms]}]
  ;; Never wait for the publisher lock here. A blocked POST may outlast the budget.
  ;; Concurrent drains use their own snapshot. Neither can acknowledge a later send.
  (let [{:keys [batch active failures seen]} @state
        {:keys [^CompletableFuture alarm done]} (or batch active)]
    (when alarm (.complete alarm true))
    (try+
      (let [total (if done (deref done timeout-ms :timeout) failures)]
        (when (number? total) (swap! state update :seen max total))
        (cond (= :timeout total) {:ok? false :reason :timeout}
              (> total seen) {:ok? false :reason :sink-error}
              :else {:ok? true}))
      (catch InterruptedException _
        (.interrupt (Thread/currentThread))
        {:ok? false :reason :interrupted}))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} fleet-sink
  "Create a fleet sink that sends events to fleet command via HTTP.

   Arguments:
     opts - Map with required:
       :url - Fleet command URL (e.g., https://fleet.miniforge.ai)
       :api-key - API key for authentication
     Optional:
       :batch-size - Number of events to batch (default 10)
       :flush-interval-ms - Max time before flushing (default 5000)
       :timeout-ms - HTTP timeout (default 10000)
       :http-client - java.net.http.HttpClient instance (default: HttpClient/newHttpClient)

   Returns: Sink function (fn [event] -> nil)"
  [opts]
  ;; Missing-config throws are PROGRAMMER ERROR guards per standards
  ;; rule 005 §programmer-error-guards: IllegalArgumentException is the
  ;; rule-prescribed shape (not throw-anomaly! — that's for boundary
  ;; namespaces, and `event-stream.sinks` is not one). The constructor
  ;; has no return-value channel to surface an anomaly map without
  ;; breaking caller expectations of a callable sink.
  (let [url         (or (:url opts)
                        (throw (IllegalArgumentException.
                                 (messages/t :fleet-sink.system/missing-url))))
        api-key          (or (:api-key opts)
                             (throw (IllegalArgumentException.
                                      (messages/t :fleet-sink.system/missing-api-key))))
        batch-size       (:batch-size opts default-fleet-sink-batch-size)
        flush-interval-ms (:flush-interval-ms opts default-fleet-sink-flush-interval-ms)
        timeout-ms       (:timeout-ms opts default-fleet-sink-timeout-ms)
        http-client      (or (:http-client opts) (HttpClient/newHttpClient))
        ;; Fleet command accepts the batch at this fixed route relative to the configured origin.
        endpoint         (str url "/events")
        state            (atom {:failures 0 :seen 0})]

    ;; Hold the monitor only to transfer ownership. One full batch can wait
    ;; behind an active POST. A stale timer cannot take a later batch.
    (letfn [(claim! [^CompletableFuture alarm]
              (locking state
                (let [{:keys [active batch]} @state]
                  (when (identical? alarm (:alarm batch))
                    (.complete alarm ::inline)
                    (when-not active
                      (swap! state assoc :batch nil :active (assoc batch :owner (Thread/currentThread)))
                      batch)))))
            (finish! [done failed?]
              (let [finish #(cond-> (dissoc % :active) failed? (update :failures inc))
                    {:keys [failures batch]} (locking state (swap! state finish))
                    ^CompletableFuture pending (:alarm batch)]
                (.complete ^CompletableFuture done failures)
                (when (and pending (.isDone pending))
                  (Thread/startVirtualThread #(flush-batch! pending)))))
            (flush-batch! [alarm]
              (when-let [{:keys [events done]} (claim! alarm)]
                (let [failed? (volatile! true)]
                  ;; try+ per standards rule 211 — boundary catch around
                  ;; Java HttpClient.send. The component's other plain
                  ;; `try` sites (file write, mkdirs, etc.) predate this
                  ;; rule and are migrated opportunistically (211 §migration).
                  (try+
                    (let [body     (json/generate-string {:events events})
                          request  (logging/build-json-post endpoint body api-key timeout-ms)
                          response (.send http-client request (HttpResponse$BodyHandlers/discarding))]
                      (vreset! failed? (rejected? endpoint (.statusCode response))))
                    (catch InterruptedException e
                      ;; Preserve interrupt semantics for callers.
                      (.interrupt (Thread/currentThread))
                      (binding [*out* *err*]
                        (println (messages/t :fleet-sink.system/interrupted
                                             {:error (ex-message e)}))))
                    (catch nonfatal? _
                      (binding [*out* *err*]
                        (println (messages/t :fleet-sink.system/flush-error
                                             {:error (ex-message (:throwable &throw-context))}))))
                    (finally (finish! done @failed?))))))
            (schedule! [^CompletableFuture alarm]
              ;; The timer only wakes a virtual thread. It never performs HTTP.
              (try+
                (.completeOnTimeout alarm true flush-interval-ms TimeUnit/MILLISECONDS)
                (Thread/startVirtualThread #(when (true? (.join alarm)) (flush-batch! alarm)))
                (catch nonfatal? _ (flush-batch! alarm))))
            (enqueue! [event]
              (locking state
                (let [{:keys [active] current :batch} @state
                      feedback? (identical? (Thread/currentThread) (:owner active))
                      full? (and current (>= (count (:events current)) batch-size))]
                  (cond
                    ;; The transport cannot wait on itself. Report a feedback
                    ;; loop or overflow to drain instead of blocking forever.
                    (and feedback? (or full? (:recursive? active))) (do (swap! state update :failures inc) nil)
                    full? [:wait (:done current)]
                    :else
                    (let [batch (or current {:alarm (CompletableFuture.) :done (CompletableFuture.) :events []})
                          queued (cond-> (update batch :events conj event) feedback? (assoc :recursive? true))]
                      (swap! state assoc :batch queued)
                      (cond (>= (count (:events queued)) batch-size) [:send (:alarm queued)]
                            (nil? current) [:arm (:alarm queued)]))))))
            (accept! [event]
              (let [[action value] (enqueue! event)]
                (case action
                  :wait (do (.join ^CompletableFuture value) (recur event))
                  :send (flush-batch! value)
                  :arm (schedule! value)
                  nil)))]
      (with-meta (fn [event] (accept! event) nil) {:drain (partial drain-batch! state)}))))
