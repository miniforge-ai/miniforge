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

(defn- ^{:stratum 0} arm! [^CompletableFuture alarm interval]
  (.completeOnTimeout alarm true interval TimeUnit/MILLISECONDS))

(defn- ^{:stratum 0} drain-batch! [state {:keys [timeout-ms]}]
  ;; Never wait for the publisher lock here. A blocked POST may outlast the budget.
  ;; Concurrent drains use their own snapshot. Neither can acknowledge a later send.
  (let [{:keys [batch active failures seen]} @state
        {:keys [^CompletableFuture alarm done]} (or batch active)]
    (when alarm (.complete alarm true))
    (try+
      (let [total (if done (deref done timeout-ms :timeout) failures)]
        (if (= :timeout total)
          {:ok? false :reason :timeout}
          (do (swap! state update :seen max total)
              (if (> total seen) {:ok? false :reason :sink-error} {:ok? true}))))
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
       :schedule - Arm a CompletableFuture for the interval in ms (optional clock injection)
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
        nonfatal?        (fn [value] (not (instance? Error value)))
        schedule         (:schedule opts arm!)
        gate             (java.util.concurrent.locks.ReentrantLock.)
        state            (atom {:failures 0 :seen 0})]

    ;; Serialize admission with transport. A slow send applies backpressure
    ;; instead of filling a work queue. A late callback only owns its own alarm.
    (letfn [(serialized! [f]
              (.lock gate)
              (try+ (f)
                    (finally
                      (try+ (while (and (:deferred @state) (nil? (:active @state)))
                              (flush-batch! (get-in @state [:batch :alarm])))
                            (finally (.unlock gate))))))
            (flush-batch! [^CompletableFuture alarm]
              (let [{:keys [batch]} @state
                    {:keys [events done]} batch
                    failed? (volatile! true)]
                (when (identical? alarm (:alarm batch))
                  (swap! state assoc :batch nil :active batch :deferred false)
                  (.complete alarm ::inline)
                  ;; try+ per standards rule 211 — boundary catch around
                  ;; Java HttpClient.send. The component's other plain
                  ;; `try` sites (file write, mkdirs, etc.) predate this
                  ;; rule and are migrated opportunistically (211 §migration).
                  (try+
                    (let [body     (json/generate-string {:events events})
                          request  (logging/build-json-post (str url "/events") body api-key timeout-ms)
                          response (.send http-client request (HttpResponse$BodyHandlers/discarding))]
                      (if (< (.statusCode response) 400)
                        (vreset! failed? false)
                        (binding [*out* *err*]
                          (println (messages/t :fleet-sink.system/http-error
                                               {:url    (str url "/events")
                                                :status (.statusCode response)})))))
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
                    (finally
                      (let [finish #(-> % (dissoc :active) (update :failures (if @failed? inc identity)))]
                        (deliver done (:failures (swap! state finish)))))))))

            (await-batch! [^CompletableFuture alarm]
              ;; Joining on a virtual thread isolates timers from HTTP. A failed
              ;; deadline still owes the batch a send. The threshold disarms it.
              (when-not (= ::inline (try+ (.join alarm) (catch nonfatal? _ ::failed)))
                (serialized! #(flush-batch! alarm))))
            (accept! [event]
              (let [current (:batch @state)
                    batch (or current {:alarm (CompletableFuture.) :events [] :done (promise)})
                    {:keys [alarm events] :as queued} (update batch :events conj event)]
                ;; Reentrant publishes cannot wait for their own POST. Stage at
                ;; most one next batch and report any overflow on drain.
                (if (and (:active @state) (> (count events) batch-size))
                  (swap! state update :failures inc)
                  (do (swap! state assoc :batch queued)
                      (cond
                        (:active @state) (swap! state assoc :deferred true)
                        (>= (count events) batch-size) (flush-batch! alarm)
                        (nil? current)
                        (try+
                          (Thread/startVirtualThread #(await-batch! alarm))
                          (schedule alarm flush-interval-ms)
                          (catch InterruptedException _ (.interrupt (Thread/currentThread)) (flush-batch! alarm))
                          (catch nonfatal? _ (flush-batch! alarm)))))))
              nil)]
      (with-meta (fn [event] (serialized! #(accept! event))) {:drain (partial drain-batch! state)}))))
