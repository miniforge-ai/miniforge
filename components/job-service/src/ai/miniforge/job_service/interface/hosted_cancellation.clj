;; Title: Miniforge.ai
;; Subtitle: An agentic SDLC / fleet-control platform
;; Author: Christopher Lester (christopher@miniforge.ai)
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
(ns ai.miniforge.job-service.interface.hosted-cancellation
  "Attach the supervised hosted cancellation adapter to trusted deployment options."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.job-service.control :as control]
   [ai.miniforge.job-service.hosted-cancellation-authority :as authority]
   [ai.miniforge.job-service.interface :as service]
   [ai.miniforge.job-service.provider-control-kinds :as provider-kinds]
   [ai.miniforge.job-service.refusal :as refusal]
   [ai.miniforge.job-store.interface :as store])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} cancel-binding? [binding]
  (= :cancel (get-in binding [:control/intent :intent/request :kind])))

(defn- ^{:stratum 0} control-pair? [ports]
  (every? fn? ((juxt :read-control-proof! :apply-provider-control!) ports)))

(defn- ^{:stratum 0} unsupported-recovery []
  (refusal/refusal :unsupported :anomalies.job-service/hosted-control-recovery-unsupported {}))

(defn- ^{:stratum 0} confirm-control! [ports other! acting job request]
  (let [kind (:kind request)]
    (if (and (#{:approval-decision :input} kind) (not (or other! (contains? (provider-kinds/configured ports) kind))))
      (refusal/error :unsupported :anomalies.job-service/hosted-control-recovery-unsupported :unsupported {})
      ((:confirm-control-target! ports) acting job request))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} reconcile! [other! svc scope run-id control-id]
  (anomaly/let-ok [stored (control/supervisor-run svc run-id)]
    (let [entry (get-in stored [:job-store/run :run/controls control-id])]
      (cond
        (not (and entry (= scope (:job-store/scope stored)) (= run-id (get-in stored [:job-store/run :run/id]))))
        (refusal/error :not-found :anomalies.job-service/unknown-control :not-found {})
        (and (= :cancel (:kind entry)) (contains? entry :provider-attempt))
        (service/reconcile-provider-control! svc scope run-id control-id)
        other! (other! svc scope run-id control-id)
        (contains? entry :provider-attempt) (service/reconcile-provider-control! svc scope run-id control-id)
        (= :cancel (:kind entry)) (service/reconcile-prestart-cancel! svc scope run-id control-id)
        (= :acceptance-decision (:kind entry)) (service/reconcile-acceptance! svc scope run-id control-id)
        :else (unsupported-recovery)))))

(defn- ^{:stratum 1} route [ports cancel! other! binding]
  (cond
    (cancel-binding? binding) (cancel! binding)
    (and other! (contains? (provider-kinds/configured ports) (get-in binding [:control/intent :intent/request :kind]))) (other! binding)
    :else (unsupported-recovery)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} attach
  "Return hosted HTTP composition options with cancellation wired, or an anomaly.
   The options contain the same job ledger, service ports and recovery settings
   that will be passed to composition/start!. Supply the actual supervised
   hosted authority and its cancellation/ports factory as :cancellation-ports!,
   along with that adapter's environment, receipt-store and original pin.
   Require the deployment's target confirmation and write fence, which must
   serialize against replacement claims and policy-revision publication across deployment owners. The HTTP
   composition also fences its lifecycle. Existing provider callbacks and
   recovery handlers continue to handle other controls. For a supervised
   deployment with checkpoint continuation, set :successor-fencing? true
   in cancellation-options so the adapter fences the current attached leaf.
   Finish reconciling cancellations from a different adapter or receipt store
   before switching, including any applied controls still awaiting verification."
  [{:keys [ledger service-ports recovery] :as options}
   {:keys [authority cancellation-ports!] :as cancellation-options}]
  (anomaly/let-ok [_ (when-not (and (fn? cancellation-ports!) (fn? (:supervised-placement! authority))
                                    (fn? (:confirm-control-target! service-ports))
                                    (fn? (:write-fence! service-ports))
                                    (or (nil? recovery) (map? recovery))
                                    (or (not (contains? recovery :reconcile-control!)) (fn? (:reconcile-control! recovery)))
                                    (or (not (contains? service-ports :provider-control-kinds))
                                        (and (control-pair? service-ports) (set? (:provider-control-kinds service-ports))
                                             (every? provider-kinds/supported (:provider-control-kinds service-ports))))
                                    (or (control-pair? service-ports)
                                        (not-any? #(contains? service-ports %) [:read-control-proof! :apply-provider-control!])))
                       (authority/unavailable))
                   job-store (store/ledger-backed-store ledger)
                   check-service (assoc (merge {:now #(Instant/now)} service-ports) :store job-store)
                   callbacks (cancellation-ports!
                              (assoc (dissoc cancellation-options :cancellation-ports!)
                                     :supervised-outcome-fencing? true
                                     :with-current-placement!
                                     (partial authority/with-current-placement! check-service (:supervised-placement! authority)
                                              (:successor-fencing? cancellation-options))))
                   _ (when-not (control-pair? callbacks) (authority/unavailable))]
    (assoc options
           :service-ports (assoc service-ports
                                 :confirm-control-target! (partial confirm-control! service-ports (:reconcile-control! recovery))
                                 :provider-control-kinds (conj (provider-kinds/configured service-ports) :cancel)
                                 :read-control-proof! (partial route service-ports (:read-control-proof! callbacks) (:read-control-proof! service-ports))
                                 :apply-provider-control! (partial route service-ports (:apply-provider-control! callbacks) (:apply-provider-control! service-ports)))
           :recovery (assoc recovery :reconcile-control! (partial reconcile! (:reconcile-control! recovery))))))

(comment (attach {} {}))
