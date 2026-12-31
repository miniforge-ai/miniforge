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
   [ai.miniforge.sandbox-admission.interface :as admission]
   [ai.miniforge.sandbox-http.handoff :as handoff]
   [ai.miniforge.sandbox-http.worker :as worker]
   [ai.miniforge.sandbox-lifecycle.interface.cancellation :as cancel]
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
        (do (is (not= :acquired outcome))
            (is (empty? @launches)))
        (do (is (= :blocked outcome))
            (is (empty? @launches))))
      (is (= (if (#{:before-start :after-start} when-stop) "provisioning" "admitted")
             (:state (snapshot! id))))
      (let [result (handoff/under-fence! fence #(cancel/settle-unstarted! settings id))]
        (is (= (if (= :before-claim when-stop) :cancelled :unavailable) result))
        (when (= :before-claim when-stop)
          (is (= "cancelled" (:state (snapshot! id))))
          (is (= 2 (count (events))))))
      (is (= :blocked (worker/acquire! settings id)))
      (is (= (if (= :after-start when-stop) 1 0) (count @launches))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} serialized-cancellation
  (doseq [boundary [:missing :before-claim :before-start :after-start]]
    (w/exercise! (partial exercise! boundary))))

(comment (serialized-cancellation))
