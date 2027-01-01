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
(ns ai.miniforge.sandbox-http.orders-driver
  "API surface class 1. Bind one internal driver to the current allocation under the service fence."
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [ai.miniforge.sandbox-http.orders :as orders]
   [ai.miniforge.sandbox-http.orders-access :as access]
   [ai.miniforge.sandbox-http.orders-credential :as credential]
   [ai.miniforge.sandbox-http.orders-installation :as installation]
   [ai.miniforge.sandbox-http.orders-shape :as shape]
   [ai.miniforge.sandbox-http.response :as response]
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} valid? [{:keys [binding pod credential-pin timeout-ms] :as spec}]
  (and (response/plain? spec) (response/plain? binding) (response/plain? (:ticket binding))
       (uuid? (:grant-id binding)) (response/plain? (:lease binding))
       (string? pod) (some? (parse-uuid pod)) (= pod (str (parse-uuid pod)))
       (response/plain? credential-pin) (shape/digest? (:verifier credential-pin)) (pos-int? timeout-ms) (<= timeout-ms 15000)))

(defn- ^{:stratum 0} withheld [throwable]
  (let [fatal (cleanup/fatal-cause throwable)]
    (cond
      (instance? Error fatal) (throw fatal)
      (instance? InterruptedException fatal) (.interrupt (Thread/currentThread)))))

(defn- ^{:stratum 0} execute! [{:keys [acting controller] :as service}
                               {:keys [binding] :as spec} action command]
  (when-let [live (access/current! service spec action)]
    (env/exec-on-workload! controller acting (:lease binding) command (:pod spec)
                           (if (contains? service :peer-fence) (get-in service [:authority :deadline]) (:expires-at live)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} exchange! [{:keys [binding timeout-ms] :as spec} service action perform! proof]
  (let [ticket (:ticket binding)
        cfg (merge (select-keys ticket [:tenant :environment])
                   {:proof proof :timeout-ms timeout-ms :exec! (partial execute! service spec action)})
        owner (Thread/currentThread)
        pending (atom true)
        call! (fn [args]
                (when (and (identical? owner (Thread/currentThread)) (compare-and-set! pending true false))
                  (orders/request! cfg action args)))
        result (try (perform! call!) (finally (reset! pending false)))]
    (when (access/current! service spec action) result)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} invoke! [{:keys [credentials] :as service} {:keys [binding credential-pin] :as spec} action perform!]
  (try+
    (when (and (response/plain? service) (valid? spec) (access/current! service spec action))
      (let [scope (select-keys (:ticket binding) [:tenant :target :operation :run :environment :generation])]
        (when (= credential-pin (installation/lookup! (:installation service) scope))
          (credential/invoke! credentials scope credential-pin (partial exchange! spec service action perform!)))))
    (catch Object _ (withheld (:throwable &throw-context)))))

(comment (valid? {}))
