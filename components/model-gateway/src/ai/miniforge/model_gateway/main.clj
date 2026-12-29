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
(ns ai.miniforge.model-gateway.main
  "The gateway program's entry point, run in its sidecar as
   `bb -cp <program dir> -m ai.miniforge.model-gateway.main <config.edn>`
   (N11-delta-2 §5.8.4).

   The config file holds the backend's `:gateway` declaration, the
   upstream, the port and the limits. The token, the value and, under
   `:restricted`, the address to bind arrive later in a tmpfs file the
   executor writes from stdin. The gateway reads and
   deletes it before it listens, then prints its ready line. On the
   runtime's stop signal it stops accepting, waits up to the config's
   `:drain-ms` for requests in flight, and prints its drained line with the
   request count (§5.8.10). Once its config's `:lifetime-ms` has passed
   since its ready line, it prints its lifetime line and stops in the same
   way (§5.8.9). A config without a `:drain-ms` from 1 to
   `limits/max-drain-ms`, or without a positive `:lifetime-ms`, does not
   start. Every line it prints is an EDN map; none holds the token or the
   value."
  (:require
   [ai.miniforge.model-gateway.http.server :as server]
   [ai.miniforge.model-gateway.limits :as limits]
   [ai.miniforge.model-gateway.messages :as messages]
   [ai.miniforge.model-gateway.redact :as redact]
   [cheshire.core :as json]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.string :as str]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} log!
  "Prints `entry` as one EDN line on stdout."
  [entry]
  (locking *out*
    (prn entry)
    (flush)))

(defn ^{:stratum 0} config-problem
  "Why the gateway cannot start with `config`, or nil: `:drain-ms-invalid`
   unless its `:drain-ms`, which the executor sets from the backend's
   declaration, is an integer from 1 to `limits/max-drain-ms`, then
   `:lifetime-ms-invalid` unless its `:lifetime-ms`, which the executor
   sets from the run's time limit, is a positive integer. The gateway has
   no drain time or lifetime of its own."
  [config]
  (let [drain (:drain-ms config)]
    (cond
      (not (and (pos-int? drain) (<= drain limits/max-drain-ms))) :drain-ms-invalid
      (not (pos-int? (:lifetime-ms config)))                      :lifetime-ms-invalid)))

(defn ^{:stratum 0} end-lifetime!
  "Ends the gateway once its lifetime has passed (N11-delta-2 §5.8.9):
   marks `stopping`, prints the lifetime line, then calls `exit!` with 0,
   whose shutdown hook drains as the stop signal's does. Does neither when
   `stopping` already holds true, as a stop signal that came first sets it,
   so the drained line stays the last. It holds `stopping`'s lock while it
   prints, and the hook takes that lock to set it."
  [stopping log! exit!]
  (when (locking stopping
          (when-not @stopping
            (reset! stopping true)
            (log! {:model-gateway/lifetime-ended true})
            true))
    (exit! 0)))

(defn ^{:stratum 0} await-secret!
  "Waits up to `wait-ms` for the secret file at `path`, reads it and
   deletes it. Returns `{:token :value :bind}`, or nil when the file does not
   arrive or does not parse. A parse error is not printed: its message
   could quote the file."
  [path wait-ms]
  (let [f        (io/file path)
        deadline (+ (System/currentTimeMillis) wait-ms)]
    (loop []
      (cond
        (.exists f)                             (let [text (slurp f)]
                                                  (io/delete-file f)
                                                  (try (edn/read-string text)
                                                       (catch Exception _ nil)))
        (< (System/currentTimeMillis) deadline) (do (Thread/sleep 50) (recur))
        :else                                   nil))))

(defn ^{:stratum 0} interrupted-event
  "The bytes that end a stream the upstream cut (N11-delta-2 §5.8.7 item 4):
   the backend's `:stream-interrupted` event with `message` at
   [:data :error :message]. The two leading newlines end any event the cut
   left open. The data is serialized as one line of JSON, which escapes
   quotes, backslashes and newlines, so no message can break the frame."
  [{:keys [event data]} message]
  (.getBytes (str "\n\nevent: " event "\ndata: "
                  (json/generate-string (assoc-in data [:error :message] message)) "\n\n")
             "UTF-8"))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} context
  "The relay context for `config` and `secret`, with `transport`, or a
   refusal: `{:refusal :value-too-short}` when the value gets no redactor
   (`redact/redactor`), and `{:refusal :value-blank}` for a value of
   whitespace alone, however long. The gateway does not start with
   either."
  [{:keys [declaration upstream max-body max-event]} {:keys [token value]} transport]
  (let [redactor (redact/redactor value token)
        refusal  (or (:refusal redactor) (when (str/blank? value) :value-blank))]
    (if refusal
      {:refusal refusal}
      {:declaration       declaration
       :upstream          upstream
       :token             token
       :value             value
       :max-body          max-body
       :max-event         max-event
       :transport         transport
       :redactor          redactor
       :interrupted-event (interrupted-event (:stream-interrupted declaration)
                                             (messages/t :stream-interrupted))})))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} -main
  "Starts the gateway described by the config file at `config-path`."
  [config-path]
  (let [config  (edn/read-string (slurp config-path))
        invalid (config-problem config)
        {:keys [token value] :as secret} (when-not invalid
                                           (await-secret! (:secret-file config) (:secret-wait-ms config)))
        ctx     (when (and (string? token) (seq token) (string? value))
                  (context config secret (server/java-transport (server/http-client)
                                                                (get config :response-timeout-ms
                                                                     server/default-response-timeout-ms))))
        problem (cond invalid invalid
                      ctx     (:refusal ctx)
                      :else   :no-secret)]
    (if problem
      (do (binding [*out* *err*]
            (println (messages/system problem {:min redact/min-value-bytes :max limits/max-drain-ms})))
          (System/exit 1))
      (let [tally    (atom {:started 0 :written 0})
            stopping (atom false)
            stop     (server/start! ctx log! tally config (get secret :bind "0.0.0.0"))]
        ;; The runtime's stop signal (SIGTERM) and the lifetime's exit run
        ;; this hook: no new connection is accepted, and the drained line
        ;; closes the evidence release reads (N11-delta-2 §5.8.10).
        (.addShutdownHook (Runtime/getRuntime)
                          (Thread. ^Runnable (fn []
                                               (locking stopping (reset! stopping true))
                                               (stop)
                                               (server/drain! tally log! (:drain-ms config)))))
        (log! {:model-gateway/ready true :port (:port config)})
        (doto (Thread. ^Runnable (fn []
                                   (Thread/sleep (long (:lifetime-ms config)))
                                   (end-lifetime! stopping log! #(System/exit %))))
          (.setDaemon true)
          (.start))
        @(promise)))))
