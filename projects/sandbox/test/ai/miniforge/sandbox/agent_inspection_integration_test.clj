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
   [ai.miniforge.sandbox-mcp.session :as session]
   [ai.miniforge.sandbox.inspection-probe :as probe]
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

(deftest ^{:stratum 1} fresh-through-delivery
  (let [[ports scope live facts now] (fixture)
        holder (:recipient scope)
        cmd [:inspect (str (:environment scope))]
        at (atom now)
        {:keys [guard! client!]} (inspection/bind (assoc ports :clock #(deref at)) scope)]
    (is (fn? guard!))
    (when guard!
      (doseq [change! [#(reset! live nil) #(reset! at (:until facts)) #(reset! at (.minusSeconds now 1))
                       #(swap! live update-in [:snapshot :revision] inc)]]
        (reset! at now)
        (reset! live facts)
        (is (false? (guard! holder (fn [current?]
                                     (is (current?))
                                     (is (= :read (:outcome (client! holder cmd))))
                                     (change!)
                                     (current?)))))
        (is (not (.isLocked (:fence ports))))))))

(deftest ^{:stratum 1} expiry-does-not-roll-forward
  (let [[ports scope live facts now] (fixture)
        samples (atom [now now (.minusSeconds now 1) now])
        rolling (assoc ports :clock #(or (ffirst (swap-vals! samples next)) now))
        holder (:recipient scope)
        cmd [:inspect (str (:environment scope))]]
    (is (nil? (invoke! (inspection/bind rolling scope) holder cmd)))
    (doseq [bad [(assoc scope :owner (:principal holder))
                 (assoc scope :session (:session holder))
                 (assoc scope :action :sandbox/exec)
                 (assoc scope :host true)
                 (assoc-in scope [:lease :lease/generation] 0)
                 (assoc-in scope [:lease :lease/environment-uid] "  ")
                 (assoc-in scope [:lease :other] true)]]
      (is (nil? (inspection/bind ports bad))))
    (let [at (atom now)
          read (inspection/bind (assoc ports :clock #(deref at)) scope)]
      (is (true? ((:guard! read) holder
                                 (fn [current?]
                                   (swap! live assoc :until (.plusSeconds now 30))
                                   (is (true? (current?)))
                                   (swap! live assoc :until (.plusSeconds now 3))
                                   (is (true? (current?)))
                                   (reset! live facts)
                                   (reset! at (.plusSeconds now 3))
                                   (is (false? (current?)))
                                   (reset! at now)
                                   (is (false? (current?)))
                                   true)))))))

(deftest ^{:stratum 1} guarded-agent-session
  (let [[ports scope live] (fixture)
        holder (:recipient scope)
        {:keys [client! guard!]} (inspection/bind ports scope)
        handle! (session/open holder client!)
        ask (fn [message]
              (let [out (atom nil)]
                (guard! holder (fn [current?]
                                 (let [reply (when (current?) (handle! message))]
                                   (when (current?) (reset! out reply) true))))
                @out))
        hello {"jsonrpc" "2.0" "id" 1 "method" "initialize" "params" {"protocolVersion" "2025-06-18"
                                                                      "capabilities" {} "clientInfo" {"name" "plain" "version" "1"}}}
        message {"jsonrpc" "2.0" "id" 2 "method" "tools/call"
                 "params" {"name" "sandbox_inspect" "arguments" {"environmentId" (str (:environment scope))}}}]
    (is (some? (:result (ask hello))))
    (is (nil? (ask {"jsonrpc" "2.0" "method" "notifications/initialized"})))
    (let [reply (ask message)]
      (is (= "read" (get-in reply [:result :structuredContent "outcome"])))
      (is (= "Orders" (get-in reply [:result :structuredContent "result" "name"])))
      (is (not (.contains (str reply) "private")))
      (is (not (.contains (str reply) "leaseGeneration"))))
    (reset! live nil)
    (is (nil? (ask message)))))

(deftest ^{:stratum 1} release-on-failure
  (let [[{:keys [fence] :as ports} scope] (fixture)
        holder (:recipient scope)
        cmd [:inspect (str (:environment scope))]
        {:keys [client! guard!] :as read} (inspection/bind ports scope)
        fail! (fn [_] (throw (java.io.IOException. "lookup")))]
    (is (thrown? java.io.IOException (guard! holder fail!)))
    (is (not (.isLocked fence)))
    (.lock fence)
    (try
      (is (= {:outcome :refused} (client! holder cmd)))
      (finally (.unlock fence)))
    (is (thrown? java.io.IOException (invoke! (inspection/bind (assoc ports :current! fail!) scope) holder cmd)))
    (is (not (.isLocked fence)))
    (is (true? (guard! holder (fn [current?]
                                (is (false? (guard! holder fail!)))
                                (is (current?))
                                true))))
    (is (= :read (:outcome (invoke! read holder cmd))))))

(deftest ^{:stratum 1} withhold-changed-authority-through-stdio
  (doseq [path [[:scope :delegation] [:scope :installation] [:scope :session] [:scope :recipient :session]
                [:scope :lease :lease/run-id] [:row :object :tenant] [:row :object :project] [:row :object :id]
                [:row :lease :lease/environment-uid] [:row :lease :lease/generation] [:row :holder] [:row :session]]]
    (let [[ports scope live {:keys [row]}] (fixture)
          replace! #(do (swap! live update-in path (fn [v] (cond (int? v) (inc v) (string? v) "rotated" :else (random-uuid)))) true)]
      (is (true? (probe/check! ports scope (merge (:summary row) (:detail row)) replace!)) (str path)))))

(deftest ^{:stratum 1} recheck-both-relationships-and-expiry-before-writing
  (doseq [withdraw [:operator :agent :expiry :unavailable]]
    (let [[ports scope live {:keys [row until]} now] (fixture)
          clock (atom now)
          change! (fn []
                    (case withdraw
                      :operator (swap! live update-in [:snapshot :assignments] dissoc [:tenant fx/person])
                      :agent (swap! live update-in [:snapshot :assignments] dissoc [:agent-instance (get-in scope [:recipient :principal])])
                      :expiry (reset! clock until)
                      :unavailable (reset! live nil))
                    true)]
      (is (true? (probe/check! (assoc ports :clock #(deref clock)) scope (merge (:summary row) (:detail row)) change!))
          (name withdraw)))))

(deftest ^{:stratum 1} the-probe-requires-a-working-control-and-a-real-withdrawal
  (let [[ports scope live {:keys [row]}] (fixture)
        public (merge (:summary row) (:detail row))
        close! #(do (reset! live nil) true)]
    (is (false? (probe/check! ports scope public (constantly true))))
    (is (false? (probe/check! ports scope (assoc public "name" "different") close!)))
    (is (false? (probe/check! ports scope public #(throw (java.io.IOException. "change failed")))))
    (is (false? (probe/check! (assoc ports :current! (constantly nil)) scope public close!)))))

(deftest ^{:stratum 1} a-broken-reconnect-is-not-evidence-of-denial
  (let [[ports scope live {:keys [row]}] (fixture)
        observed (atom false)
        read! (fn [requested]
                (when @observed (throw (java.io.IOException. "unavailable")))
                (when-not @live (reset! observed true))
                ((:current! ports) requested))
        close! #(do (reset! live nil) true)]
    (is (false? (probe/check! (assoc ports :current! read!) scope (merge (:summary row) (:detail row)) close!)))))

(deftest ^{:stratum 1} a-broken-checker-is-not-evidence-of-withdrawal
  (doseq [kind [:human :agent-instance] failure [:exception :indeterminate nil]]
    (let [[ports scope _ {:keys [row]}] (fixture)
          changed (atom false)
          checker (fn [snapshot principal action object]
                    (if (and @changed (= kind (:principal/kind principal)))
                      (if (= :exception failure) (throw (java.io.IOException. "check failed")) failure)
                      ((:checker ports) snapshot principal action object)))]
      (is (false? (probe/check! (assoc ports :checker checker) scope (merge (:summary row) (:detail row))
                                #(reset! changed true)))
          (str [kind failure])))))
