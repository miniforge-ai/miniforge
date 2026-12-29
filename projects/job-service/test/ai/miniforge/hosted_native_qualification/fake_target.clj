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
(ns ai.miniforge.hosted-native-qualification.fake-target
  "Synthetic target for the service qualification scenario; never live evidence."
  (:require
   [ai.miniforge.caller-identity.interface :as caller]
   [ai.miniforge.caller-identity.interface.protocol :as identity]
   [ai.miniforge.job-runner.interface :as runner]
   [ai.miniforge.job-service.http-fixture :as fixture]
   [ai.miniforge.job-store.interface :as store]
   [slingshot.slingshot :refer [throw+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} hash-a (apply str (repeat 64 "a")))

(def ^{:stratum 0} hash-b (apply str (repeat 64 "b")))

(def ^{:stratum 0} fixture-timeout-ms
  "Generous deadline for the local in-process job to avoid CI scheduling flakes."
  5000)

(defn- ^{:stratum 0} material [_]
  (let [members (:directory/members caller/conformance-scenario)
        principal (some (fn [[id member]]
                          (when (= "alice" (get-in member [:member/principal :principal/display-name])) id)) members)]
    {:material/caller-id "app-a" :material/principal-id principal}))

(def ^{:stratum 0} authorizer
  (reify identity/Authorizer
    (authorize [_ _ _ _] {:decision/allowed? true :decision/reason :granted/any :decision/policy-revision "r1"})))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} config {:mode :synthetic :configuration-sha256 hash-a :profile-sha256 hash-a
                           :factory-sha256 hash-b :timeout-ms fixture-timeout-ms})

(defn- ^{:stratum 1} evidence-reader [expected query]
  (assoc query :evidence/body
         (case (:evidence/operation query)
           :artifacts {:artifacts [{:artifact-id (random-uuid) :sha256 expected :size-bytes 1 :media-type "text/plain"}]}
           :receipts {:receipts (mapv (fn [sha] {:receipt-id (random-uuid) :kind "synthetic"
                                                 :recorded-at fixture/fixture-time :sha256 sha}) [hash-a hash-b])})))

(defn- ^{:stratum 1} proof [run-id]
  {:run-id run-id :lease-sha256 hash-a :session-sha256 hash-a :process-sha256 hash-a
   :guest-sha256 hash-a :tool-sha256 hash-a :usage-sha256 hash-b
   :governed-requests 1 :codex-version "0.177.3" :agents-api-absent? true})

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} factory [calls faults {:keys [expected-sha256] :as _f}]
  (let [unblock (promise)
        instance (runner/in-process-runner
                  {:load-workflow identity :run-workflow! (fn [_ id inputs]
                                                            (swap! calls conj [id inputs])
                                                            (when (:timeout faults) @unblock)
                                                            :completed)})]
    {:ports {:authenticator (caller/reference-adapter caller/conformance-scenario) :authorizer authorizer
             :store (store/memory-store) :store-write-ready? (constantly true) :ownership-ready? (constantly true)
             :workflows [{:id "native-qualification" :version "1.0.0" :input-schema {}}]
             :runner instance :evidence-reader (partial evidence-reader expected-sha256)}
     :material! (if (:authentication faults) (constantly nil) material)
     :fixture-sha256! (constantly (if (:fixture faults) hash-b expected-sha256))
     :observe! (fn [id] (cond (:secret faults) (throw+ {:private "private bearer payload"})
                              (:binding faults) (proof (random-uuid))
                              :else (proof id)))
     :release! (fn [binding]
                 (swap! calls conj :released)
                 (deliver unblock true)
                 (let [stopped (runner/shutdown! instance)]
                   (assoc binding :receipt-sha256 hash-a
                          :released? (empty? (:job-runner/unfinished stopped))
                          :credentials-withdrawn? (not (:cleanup faults)))))}))
