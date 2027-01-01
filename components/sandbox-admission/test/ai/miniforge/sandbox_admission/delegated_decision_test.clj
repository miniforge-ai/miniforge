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
(ns ai.miniforge.sandbox-admission.delegated-decision-test
  (:require
   [ai.miniforge.relation-checker.interface :as relation]
   [ai.miniforge.sandbox-admission.delegation-test :as sample]
   [ai.miniforge.sandbox-admission.fixtures :as fx]
   [ai.miniforge.sandbox-admission.interface :as admission]
   [ai.miniforge.sandbox-admission.interface.delegated :as decision]
   [clojure.test :refer [deftest is]])
  (:import (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} policy [object]
  (relation/activate
   {:revision 1 :limits {:depth 1 :fan-out 8 :work 32}
    :sets {[:example/use 1] (fx/role :sandbox/environment :sandbox/exec)}
    :bindings {[fx/tenant fx/issuer "run"] [{:project fx/project :object object :set [:example/use 1]}]}}))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} prepare [db]
  (let [[{:keys [owner recipient scope order] :as context} root child now] (sample/example)
        id (:environment scope)
        lease {:lease/tenant-id fx/tenant :lease/task-id id :lease/run-id (random-uuid)
               :lease/generation 1 :lease/environment-uid "first"}
        target {:installation (random-uuid) :environment id :session (:session owner) :lease lease}
        scope (assoc scope :lease (decision/target-digest target))
        ctx (assoc context :scope scope)
        root (assoc root :scope scope)
        child (assoc child :scope scope)
        {:keys [pool claim]} (admission/execution-allocation ctx root child now)
        agent (:principal recipient)
        person (random-uuid)
        approval {:decision :approve :issued now :expires (.plusSeconds now 12)
                  :worker (assoc recipient :tenant fx/tenant :controller person)
                  :reviewer (assoc owner :tenant fx/tenant :controller fx/person)
                  :basis (merge (select-keys order [:operation :task :attempt])
                                {:revision 2 :mapping-revision 1 :transaction (:intent claim)})}
        current {:object {:kind :sandbox/environment :tenant fx/tenant :project fx/project :id id :creator [:tenant fx/person]}
                 :root root :child child :target target :policy (:policy scope) :approval approval
                 :operator fx/principal :agent (assoc fx/principal :principal/kind :agent-instance :principal/id agent)
                 :authorized? true :until (.plusSeconds now 10)
                 :snapshot {:tenant fx/tenant :revision 2 :mapping-revision 1 :controllers {fx/actor fx/person agent person}
                            :assignments {[:tenant fx/person] #{[fx/issuer "run"]}
                                          [:agent-instance agent] #{[fx/issuer "run"]}}}}
        ports {:expected-intent (:intent claim) :fence (ReentrantLock.) :clock (constantly now) :reservations db :checker (policy id)
               :current! (fn [asked] (when (= asked ctx) current))
               :confirm-active! (fn [subject] (when (= target subject)
                                                {:environment/lease lease :environment/expires-at (.plusSeconds now 11)}))}]
    [ports ctx current now pool claim]))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} require-the-live-authorized-reservation
  (fx/with-store
    (fn [open]
      (let [[{:keys [fence] :as ports} ctx current now pool claim] (prepare (open))
            check #(decision/confirm! % ctx)
            allowed {:admission/expires-at (:until current)}]
        (is (nil? (check ports)))
        (.lock fence)
        (try
          (is (nil? (check ports)))
          (is (= :reserved (admission/reserve! (open) pool claim)))
          (doseq [bad [(dissoc ports :expected-intent) (assoc ports :expected-intent (:policy (:scope ctx)))
                       (dissoc ports :current!) (assoc ports :checker (policy (random-uuid)))
                       (assoc ports :confirm-active! (constantly nil)) (assoc ports :checker (constantly :indeterminate))
                       (assoc ports :reservations (fx/unconfirmed (open))) (assoc ports :clock (constantly (:until current)))]]
            (is (nil? (check bad))))
          (doseq [[path value] [[[:authorized?] :unknown] [[:until] now] [[:policy] (:lease (:scope ctx))]
                                [[:object :id] (random-uuid)] [[:object :creator] [:tenant (random-uuid)]]
                                [[:root :active?] false] [[:child :active?] false]
                                [[:agent :principal/id] (random-uuid)] [[:operator :principal/id] (random-uuid)]
                                [[:child :holder :session] (random-uuid)] [[:child :order :attempt] 2]
                                [[:target :lease :lease/generation] 2] [[:target :installation] (random-uuid)]
                                [[:snapshot :controllers fx/actor] (get-in current [:approval :worker :controller])]
                                [[:approval :basis :transaction] (:policy (:scope ctx))] [[:approval :expires] now]
                                [[:snapshot :assignments] {}] [[:snapshot :mapping-revision] 2]]]
            (is (nil? (check (assoc ports :current! (constantly (assoc-in current path value))))) (str path)))
          (is (= allowed (check (assoc ports :reservations (open)))))
          (is (= :settled (admission/settle! (open) pool claim)))
          (is (nil? (check ports)))
          (finally (.unlock fence)))))))

