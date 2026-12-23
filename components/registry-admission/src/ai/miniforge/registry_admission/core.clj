;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-admission.core
  "Whether a request may reach the registry, and how it is refused."
  (:require
   [ai.miniforge.registry-admission.credentials :as credentials]
   [ai.miniforge.registry-admission.messages :as msg]
   [ai.miniforge.registry-admission.request :as request]
   [cheshire.core :as json]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} version-path
  "Where a client asks whether its credential is taken before it uses it."
  "/v2/")

(def ^{:private true :stratum 0} refusals
  "The status, the error code (OCI distribution specification) and the
   headers of each refusal. The challenge tells a client to send its username
   and password."
  {:refusal/unauthorized {:status 401 :code "UNAUTHORIZED" :headers {"WWW-Authenticate" "Basic realm=\"miniforge\""}}
   :refusal/denied {:status 403 :code "DENIED"}
   :refusal/unsupported {:status 405 :code "UNSUPPORTED"}
   :refusal/unreachable {:status 502 :code "UNKNOWN"}})

(def ^{:private true :stratum 0} greeting
  "What a client that checks a credential that works is told."
  {:answer/status 200 :answer/body "{}"})

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} refusal
  "The answer that refuses a request for `reason`."
  [reason]
  (let [{:keys [status code headers]} (get refusals reason)]
    {:answer/status status
     :answer/headers headers
     :answer/body (json/generate-string {:errors [{:code code :message (msg/t reason)}]})}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} admit
  "What becomes of a request: `{:admission/target target}` to forward it
   there, or `{:admission/answer answer}` to answer it here. The credential
   is judged first, so nobody without one learns anything else."
  [issued {:request/keys [method path query authorization]} now]
  (let [held (credentials/holder issued authorization now)
        {:request/keys [repositories target]} (request/parse method path query)]
    (cond
      (nil? held) {:admission/answer (refusal :refusal/unauthorized)}
      (= version-path path) {:admission/answer greeting}
      (nil? target) {:admission/answer (refusal :refusal/unsupported)}
      (credentials/permits? held repositories) {:admission/target target}
      :else {:admission/answer (refusal :refusal/denied)})))
