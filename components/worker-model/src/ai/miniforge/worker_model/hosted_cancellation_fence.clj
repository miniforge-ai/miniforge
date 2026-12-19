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
(ns ai.miniforge.worker-model.hosted-cancellation-fence
  "Fence successor reservation against the exact current supervised attachment."
  (:require
   [ai.miniforge.agent-environment.interface :as env]
   [ai.miniforge.agent-worker.interface :as worker]
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.ledger-store.interface.protocol :as ledger]
   [ai.miniforge.tenancy.interface :as tenancy]
   [ai.miniforge.worker-model.hosted-cancellation-record :as record]
   [ai.miniforge.worker-model.hosted-placement :as placement]
   [ai.miniforge.worker-model.hosted-placement-index :as index]
   [ai.miniforge.worker-model.hosted-successor :as successor]
   [ai.miniforge.worker-model.hosted-successor-record :as link]
   [ai.miniforge.worker-model.placement-evidence :as evidence]
   [ai.miniforge.worker-model.workload-credential :as credential]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} max-chain-depth 256)

(defn- ^{:stratum 0} valid-root? [{:stop/keys [scope run-id job-attempt control-id intent-hash] :as root}]
  (and (= #{:stop/scope :stop/run-id :stop/job-attempt :stop/control-id :stop/intent-hash} (set (keys root)))
       (vector? scope) (= 2 (count scope))
       (every? #(and (string? %) (uuid? (parse-uuid %))) scope)
       (uuid? run-id) (pos-int? job-attempt) (uuid? control-id)
       (string? intent-hash) (re-matches #"[0-9a-f]{64}" intent-hash)))

(defn- ^{:stratum 0} attached? [{:stop/keys [scope run-id]} expected handoff]
  (let [{:placement/keys [acting request lease binding attempt unresolved]} handoff]
    (and (= (:placement/id expected) (:placement/id handoff))
         (= (:placement/attempt expected) attempt (:worker/attempt binding))
         (m/validate tenancy/ActingContext acting) (m/validate env/Request request)
         (m/validate env/Lease lease) (m/validate worker/Binding binding)
         (= (:placement/id handoff) (:environment/placement-id request))
         (= scope (mapv str [(:acting/tenant-id acting) (:acting/principal-id acting)]))
         (= run-id (:environment/run-id request) (:lease/run-id lease) (:worker/run-id binding))
         (= (:acting/tenant-id acting) (:environment/tenant-id request) (:lease/tenant-id lease) (:worker/tenant-id binding))
         (= (:acting/principal-id acting) (:environment/principal-id request) (:worker/principal-id binding))
         (= (:environment/task-id request) (:lease/task-id lease) (:worker/task-id binding))
         (= (:lease/environment-uid lease) (:worker/environment-uid binding))
         (= (:lease/generation lease) (:worker/lease-generation binding))
         (= (:placement/grant-id handoff) (:worker/grant-id binding))
         (= (:placement/config-digest handoff) (:worker/config-digest binding))
         (not-any? #{:intent :lease} unresolved))))

(defn- ^{:stratum 0} terminal-unattached? [{:stop/keys [scope run-id]} expected
                                            {:placement/keys [acting request attempt lease binding state closing? outcome unresolved] :as handoff}]
  ;; A failed outcome and absent stop marker prove non-admission even when
  ;; a lease publication remains unresolved after acknowledged settlement.
  (and (= :settled state) (true? closing?) (= :failed outcome) (empty? (disj unresolved :lease))
       (nil? lease) (nil? binding) (= (:placement/id expected) (:placement/id handoff) (:environment/placement-id request))
       (= (:placement/attempt expected) attempt) (= run-id (:environment/run-id request))
       (= scope (mapv str [(:acting/tenant-id acting) (:acting/principal-id acting)]))
       (= (:acting/tenant-id acting) (:environment/tenant-id request))
       (= (:acting/principal-id acting) (:environment/principal-id request))))

(defn- ^{:stratum 0} same-attachment? [expected actual]
  (let [fields [:placement/id :placement/acting :placement/request :placement/lease :placement/binding]]
    (= (select-keys expected fields) (select-keys actual fields))))

(defn- ^{:stratum 0} next? [handoff candidate]
  (and (string? (:placement/id candidate)) (= (:placement/id handoff) (:placement/predecessor-id candidate))
       (= (inc (:placement/attempt handoff)) (:placement/attempt candidate))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} leaf! [{:keys [authority-ledger] :as options} root root-id expected mode continuation? successor? root-attachment]
  (let [id (:placement/id expected)]
    (placement/with-placement! options id
      #(anomaly/let-ok [stored (ledger/read-entry authority-ledger [placement/prefix id :intent])
                         intent (if (and (= :read mode) (true? (get-in stored [:ledger/entry :placement/no-acquisition?])))
                                  (select-keys expected [:placement/acting :placement/request :placement/attempt])
                                  (:ledger/entry stored))
                         _ (when-not (= id (get-in intent [:placement/request :environment/placement-id]))
                             (credential/denied))
                         observed (index/read-placement authority-ledger intent)
                         _ (when (and root-attachment (= id root-id)
                                      (not (same-attachment? root-attachment observed)))
                             (credential/denied))
                         linked (ledger/read-entry authority-ledger (link/key-for id))]
         (let [marker (ledger/read-entry authority-ledger (record/key-for id))]
           (cond
             (not= ledger/absent linked) (if (= ledger/absent marker) :follow (credential/denied))
             :else
             (anomaly/let-ok [handoff (if (and (attached? root expected observed) (contains? (:placement/unresolved observed) :outcome))
                                        (record/recover-outcome! authority-ledger root root-id observed)
                                        observed)]
               (cond
                 (contains? (:placement/unresolved handoff) :outcome) (credential/denied)
                 (and (= :read mode) (= ledger/absent marker)
                      (or (terminal-unattached? root expected handoff)
                          (and (attached? root expected handoff)
                               (or (= :completed (:placement/outcome handoff))
                                   (and (not successor?) (= :failed (:placement/outcome handoff)))))))
                 (record/not-dispatched)
                 (and (= :read mode) (= ledger/absent marker) (not= :cancelled (:placement/outcome handoff))) nil
                 (and (attached? root expected handoff)
                      (or (not= ledger/absent marker) (:placement/outcome handoff)
                          (empty? (:placement/unresolved handoff))))
                 (record/claim-outcome! authority-ledger root root-id handoff mode marker continuation?)
                 :else (credential/denied)))))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} resolve! [environment root mode successor? root-attachment]
  (if (and (valid-root? root) (env/model-authority-store environment))
    (anomaly/let-ok [{:keys [root-ledger] :as options} (evidence/open-existing (env/model-authority-store environment))
                     initial (index/lookup! options (:stop/run-id root) (:stop/job-attempt root))]
      (cond
        (and (= :read mode) (:placement/absent? initial)) (record/not-dispatched)
        (and root-attachment (not (same-attachment? root-attachment initial))) (credential/denied)
        :else
        (loop [handoff initial remaining max-chain-depth]
          (if (and (pos? remaining) (string? (:placement/id handoff)))
            (anomaly/let-ok [_ (when (contains? (:placement/unresolved handoff) :outcome)
                                   (placement/reconcile-outcome! options (:placement/id handoff)))
                             continuation (when (and successor? (= :fence mode) (= :settled (:placement/state handoff))
                                                    (= :failed (:placement/outcome handoff)))
                                             (successor/continuation-source! options root-ledger environment (:placement/id handoff)))
                             result (leaf! options root (:placement/id initial) handoff mode (some? continuation) successor? root-attachment)]
              (cond
                (not= :follow result) result
                (not successor?) (credential/denied)
                :else (anomaly/let-ok [next (successor/lookup! options root-ledger environment (:placement/id handoff))]
                        (if (next? handoff next) (recur next (dec remaining)) (credential/denied)))))
            (credential/denied)))))
    (credential/denied)))

(comment (resolve! nil {} :read true nil))
