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
(ns ai.miniforge.sandbox.orders-application
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.ledger-store.interface :as ledger]
   [ai.miniforge.sandbox-data.interface.dispatch :as dispatch]
   [ai.miniforge.sandbox-http.acquisition :as acquisition]
   [ai.miniforge.sandbox-http.worker :as worker]
   [ai.miniforge.sandbox.service-fixtures :as fx]
   [ai.miniforge.sandbox.worker-fixtures :as w]
   [cheshire.core :as json]
   [clojure.java.io :as io]
   [clojure.string :as str]
   [clojure.test :refer [is]])
  (:import
   (java.security MessageDigest)
   (java.util HexFormat)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} installation []
  {:limits {:bytes 4096 :depth 12 :lifetime-seconds 3600}
   :text (slurp (io/resource "config/sandbox-definition/orders.edn"))
   :image (str "localhost:5000/sbx/orders@sha256:" (apply str (repeat 64 "a")))
   :target {:capabilities {:capabilities/provider :provider/kubernetes
                           :capabilities/isolation #{:isolation/shared-kernel}
                           :capabilities/max-limits {:limits/cpu-millicores 2000 :limits/memory-mib 2048
                                                     :limits/ephemeral-storage-mib 4096}}
            :policy-revision 1 :verified-isolation #{:isolation/shared-kernel}
            :egress :none :service-graph? true :preview? false :access :private}})

(defn ^{:stratum 0} controller [{:keys [clock directory]} {:keys [expected leases] :as runtime}]
  (let [config (assoc (select-keys runtime [:provider :emit! :persist!]) :clock clock :ledger (ledger/file-ledger leases))]
    (env/pin-lease-controller (env/create-stored-controller directory config) expected)))

(defn ^{:stratum 0} provision! [{:keys [target fence] :as config} runtime basis input]
  (let [approval {:admission basis :principal fx/actor :target target :policy :allow :policy-revision 1
                  :policy-hash (apply str (repeat 64 "b")) :admitted-at w/epoch :expires-at (.plusSeconds w/epoch (get config :duration 120))}
        resolve! #(dispatch/resolve-orders % approval input w/epoch)
        settings (acquisition/attach (assoc config :current! (constantly fx/context) :resolve! resolve!) runtime)
        id (:operation-id basis)]
    (.unlock fence)
    (try
      (is (= :acquired (worker/acquire! settings id)))
      (finally (.lock fence)))
    (assoc (resolve! basis) :request (:request basis) :operation-id id :context fx/context)))

(defn- ^{:stratum 0} reply [answer]
  (let [body (json/generate-string answer)
        head "HTTP/1.0 200 OK\r\nServer: test\r\nDate: today\r\nContent-Type: application/json\r\nContent-Length: "
        output (str head (count body) "\r\n\r\n" body)]
    {:exec/exit 0 :exec/stderr "" :exec/stdout output}))

(defn ^{:stratum 0} authorized? [pod state bound action actual uid]
  (and (= pod uid) @(:permission state) (#{:read :seed :reset} action) (= bound actual)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} seed! [{:keys [calls acknowledge? baseline]} data request]
  (let [order (first (:orders request))
        item {:order (:id order) :customer "Example" :due (:due order)}]
    (swap! calls conj :seed)
    (reset! baseline [item])
    (reset! data (assoc (select-keys request [:tenant :environment]) :revision 1 :orders [item]))
    (reply (if @acknowledge? {:revision 1} {}))))

(defn- ^{:stratum 1} observe! [calls data challenge]
  (swap! calls conj :read)
  (reply (assoc @data :challenge challenge)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} application! [pin {:keys [calls permission refuse-reply?] :as state} data {:exec/keys [stdin]}]
  (let [[head body] (str/split stdin #"\r\n\r\n" 2)
        {:keys [proof challenge] :as request} (json/parse-string body true)
        digest (.digest (MessageDigest/getInstance "SHA-256") (.getBytes ^String proof "US-ASCII"))]
    (is (= pin (.formatHex (HexFormat/of) digest)))
    (when @refuse-reply? (reset! permission false))
    (case (first (str/split-lines head))
      "POST /seed HTTP/1.0" (seed! state data request)
      "POST /reset HTTP/1.0" (do
                               (swap! calls conj :reset)
                               (when (= (:revision @data) (:revision request))
                                 (swap! data #(-> % (update :revision inc) (assoc :orders @(:baseline state)))))
                               (reply (if @(:acknowledge? state) {:revision (:revision @data)} {})))
      "POST /read HTTP/1.0" (observe! calls data challenge))))

(comment (installation))
