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
(ns ai.miniforge.caller-identity.port
  "Calls into an adapter: inputs are checked before the call and outputs after it. An
   adapter is foreign code, so a throw becomes an anomaly here and none passes the port."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.caller-identity.interface.protocol :as protocol]
   [ai.miniforge.caller-identity.refusal :as refusal]
   [ai.miniforge.caller-identity.schema :as schema]
   [ai.miniforge.tenancy.interface :as tenancy]
   [malli.core :as m]
   [slingshot.slingshot :refer [throw+ try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} AuthenticateArgs [:tuple schema/Material])

(def ^{:stratum 0} AuthorizeArgs [:tuple tenancy/ActingContext schema/Action schema/Resource])

;; `Object` also matches ex-info under try+; an Error is left to propagate.
(defn- ^{:stratum 0} invoke [port f adapter args]
  (try+
    (apply f adapter args)
    (catch Error _ (throw+))
    (catch Object _
      (let [message (ex-message (:throwable &throw-context))]
        (refusal/refusal :fault :anomalies.caller-identity/adapter-failed
                         {:port port :message message})))))

(defn- ^{:stratum 0} authenticated?
  "A valid answer, for the principal the material asserted, placed in that principal's tenant."
  [[material] output]
  (and (m/validate schema/Authenticated output)
       (let [{:identity/keys [tenant principal]} output]
         (and (= (:material/principal-id material) (:principal/id principal))
              (= (:tenant/id tenant) (:principal/tenant-id principal))))))

;; Miniforge refuses a cross-tenant action whatever the adapter answers.
(defn- ^{:stratum 0} decided? [[acting _ resource] output]
  (and (m/validate schema/Decision output)
       (or (not (:decision/allowed? output))
           (= (:acting/tenant-id acting) (:resource/tenant-id resource)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} call [port args-schema output-ok? f adapter args]
  (let [valid? (m/validate args-schema args)
        output (when valid? (invoke port f adapter args))]
    (cond
      (not valid?) (refusal/invalid args-schema args)
      (anomaly/anomaly? output) output
      (output-ok? args output) output
      :else (refusal/refusal :fault :anomalies.caller-identity/invalid-adapter-output {:port port}))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} authenticate [authenticator material]
  (call :authenticate AuthenticateArgs authenticated? protocol/authenticate authenticator [material]))

(defn ^{:stratum 2} authorize [authorizer acting action resource]
  (call :authorize AuthorizeArgs decided? protocol/authorize authorizer [acting action resource]))
