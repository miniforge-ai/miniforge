;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.hosting-target.local-registry
  "Miniforge's local image registry, `registry-gateway`, as a target file
   names it. It is apart from the other local adapters because it is for
   the JVM only: the gateway serves HTTP with a server Babashka lacks."
  {:miniforge/runtime :jvm-only}
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.hosting-target.config :as config]
   [ai.miniforge.hosting-target.messages :as msg]
   [ai.miniforge.hosting-target.registry-http :as http]
   [ai.miniforge.hosting-target.registry-image :as image]
   [ai.miniforge.hosting-target.registry-limits :as registry-limits]
   [ai.miniforge.registry-gateway.interface :as gateway]
   [ai.miniforge.resource-cleanup.interface :as resource-cleanup]
   [clojure.java.io :as io]
   [clojure.string :as str])
  (:import
   [java.time Duration Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} login-in
  "The registry's own login, as a client's credential, from `file`, which
   holds `user:password`. A line's end after it is not part of it, and any
   other space is. Throws when it has no colon. Nil without a file."
  [file]
  (when file
    ;; slurp takes a URL too, so it gets a File.
    (let [[username secret] (str/split (str/replace (slurp (io/file file)) #"\r?\n\z" "") #":" 2)]
      (when-not secret
        (throw (ex-info (msg/system-t :registry/login-malformed {:file file}) {})))
      {:credential/username username :credential/secret secret})))

(defn- ^{:stratum 0} await-expiry!
  [{:credential/keys [expires-at]}]
  (let [left (Duration/between (Instant/now) expires-at)]
    (when (pos? (compare left Duration/ZERO))
      (Thread/sleep ^Duration left))))

(defn- ^{:stratum 0} seed!
  "Put the image at `repository`'s path in the registry at `url` itself, as
   the registry's owner."
  [url login repository]
  (image/push-at! login (http/uri-at url (second (http/host-and-path repository)))))

(defn- ^{:stratum 0} ask-as-other!
  "Ask the gateway at `host` for a credential, as any client of it can. Only
   the process that runs it is miniforge."
  [host scope]
  (http/outcome :read (http/send! nil "GET" (str "http://" host "/v2/token?scope=" (:scope/run-id scope)))))

(defn- ^{:stratum 0} stop-all!
  "Stop every gateway that `running` holds, also when one of them fails to."
  [running]
  (when-let [gateway (peek @running)]
    (swap! running pop)
    (resource-cleanup/finish! (partial gateway/stop! gateway) (partial stop-all! running))))

(defn- ^{:stratum 0} started!
  "A new gateway with `options`, added to those that `running` holds.
   Throws when it does not start, which fails the check it is for."
  [running options]
  (let [{:anomaly/keys [message] :as new} (gateway/start! options)]
    (when (anomaly/anomaly? new)
      (throw (ex-info message {})))
    (swap! running conj new)
    new))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} target
  "A target for one check. The other host is a second gateway in front of
   the same registry, which knows none of the first one's credentials.
   The gateways of the check before stop."
  [running options login]
  (stop-all! running)
  (let [[registry other] (doall (repeatedly 2 #(started! running options)))
        host (gateway/host registry)]
    {:registry registry
     :push! image/push!
     :pull image/pull
     :other-host (gateway/host other)
     :seed! (partial seed! (:registry/url options) login)
     :await-expiry! await-expiry!
     :disconnect! (partial gateway/stop! registry)
     :issue-as-other! (partial ask-as-other! host)}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2 :adapter/settings-schema config/Registry} image-registry
  "A gateway in front of the registry at `:registry/url`, which only this
   machine should reach. `:registry/login-file` names the file that holds
   its `user:password`, when it has one. The checks leave their images in
   that registry, so give it one of its own. `:close!` stops the last
   check's gateways."
  [{:registry/keys [url login-file]} _directory]
  (let [login (login-in login-file)
        running (atom [])
        options (cond-> (assoc (select-keys registry-limits/limits [:registry/answer-timeout-ms])
                               :registry/url (str/replace (str url) #"/+$" ""))
                  login (assoc :registry/authorization (http/authorization login)))]
    {:make-target (partial target running options login)
     :close! (partial stop-all! running)}))

;------------------------------------------------------------------------------ Rich Comment
(comment (image-registry {:registry/url "http://127.0.0.1:5000"} nil))
