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
(ns ai.miniforge.sandbox.stopped-allocation-integration-test
  (:require
   [ai.miniforge.sandbox-http.handoff :as handoff]
   [ai.miniforge.sandbox-http.stopped-allocation :as stopped]
   [ai.miniforge.sandbox-http.worker :as worker]
   [ai.miniforge.sandbox-lifecycle.interface.cancellation :as cancel]
   [ai.miniforge.sandbox.service-fixtures :as fx]
   [ai.miniforge.sandbox.worker-checks :as checks]
   [ai.miniforge.sandbox.worker-fixtures :as w]
   [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} stop! [config id revision]
  (let [actor {:tenant fx/tenant :session (:session fx/context) :principal fx/actor :caller "operator"
               :clock (constantly w/epoch) :read! (constantly :allow)
               :control! (constantly {:decision (random-uuid) :policy-revision 1
                                      :project (get-in fx/context [:targets :project :id])})}
        request {:path (str "/v1/operations/" id "/cancel") :key "stop-acquisition"
                 :body {"version" "1.0" "arguments" {"operationRevision" revision}}}]
    (is (uuid? (handoff/under-fence! (:fence config) #(cancel/request! config actor request))))))

(defn- ^{:stratum 0} reject! [{:keys [fence] :as settings} id installation]
  (let [unexpected (fn [_] (is false "inventory requires a confirmed binding"))
        check! #(stopped/reconcile! (assoc % :inventory! unexpected) id :inspect)
        config (assoc settings :inventory! unexpected)]
    (is (nil? (stopped/reconcile! config (random-uuid) :inspect)))
    (let [other (random-uuid)
          changed (assoc-in installation [:object :owner] other)]
      (is (nil? (check! (-> settings
                            (assoc-in [:acting :acting/principal-id] other)
                            (assoc :placement! (constantly changed)))))))
    (is (nil? (handoff/under-fence! fence #(check! settings))))
    (doseq [changed [(assoc settings :target (random-uuid)) (dissoc settings :capacity)
                     (assoc-in settings [:acting :acting/principal-id] (random-uuid))
                     (assoc-in settings [:acting :acting/tenant-id] (random-uuid))
                     (assoc-in settings [:journal :expected] (get-in settings [:ports :expected]))]]
      (is (nil? (check! changed))))
    (doseq [other [(assoc-in installation [:object :operation] (random-uuid))
                   (assoc-in installation [:object :lease :lease/generation] 2)
                   (assoc-in installation [:object :lease :lease/environment-uid] (str (random-uuid) "/" (random-uuid)))]]
      (is (nil? (check! (assoc settings :placement! (constantly other))))))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} exercise! [late? {:keys [target fence] :as config} id events]
  (let [launched (atom [])
        cluster (random-uuid)
        namespace-id (random-uuid)
        workload (random-uuid)
        controller (checks/observe-launch :success launched events target fence)
        observed (atom nil)
        receive! (fn [handle]
                   (when late? (stop! config id 2))
                   (reset! observed (assoc-in ((:observe! controller) handle)
                                              [:lease :lease/environment-uid] (str cluster "/" namespace-id))))
        worker (assoc config :start! (:start! controller) :observe! receive!
                      :current! (constantly fx/context) :resolve! (partial w/plan target))
        _ (is (= (if late? :containment-required :acquired) (worker/acquire! worker id)))
        _ (when-not late? (stop! config id 3))
        lease (:lease @observed)
        object {:operation id :installation target :owner fx/actor :environment (:lease/task-id lease) :lease lease}
        installed {:object object :node "orders-local" :workload workload}
        queries (atom [])
        reply {:node "orders-local" :cluster cluster :namespace namespace-id :workload workload
               :execution :withdrawn :preview :withdrawn :namespace-state :absent
               :inventory {:kubernetes 0 :containers 0 :sandboxes 0 :volumes 0}}
        read! (fn [query]
                (is (.isHeldByCurrentThread fence))
                (swap! queries conj query)
                (assoc reply :query query :observation (random-uuid)))
        settings (assoc config :probe! (constantly nil) :inventory! read!
                        :acting {:acting/principal-id fx/actor :acting/tenant-id fx/tenant}
                        :placement! (fn [op] (when (= id op) installed)))]
    (reject! settings id installed)
    (doseq [change [#(assoc-in % [:inventory :volumes] 1) #(assoc % :preview :unknown)
                    #(assoc % :workload (random-uuid)) #(update % :query dissoc :challenge)]]
      (is (nil? (stopped/reconcile! (assoc settings :inventory! (comp change read!)) id :inspect))))
    (let [lost! (fn [query] (let [report (read! query)] (.unlock fence) report))
          changed (atom false)
          lookup! (fn [_] (if @changed (assoc installed :workload (random-uuid)) installed))
          replace! (fn [query] (reset! changed true) (read! query))]
      (is (nil? (stopped/reconcile! (assoc settings :inventory! lost!) id :inspect)))
      (is (nil? (stopped/reconcile! (assoc settings :placement! lookup! :inventory! replace!) id :inspect))))
    (let [fail! (fn [failure]
                  (let [lost! (fn [_] (.unlock fence) (throw failure))]
                    (stopped/reconcile! (assoc settings :inventory! lost!) id :inspect)))
          error (Error. "inventory")
          interrupted (InterruptedException. "inventory")]
      (is (thrown? Error (fail! error)))
      (is (= ["java.lang.IllegalMonitorStateException"] (mapv #(-> % class .getName) (.getSuppressed error))))
      (let [result (fail! interrupted)
            flagged? (Thread/interrupted)]
        (is (nil? result))
        (is flagged?))
      (is (= ["java.lang.IllegalMonitorStateException"] (mapv #(-> % class .getName) (.getSuppressed interrupted)))))
    (is (= 6 (count @queries)))
    (let [result (stopped/reconcile! settings id :inspect)
          reopened (stopped/reconcile! (into {} settings) id :inspect)]
      (is (uuid? (:observation result)))
      (is (= {:target object :observation (:observation result) :cleanup :confirmed} result))
      (is (= :confirmed (:cleanup reopened)))
      (is (not= (:observation result) (:observation reopened)))
      (is (= 8 (count (set (map :challenge @queries)))))
      (is (= 1 (count @launched)))
      (is (= (if late? 3 4) (count (events)))))
    (let [total (if late? 5 6)
          pending (events)
          blocked (assoc settings :inventory! (comp #(assoc % :preview :unknown) read!))]
      (is (nil? (stopped/reconcile! blocked id :settle)))
      (is (= pending (events)))
      (is (= :cancelled (stopped/reconcile! settings id :settle)))
      (let [after (events)
            proof (get after (- total 2))
            end (peek after)]
        (is (= total (count after)))
        (is (= "sandbox.cleanup" (get proof "type")))
        (is (= "confirmed" (get-in proof ["payload" "status"])))
        (is (= 1 (get proof "leaseGeneration")))
        (is (= (str (:environment object)) (get proof "environmentId") (get end "environmentId")))
        (is (= "cancelled" (get-in end ["payload" "to"])))
        (is (= :cancelled (stopped/reconcile! settings id :settle)))
        (is (= after (events)))
        (is (= 1 (count @launched)))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-observe-removal-after-a-late-acquisition
  (doseq [late? [true false]]
    (w/exercise! (partial exercise! late?))))

(comment (test-observe-removal-after-a-late-acquisition))
