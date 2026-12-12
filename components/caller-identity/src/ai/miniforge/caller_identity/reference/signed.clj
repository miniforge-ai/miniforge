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
(ns ai.miniforge.caller-identity.reference.signed
  "The signed-request reference adapter: the reference adapter behind a check that the
   caller signed the request the server received, with the key the directory holds for
   it, at a time within the configured skew. No answer or refusal holds a key or a
   signature. For local use and tests; not the production identity model."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.caller-identity.interface.protocol :as protocol]
   [ai.miniforge.caller-identity.reference.adapter :as adapter]
   [ai.miniforge.caller-identity.reference.request :as request]
   [ai.miniforge.caller-identity.reference.signing-config :as signing-config]
   [ai.miniforge.caller-identity.refusal :as refusal]
   [ai.miniforge.caller-identity.schema :as schema]
   [clojure.java.io :as io]
   [malli.core :as m])
  (:import
   [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Material
  "CLOSED. The caller id and principal the caller asserts, the Unix time in seconds and
   the signature it sent, and the request the server received."
  [:map {:closed true}
   [:material/caller-id [:and schema/NonBlank request/Line]]
   [:material/principal-id :uuid]
   [:material/timestamp [:re #"\A[0-9]{1,12}\z"]]
   [:material/signature [:re #"\A[0-9a-f]{64}\z"]]
   [:material/request request/Request]])

(def ^{:stratum 0} stand-in-key
  "The key a caller the directory does not hold is checked against, so an unknown caller
   costs the same HMAC as a known one. No signature verifies under it by chance."
  (apply str (repeat 64 "0")))

(defn- ^{:stratum 0} system-now [] (Instant/now))

(defn- ^{:stratum 0} refused [subtype]
  (refusal/refusal :unauthorized subtype {}))

(defn- ^{:stratum 0} skewed? [^Instant now max-skew-seconds timestamp]
  (> (abs (- (.getEpochSecond now) (parse-long timestamp))) max-skew-seconds))

(defn- ^{:stratum 0} keyless
  [{:directory/keys [callers signing-keys]}]
  (when-let [missing (seq (remove (partial contains? signing-keys) (sort (keys callers))))]
    (refusal/refusal :invalid-input :anomalies.caller-identity/invalid-directory
                     {:problems {:caller/no-signing-key (vec missing)}})))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} verified
  "Nil when `material` is signed with its caller's key at a time within the skew; else
   the refusal. An unknown caller gets the bad-signature refusal, after the same HMAC, so
   a client cannot tell whether a caller id exists."
  [signing-keys {:keys [now max-skew-seconds]} {:material/keys [caller-id timestamp] :as material}]
  (let [known? (contains? signing-keys caller-id)
        signed? (request/signed? (get signing-keys caller-id stand-in-key) material)]
    (cond
      (not (and known? signed?)) (refused :anomalies.caller-identity/bad-signature)
      (skewed? (now) max-skew-seconds timestamp) (refused :anomalies.caller-identity/stale-request)
      :else nil)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} signed-adapter
  [directory {:keys [now] :or {now system-now}}]
  (anomaly/let-ok [settled (signing-config/settings (io/resource signing-config/config-resource))
                   inner (adapter/reference-adapter directory)
                   _ (keyless directory)]
    (let [signing-keys (:directory/signing-keys directory)
          clock (assoc settled :now now)]
      (reify
        protocol/Authenticator
        (authenticate [_ material]
          (if (m/validate Material material)
            (or (verified signing-keys clock material)
                (protocol/authenticate inner (select-keys material [:material/caller-id :material/principal-id])))
            ;; No explanation: Malli names an unexpected key, which could be the signature.
            (refusal/refusal :invalid-input :anomalies.caller-identity/invalid-input {})))

        protocol/Authorizer
        (authorize [_ acting action resource] (protocol/authorize inner acting action resource))))))

(comment
  (signed-adapter {:directory/tenants {} :directory/members {} :directory/callers {}} {}))
