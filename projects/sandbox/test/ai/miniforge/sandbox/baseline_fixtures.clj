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
(ns ai.miniforge.sandbox.baseline-fixtures
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.sandbox-admission.interface :as admission]
   [ai.miniforge.sandbox-data.interface :as data]
   [ai.miniforge.sandbox-http.orders-installation :as installation]
   [ai.miniforge.sandbox-lifecycle.interface.action-record :as action]
   [ai.miniforge.sandbox-lifecycle.interface.cancellation :as cancel]
   [ai.miniforge.sandbox.orders-application :as app]
   [ai.miniforge.sandbox.service-fixtures :as fx]
   [ai.miniforge.sandbox.controller-checks :as checks]
   [ai.miniforge.sandbox.worker-fixtures :as w]
   [clojure.java.io :as io]
   [clojure.test :refer [is]])
  (:import
   (java.nio.file Files)
   (java.nio.file.attribute FileAttribute)))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} stop! [service id revision]
  (let [actor {:tenant fx/tenant :session (:session fx/context) :principal fx/actor :caller "operator"
               :clock (constantly w/epoch) :read! (fn [op _] (when (= op id) :allow))
               :control! (fn [op _]
                           (when (= op id)
                             {:decision (random-uuid) :policy-revision 1
                              :project (get-in fx/context [:targets :project :id])}))}
        request {:path (str "/v1/operations/" id "/cancel") :key "stop-seeding"
                 :body {"version" "1.0" "arguments" {"operationRevision" revision}}}]
    (is (uuid? (cancel/request! service actor request)))
    (is (= :requested (cancel/state! service id)))))

(defn ^{:stratum 0} action! [{:keys [ports journal fence]} spec verb]
  (let [lease (get-in spec [:binding :lease])
        id (:lease/task-id lease)
        context (-> fx/context (assoc-in [:snapshot :tenant] fx/tenant)
                    (update-in [:snapshot :actions] conj :sandbox/reset :sandbox/clone))
        row {:object {:kind :sandbox/environment :id id :tenant fx/tenant
                      :project (get-in context [:targets :project :id])}
             :lease lease :revision 1 :holder fx/actor :lease-id "current" :session (:session context)}
        current {:id id :lease-id "current" :holder fx/actor :session (:session context)
                 :active {:environment/lease lease :environment/expires-at (.plusSeconds w/epoch 60)}}
        db (w/storage (:directory ports) "actions")
        config (assoc db :actor (assoc context :clock (:clock ports) :confirm! (constantly current))
                      :fence fence :policy-revision 1 :custody (:custody journal)
                      :plan-digest (get-in context [:targets :plan :plan-digest])
                      :approve! (constantly :allow) :read! (constantly :allow))
        args (case verb :clone {"destinationProject" "orders-copy"} :reset {"confirm" true})
        command {:key (str (random-uuid)) :path (str "/v1/environments/" id "/actions/" (name verb))
                 :body {"version" "1.0" "expectedRevision" 1 "leaseId" "current"
                        "leaseGeneration" 1 "arguments" args}}
        op (action/admit! config journal (str id) row command)]
    (is (uuid? op))
    op))

(defn ^{:stratum 0} bounded! [run!]
  (let [original env/exec-on-workload!
        check! (fn [controller acting lease command pod until]
                 (is (<= (alength (.getBytes ^String (:exec/stdin command) "UTF-8")) 509))
                 (original controller acting lease command pod until))]
    (with-redefs [env/exec-on-workload! check!]
      (run!))))

(defn- ^{:stratum 0} run-under-lock! [input plan {:keys [ports target] :as config} id]
  (let [basis (admission/provision-input! ports fx/context id)
        scope {:tenant fx/tenant :environment (get-in basis [:scope :environment/task-id]) :operation id
               :target target :generation 1 :run (get-in basis [:scope :environment/run-id])}
        parent (.getParent (.toPath (io/file (:directory ports))))
        credentials (Files/createTempDirectory parent "credentials-" (make-array FileAttribute 0))
        db (w/storage (:directory ports) "installation")
        installation (assoc db :custody (get-in config [:journal :custody]))
        pin (installation/enroll! installation credentials scope)
        _ (is (map? pin))
        _ (is (nil? (installation/enroll! installation credentials scope)))
        _ (is (= pin (installation/lookup! installation scope)))
        _ (is (nil? (installation/lookup! installation (assoc scope :run (random-uuid)))))
        pod (str (random-uuid))
        state {:data (atom nil) :baseline (atom nil) :permission (atom true) :calls (atom []) :refuse-reply? (atom false) :acknowledge? (atom false)}
        driver (partial app/application! (:verifier pin) state (:data state))
        provider (env/fake-provider {:fake/workload-uid pod :fake/exec-fn driver :fake/clock (:clock ports)})
        runtime (assoc (checks/controller target (str (:directory ports) "/leases") (atom [])) :provider provider)
        live (app/provision! config runtime basis input)
        bound (admission/delivery-binding! ports live)
        allowed? (partial app/authorized? pod state bound)
        service (assoc config :acting (:acting runtime) :controller (app/controller ports runtime)
                       :credentials credentials :installation installation :store (w/storage (:directory ports) (str "reference-" id))
                       :live! (constantly live) :allowed? allowed?)
        spec {:binding bound :pod pod :credential-pin pin :plan plan :timeout-ms 5000}]
    (is (uuid? (:grant-id bound)))
    [service spec state]))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} destination! [config spec]
  (let [id (get-in spec [:binding :ticket :operation])
        basis (admission/provision-input! (:ports config) fx/context id)
        request (assoc (:request basis) :key "clone-destination")
        db (select-keys (:ports config) [:ledger :gate :expected])
        accepted (admission/accept-create! db (assoc fx/context :requested-at w/epoch) request)]
    (is (uuid? (:operation-id accepted)))
    (run-under-lock! (app/installation) (:plan spec) config (:operation-id accepted))))

(defn- ^{:stratum 1} inspect-under-lock! [input plan inspect! {:keys [fence] :as config} id events]
  (.lock fence)
  (try
    (let [[service spec state] (run-under-lock! input plan config id)]
      (inspect! service spec state events))
    (finally (.unlock fence))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} exercise! [inspect!]
  (let [input (app/installation)
        {:keys [plan digest]} (data/local-orders input)]
    (with-redefs [fx/context (assoc-in fx/context [:targets :plan :plan-digest] digest)
                  fx/command (assoc-in fx/command [:mutation :body "arguments" "planDigest"] digest)]
      (w/exercise! (partial inspect-under-lock! input plan inspect!)))))

(comment (app/installation))
