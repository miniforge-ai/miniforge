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
   [ai.miniforge.hosting-target.registry-http :as http]
   [ai.miniforge.hosting-target.registry-image :as image]
   [ai.miniforge.registry-gateway.interface :as gateway]
   [ai.miniforge.registry-scope.interface.protocol :as protocol]
   [clojure.string :as str])
  (:import
   [java.time Duration Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} login-in
  "The registry's own login, as a client's credential, from `file`, which
   holds `user:password`. Nil without a file."
  [file]
  (when file
    (zipmap [:credential/username :credential/secret] (str/split (str/trim (slurp file)) #":" 2))))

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
  (http/outcome (http/send! nil "GET" (str "http://" host "/v2/token?scope=" (:scope/run-id scope)))))

(defn- ^{:stratum 0} restarted!
  "Two new gateways with `options`, in place of the two that `running`
   holds, which stop."
  [running options]
  (run! gateway/stop! (remove anomaly/anomaly? @running))
  (reset! running (vec (repeatedly 2 #(gateway/start! options)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} target
  "A target for one check. The other host is a second gateway in front of
   the same registry, which knows none of the first one's credentials."
  [running options login]
  (let [[registry other] (restarted! running options)
        [host other-host] (map (comp :registry/host protocol/probe) [registry other])]
    {:registry registry
     :push! image/push!
     :pull image/pull
     :other-host other-host
     :seed! (partial seed! (:registry/url options) login)
     :await-expiry! await-expiry!
     :disconnect! (partial gateway/stop! registry)
     :issue-as-other! (partial ask-as-other! host)}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} image-registry
  "A gateway in front of the registry at `:registry/url`, which only this
   machine should reach. `:registry/login-file` names the file that holds
   its `user:password`, when it has one. The checks leave their images in
   that registry, so give it one of its own."
  [{:registry/keys [url login-file]} _directory]
  (let [login (login-in login-file)
        options (cond-> {:registry/url (str/replace (str url) #"/+$" "")}
                  login (assoc :registry/authorization (http/authorization login)))]
    {:make-target (partial target (atom []) options login)}))

;------------------------------------------------------------------------------ Rich Comment
(comment (image-registry {:registry/url "http://127.0.0.1:5000"} nil))
