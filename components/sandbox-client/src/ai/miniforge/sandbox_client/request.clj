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
(ns ai.miniforge.sandbox-client.request
  "Construct an origin-form request for the enrolled local client."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.caller-identity.interface :as caller]
   [ai.miniforge.sandbox-lifecycle.interface :as lifecycle])
  (:import
   (java.security MessageDigest)
   (java.time Instant)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} ref? [v]
  (and (string? v) (re-matches #"\A[A-Za-z0-9_-]{1,256}\z" v)))

(defn- ^{:stratum 0} digest [^bytes data]
  (format "%064x" (BigInteger. 1 (.digest (MessageDigest/getInstance "SHA-256") data))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} write-path [[action id :as command]]
  (case (count command)
    3 (case action :plan "/v1/plans" :create "/v1/environments" nil)
    4 (case action
        :cancel (when (uuid? id) (str "/v1/operations/" id "/cancel"))
        (:reset :clone :exec :write-file :preview :revoke-preview :destroy)
        (when (ref? id) (str "/v1/environments/" id "/actions/" (name action)))
        nil)
    nil))

(defn- ^{:stratum 1} signed [owner key stamp target body token snapshot?]
  (let [{:keys [caller principal]} owner
        method (if token "POST" "GET")
        request (cond-> {:request/method method :request/target target :request/body-sha256 (digest body)}
                  token (assoc :request/idempotency-key token :request/content-type "application/json"))
        material {:material/caller-id caller :material/principal-id principal
                  :material/timestamp stamp :material/request request}
        signature (caller/request-signature key material)]
    (when (string? signature)
      {:method method :target target :body body
       :headers (cond-> [["X-Miniforge-Caller" caller] ["X-Miniforge-Principal" (str principal)]
                         ["X-Miniforge-Timestamp" stamp] ["X-Miniforge-Signature" signature]]
                  snapshot? (conj ["Sandbox-Event-Version" "1.0"])
                  token (conj ["Content-Type" "application/json"] ["Idempotency-Key" token]))})))

(defn- ^{:stratum 1} read-path [[action id :as command]]
  (let [size (count command)
        page (fn [path args]
               (case (count args)
                 0 path
                 1 (when (ref? (first args)) (str path "?cursor=" (first args)))
                 nil))]
    (case action
      :capabilities (when (= 1 size) "/v1/capabilities")
      :catalog (when (= 1 size) "/v1/definitions")
      :list (page "/v1/environments" (subvec command 1))
      :inspect (when (and (= 2 size) (ref? id)) (str "/v1/environments/" id))
      :activity (when (ref? id) (page (str "/v1/environments/" id "/events") (subvec command 2)))
      :status (when (and (= 2 size) (uuid? id)) (str "/v1/operations/" id))
      :events (when (uuid? id) (page (str "/v1/operations/" id "/events") (subvec command 2)))
      nil)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} prepare [owner credential now limit command]
  (when (and (map? owner) (not (sorted? owner)) (not (record? owner))
             (= 2 (count owner)) (ref? (:caller owner)) (uuid? (:principal owner))
             (instance? Instant now) (<= 0 (.getEpochSecond ^Instant now) 999999999999)
             (string? credential) (re-matches #"\A[0-9a-f]{64}\z" credential)
             (pos-int? limit) (vector? command) (<= 1 (count command) 4))
    (let [stamp (str (.getEpochSecond ^Instant now))]
      (if-let [path (read-path command)]
        (signed owner credential stamp path (byte-array 0) nil (#{:inspect :activity :status :events} (first command)))
        (when-let [path (write-path command)]
          (let [body (peek command)
                token (peek (pop command))]
            (when (and (bytes? body) (<= (alength ^bytes body) limit))
              (let [copy (aclone ^bytes body)]
                (when-not (anomaly/anomaly? (lifecycle/decode-mutation path [token] limit copy))
                  (signed owner credential stamp path copy token false))))))))))
