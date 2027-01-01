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
(ns ai.miniforge.sandbox.agent-inspection-integration-test
  (:require
   [ai.miniforge.relation-checker.interface :as relation]
   [ai.miniforge.sandbox-mcp.inspection :as inspection]
   [ai.miniforge.sandbox.service-fixtures :as fx]
   [clojure.test :refer [deftest is]])
  (:import (java.time Instant)
           (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} fixture []
  (let [id (random-uuid)
        project (random-uuid)
        owner (:session fx/context)
        agent (random-uuid)
        holder {:kind :agent-instance :principal agent :session (random-uuid)}
        person (random-uuid)
        role [:local/view 1]
        now (Instant/parse "2027-01-01T00:00:00Z")
        checker (relation/activate
                 {:revision 1 :limits {:depth 1 :fan-out 8 :work 32}
                  :sets {role {:kind :sandbox/environment :includes #{} :deny #{} :own #{} :allow #{:sandbox/read}}}
                  :bindings {[fx/tenant "example.invalid" "view"] [{:project project :object id :set role}]}})
        snapshot {:tenant fx/tenant :revision 1 :mapping-revision 1 :controllers {fx/actor fx/person agent person}
                  :assignments {[:tenant fx/person] #{["example.invalid" "view"]}
                                [:agent-instance agent] #{["example.invalid" "view"]}}}
        lease {:lease/tenant-id fx/tenant :lease/task-id id :lease/run-id (random-uuid)
               :lease/environment-uid "private" :lease/generation 1}
        row {:object {:id id :kind :sandbox/environment :tenant fx/tenant :project project}
             :revision 1 :holder fx/actor :session owner :lease-id "private" :lease lease
             :summary {"environmentId" (str id) "name" "Orders" "definition" "example/orders"
                       "project" {"id" (str project) "name" "Local"} "owner" {"name" "Operator"}
                       "state" "ready" "access" "active" "cleanup" "pending" "expiresAt" "2027-01-01T01:00:00Z"}
             :detail {"revision" 1 "isolation" {"requested" "shared-kernel" "observed" "shared-kernel"}
                      "services" [{"name" "api" "status" "ready"}] "verification" "verified"
                      "data" {"kind" "empty"} "cost" {"status" "unknown"} "operations" [] "previews" [] "actions" []}}
        scope {:installation (random-uuid) :delegation (random-uuid) :action :sandbox/read :recipient holder
               :tenant fx/tenant :project project :environment id :lease lease :owner fx/actor :session owner}
        facts {:scope scope :snapshot snapshot :operator fx/principal :row row
               :agent (assoc fx/principal :principal/kind :agent-instance :principal/id agent)
               :until (.plusSeconds now 15)}
        live (atom facts)
        fence (ReentrantLock.)
        ports {:checker checker :clock (constantly now) :fence fence
               :current! (fn [asked] (when (and (.isHeldByCurrentThread fence) (= asked scope)) @live))}]
    [ports scope live facts now]))

(defn- ^{:stratum 0} invoke! [{:keys [client! guard!]} holder operation]
  (when (and guard! client!)
    (let [sent (atom nil)]
      (guard! holder (fn [current?]
                       (let [answer (when (current?) (client! holder operation))]
                         (when (current?) (reset! sent answer) true))))
      @sent)))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} read-one-environment
  (let [[ports scope live facts] (fixture)
        holder (:recipient scope)
        cmd [:inspect (str (:environment scope))]
        same-name (assoc holder :session (random-uuid))
        read (inspection/bind ports scope)
        view (merge (:summary (:row facts)) (:detail (:row facts)))]
    (is (= {:outcome :read :value view} (invoke! read holder cmd)))
    (is (nil? (invoke! read same-name cmd)))
    (when-let [client! (:client! read)]
      (is (= {:outcome :refused} (client! holder cmd))))
    (doseq [other [[:inspect (str (random-uuid))] [:catalog] [:status (random-uuid)] [:plan] [:exec] nil]]
      (is (= {:outcome :refused} (invoke! read holder other))))
    (doseq [path [[:scope :delegation] [:scope :installation] [:scope :session] [:row :object :id]
                  [:row :object :project] [:row :holder] [:row :session] [:snapshot :tenant]
                  [:agent :principal/id] [:operator :principal/id]]]
      (reset! live (assoc-in facts path (random-uuid)))
      (is (nil? (invoke! read holder cmd)) (str path)))
    (doseq [bad [nil (assoc-in facts [:row :lease :lease/generation] 2)
                 (assoc-in facts [:row :detail "leaseId"] "private")
                 (assoc-in facts [:agent :principal/kind] :human)
                 (assoc-in facts [:scope :recipient] same-name)
                 (assoc-in facts [:scope :action] :sandbox/exec)
                 (update-in facts [:snapshot :assignments] dissoc [:tenant fx/person])
                 (update-in facts [:snapshot :assignments] dissoc [:agent-instance (:principal holder)])]]
      (reset! live bad)
      (is (nil? (invoke! read holder cmd))))))