(deftest ^{:stratum 2} parent-and-deadline-at-the-lease-read
  (fx/with-store
    (fn [open]
      (let [[{:keys [fence confirm-active!] :as ports} ctx current now pool claim] (prepare (open))
            live (atom current)
            time (atom now)
            check (fn [change!]
                    (decision/confirm! (assoc ports :clock #(deref time) :current! (fn [_] @live)
                                              :confirm-active! (fn [target] (change!) (confirm-active! target))) ctx))]
        (is (= :reserved (admission/reserve! (open) pool claim)))
        (.lock fence)
        (try
          (is (nil? (check #(swap! live assoc-in [:root :active?] false))))
          (is (false? (get-in @live [:root :active?])))
          (reset! live current)
          (is (nil? (check #(reset! time (:until current)))))
          (is (= @time (:until current)))
          (reset! time now)
          (is (= {:admission/expires-at (:until current)} (check (constantly nil))))
          (let [later (.plusSeconds now 14)
                earlier (.plusSeconds now 5)]
            (is (= {:admission/expires-at (:until current)} (check #(swap! live assoc :until later))))
            (is (= {:admission/expires-at earlier} (check #(swap! live assoc :until earlier))))
            (is (nil? (check #(do (reset! time earlier) (swap! live assoc :until later)))))
            (reset! time now)
            (is (nil? (check #(swap! live assoc :until now))))
            (reset! live current)
            (is (nil? (check #(swap! live assoc :until later :authorized? false)))))
          (finally (.unlock fence)))))))

(deftest ^{:stratum 2} use-the-shortest-live-deadline
  (fx/with-store
    (fn [open]
      (let [[{:keys [fence] :as ports} ctx current now pool claim] (prepare (open))
            later (.plusSeconds now 30)
            earlier (.plusSeconds now 4)
            target (:target current)
            live (fn [expires] (constantly {:environment/lease (:lease target) :environment/expires-at expires}))
            check (fn [facts expiry]
                    (decision/confirm! (assoc ports :current! (constantly facts) :confirm-active! (live expiry)) ctx))
            longer (assoc current :until later)]
        (is (= :reserved (admission/reserve! (open) pool claim)))
        (.lock fence)
        (try
          (is (nil? (check current now)))
          (is (= {:admission/expires-at earlier} (check current earlier)))
          (is (= {:admission/expires-at (get-in current [:approval :expires])} (check longer later)))
          (is (= {:admission/expires-at (get-in current [:child :expires])}
                 (check (assoc-in longer [:approval :expires] later) later)))
          (let [samples (atom [now (:until current) now now now now])
                sample! #(or (ffirst (swap-vals! samples next)) now)]
            (is (nil? (decision/confirm! (assoc ports :clock sample!) ctx))))
          (finally (.unlock fence)))))))

(deftest ^{:stratum 2} preserve-fatal-causes-at-both-lookups
  (fx/with-store
    (fn [open]
      (let [[{:keys [fence] :as ports} ctx _ _ pool claim] (prepare (open))
            fatal (AssertionError. "fixture")
            fail! (fn [port failure]
                    (decision/confirm! (assoc ports port (fn [_] (throw failure))) ctx))]
        (is (= :reserved (admission/reserve! (open) pool claim)))
        (.lock fence)
        (try
          (doseq [port [:current! :confirm-active!]
                  wrap [identity (fn [cause] (ex-info "lookup" {} cause))]]
            (is (nil? (fail! port (wrap (java.io.IOException. "unavailable")))))
            (is (identical? fatal (try (fail! port (wrap fatal)) (catch Error error error))))
            (let [result (fail! port (wrap (InterruptedException.)))
                  interrupted (.isInterrupted (Thread/currentThread))]
              (Thread/interrupted)
              (is (nil? result))
              (is interrupted)))
          (is (some? (decision/confirm! ports ctx)))
          (finally
            (Thread/interrupted)
            (.unlock fence)))))))

(comment (require-the-live-authorized-reservation))
