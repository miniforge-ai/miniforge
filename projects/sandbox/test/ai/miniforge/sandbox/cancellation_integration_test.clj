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
(ns ai.miniforge.sandbox.cancellation-integration-test
  (:require
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-admission.interface :as admission]
   [ai.miniforge.sandbox-http.handoff :as handoff]
   [ai.miniforge.sandbox-http.worker :as worker]
   [ai.miniforge.sandbox-http.worker-callbacks :as callbacks]
   [ai.miniforge.sandbox-lifecycle.interface.cancellation :as cancel]
   [ai.miniforge.sandbox-lifecycle.interface.operation :as operation]
   [ai.miniforge.sandbox.service-fixtures :as fx]
   [ai.miniforge.sandbox.worker-checks :as checks]
   [ai.miniforge.sandbox.worker-fixtures :as w]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} stop! [{:keys [fence] :as config} id revision]
  (let [request {:path (str "/v1/operations/" id "/cancel") :key "halt"
                 :body {"version" "1.0" "arguments" {"operationRevision" revision}}}
        actor {:tenant fx/tenant :principal fx/actor :caller "operator" :session (:session fx/context)
               :clock (constantly w/epoch) :read! (fn [op _] (when (= id op) :allow))
               :control! (fn [op _]
                           (when (= id op)
                             {:decision (random-uuid) :policy-revision 1
                              :project (get-in fx/context [:targets :project :id])}))}]
    (handoff/under-fence! fence #(cancel/request! config actor request))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} exercise! [when-stop {:keys [target fence snapshot!] :as config} id events]
  (let [launches (atom [])
        calls (atom 0)
        provider (checks/observe-launch :success launches events target fence)
        cancel! (fn [revision] (is (uuid? (stop! config id revision))))
        current! (fn [_]
                   (when (and (= :before-start when-stop) (= 3 (swap! calls inc))) (cancel! 2))
                   fx/context)
        observe! (fn [handle]
                   (when (= :after-start when-stop) (cancel! 2))
                   ((:observe! provider) handle))
        worker (assoc config :start! (:start! provider) :observe! observe!
                      :current! current! :resolve! (partial w/plan target))
        settings (if (= :missing when-stop) (dissoc worker :capacity) worker)]
    (when (= :before-claim when-stop) (cancel! 1))
    (let [outcome (worker/acquire! settings id)]
      (case when-stop
        :after-start
        (do (is (= :containment-required outcome))
            (is (= :containment-required (worker/recover! (assoc settings :probe! (constantly nil)) id)))
            (let [locator {:tenant fx/tenant :operation-id id :target target}
                  evidence (admission/recover-acquisition! (:ports config) locator (:evidence provider))]
              (is (= :acquired (:outcome evidence)))
              (is (= id (:operation-id evidence)))
              (is (uuid? (get-in evidence [:observation :lease :lease/task-id]))))
            (is (= 1 (count @launches))))
        :before-start
        (do (is (= :cancelled outcome))
            (is (empty? @launches)))
        (do (is (= :blocked outcome))
            (is (empty? @launches))))
      (is (= (case when-stop :before-start "cancelled" :after-start "provisioning" "admitted")
             (:state (snapshot! id))))
      (let [result (handoff/under-fence! fence #(cancel/settle-unstarted! settings id))]
        (is (= (if (= :before-claim when-stop) :cancelled :unavailable) result))
        (when (= :before-claim when-stop)
          (is (= "cancelled" (:state (snapshot! id))))
          (is (= 2 (count (events))))))
      (is (= :blocked (worker/acquire! settings id)))
      (is (= (if (= :after-start when-stop) 1 0) (count @launches))))))

(defn- ^{:stratum 1} cancelled-refusal! [restart? {:keys [target snapshot!] :as config} id events]
  (let [attempts (atom 0)
        cancel-id (atom nil)
        settings (assoc config :current! (constantly fx/context) :resolve! (partial w/plan target)
                        :start! (fn [_ _] (swap! attempts inc) nil)
                        :observe! (fn [_] (throw (AssertionError. "no handle"))))
        recover (assoc config :probe! (fn [& _] (throw (AssertionError. "no lease"))))
        original callbacks/recover-owned!
        stopped (fn [& args]
                  (reset! cancel-id (stop! config id 2))
                  (when-not restart? (apply original args)))]
    (with-redefs [callbacks/recover-owned! stopped]
      (is (= (if restart? :unconfirmed :cancelled) (worker/acquire! settings id))))
    (is (uuid? @cancel-id))
    (when restart?
      (is (= "provisioning" (:state (snapshot! id))))
      (is (= :unconfirmed (worker/recover! (assoc-in recover [:journal :expected] (get-in config [:ports :expected])) id)))
      (let [sign signing/sign
            cut (fn [custody body]
                  (if (= "succeeded" (get-in body [2 :projection :state]))
                    (throw (java.io.IOException. "cancel result unavailable"))
                    (sign custody body)))]
        (with-redefs [signing/sign cut]
          (is (= :unconfirmed (worker/recover! recover id))))
        (is (= "cancelled" (:state (snapshot! id))))))
    (is (= :cancelled (worker/recover! (assoc-in recover [:ports :clock] (constantly (.plusSeconds w/epoch 2))) id)))
    (let [scope {:stream {"version" "1.0" "tenantId" (str fx/tenant) "operationId" (str @cancel-id)}
                 :principal fx/actor :caller "operator" :authorization fx/digest}
          read! #(operation/read! (:journal config) scope :snapshot (constantly true))]
      (is (= "succeeded" (:state (handoff/under-fence! (:fence config) read!)))))
    (let [history (events)]
      (is (= 4 (count history)))
      (is (= "cancelled" (:state (snapshot! id))))
      (is (= "cancelled" (get-in (last history) ["payload" "to"])))
      (is (not-any? #(or (get % "environmentId") (= "sandbox.cleanup" (get % "type"))) history))
      (is (= :cancelled (worker/recover! recover id)))
      (is (= :blocked (worker/acquire! settings id)))
      (is (= history (events)))
      (is (= 1 @attempts)))))

(deftest ^{:stratum 1} cancel-a-confirmed-prelaunch-crash
  (w/exercise!
   (fn [{:keys [target snapshot!] :as config} id events]
     (let [forbidden (fn [& _] (throw (AssertionError. "no launch")))
           settings (assoc config :current! (constantly fx/context) :resolve! (partial w/plan target)
                           :start! forbidden :observe! forbidden :probe! forbidden)]
       (is (= :unconfirmed (checks/crash! false #(worker/acquire! settings id))))
       (is (= 2 (count (events))))
       (is (uuid? (stop! config id 1)))
       (is (= :cancelled (worker/recover! settings id)))
       (is (= "cancelled" (:state (snapshot! id))))
       (is (= :cancelled (worker/recover! settings id)))
       (is (= 3 (count (events))))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} serialized-cancellation
  (doseq [boundary [:missing :before-claim :before-start :after-start]]
    (w/exercise! (partial exercise! boundary))))

(deftest ^{:stratum 2} cancel-after-confirmed-refusal
  (doseq [restart? [false true]] (w/exercise! (partial cancelled-refusal! restart?))))

(comment (serialized-cancellation))
