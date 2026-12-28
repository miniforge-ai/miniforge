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
(ns ai.miniforge.control-plane.orchestrator
  "Orchestrator loop for the control plane.

   Coordinates adapters, the agent registry, decision queue,
   and heartbeat watchdog into a unified runtime. Periodically
   runs adapter discovery and status polling."
  (:require
   [ai.miniforge.control-plane.registry :as registry]
   [ai.miniforge.control-plane.decision-queue :as dq]
   [ai.miniforge.control-plane.heartbeat :as heartbeat]
   [ai.miniforge.control-plane-adapter.interface :as adapter]
   [ai.miniforge.event-stream.interface.events :as events]
   [ai.miniforge.event-stream.interface.stream :as stream]
   [ai.miniforge.logging.interface :as log]))

;------------------------------------------------------------------------------ Layer 0

;; Orchestrator state
(def ^{:stratum 0} ^:const default-discovery-interval-ms
  "How often to run adapter discovery."
  30000)

(def ^{:stratum 0} ^:const default-poll-interval-ms
  "How often to poll agent status."
  10000)

(defn- ^{:stratum 0} publish-event!
  [event-stream event]
  (when (and event-stream event)
    (stream/publish! event-stream event)))

(defn ^{:stratum 0} stop!
  "Stop the orchestrator and all background loops.

   Arguments:
   - orchestrator - Running orchestrator."
  [orchestrator]
  (reset! (:running orchestrator) false)
  (doseq [f @(:futures orchestrator)]
    (future-cancel f))
  (when-let [wd (:watchdog orchestrator)]
    (heartbeat/stop-watchdog wd))
  (reset! (:futures orchestrator) [])
  orchestrator)

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} create-orchestrator
  "Create a control plane orchestrator.

   Arguments:
   - opts - Map with:
     - :registry         - Agent registry atom (or creates new)
     - :decision-manager - Decision manager atom (or creates new)
     - :adapters         - Seq of ControlPlaneAdapter instances
     - :logger           - Optional ai.miniforge.logging logger; adapter/agent
                           errors in the discovery and poll loops are emitted at
                           :warn level.  Pass nil to suppress all loop logging.
     - :discovery-interval-ms - Discovery loop interval (default 30000)
     - :poll-interval-ms      - Status poll interval (default 10000)
     - :on-agent-discovered   - Callback (fn [agent-record])
     - :on-agent-unreachable  - Callback (fn [agent-id])
     - :on-decision-created   - Callback (fn [decision])

   Returns: Orchestrator state map (not yet started).

   Example:
     (def orch (create-orchestrator {:adapters [claude-adapter]}))"
  [opts]
  {:logger (:logger opts)
   :registry (or (:registry opts) (registry/create-registry))
   :decision-manager (or (:decision-manager opts) (dq/create-decision-manager))
   :adapters (vec (get opts :adapters []))
   :event-stream (:event-stream opts)
   :workflow-id (or (:workflow-id opts) (random-uuid))
   :discovery-interval-ms (get opts :discovery-interval-ms default-discovery-interval-ms)
   :poll-interval-ms (get opts :poll-interval-ms default-poll-interval-ms)
   :on-agent-discovered (get opts :on-agent-discovered (fn [_]))
   :on-agent-unreachable (get opts :on-agent-unreachable (fn [_]))
   :on-decision-created (get opts :on-decision-created (fn [_]))
   :running (atom false)
   :futures (atom [])})

;; Discovery and polling
(defn- ^{:stratum 1} run-discovery-pass
  "Run one discovery pass across all adapters.
   Registers any newly discovered agents."
  [{:keys [registry adapters on-agent-discovered event-stream workflow-id logger]}]
  (doseq [adapter adapters]
    (try
      (let [discovered (adapter/discover-agents
                        adapter {})]
        (doseq [agent-info discovered]
          (let [ext-id (:agent/external-id agent-info)
                existing (registry/get-agent-by-external-id registry ext-id)]
            (when-not existing
              (let [registered (registry/register-agent! registry agent-info)]
                (on-agent-discovered registered)
                (when (and event-stream workflow-id)
                  (publish-event! event-stream
                                  (events/cp-agent-registered
                                   event-stream
                                   workflow-id
                                   (:agent/id registered)
                                   (:agent/vendor registered)
                                   {:name (:agent/name registered)
                                    :external-id (:agent/external-id registered)
                                    :capabilities (:agent/capabilities registered)
                                    :metadata (:agent/metadata registered)
                                    :tags (:agent/tags registered)
                                    :heartbeat-interval-ms (:agent/heartbeat-interval-ms
                                                            registered)}))))))))
      (catch InterruptedException ie
        ;; Re-interrupt so the outer loop's Thread/sleep sees the flag
        ;; and the future shuts down promptly on future-cancel.
        (.interrupt (Thread/currentThread))
        (throw ie))
      (catch Exception e
        (log/warn logger :loop :orchestrator/discovery-adapter-error
                  {:message (ex-message e)
                   :data {:vendor (adapter/adapter-id adapter)
                          :cause  (ex-data e)}})))))

(defn- ^{:stratum 1} run-poll-pass
  "Run one status poll pass for all non-terminal agents."
  [{:keys [registry adapters event-stream workflow-id logger]}]
  (let [agents (registry/list-agents registry)
        by-vendor (group-by :agent/vendor agents)
        adapter-map (into {} (map (fn [a]
                                    [(adapter/adapter-id a) a])
                                  adapters))]
    (doseq [[vendor agents-for-vendor] by-vendor]
      (when-let [adapter (get adapter-map vendor)]
        (doseq [agent-record agents-for-vendor]
          (when-not (#{:completed :failed :terminated} (:agent/status agent-record))
            (try
              (when-let [status-update (adapter/poll-agent-status
                                        adapter agent-record)]
                (let [{:keys [status task metrics]} status-update
                      old-status (:agent/status agent-record)
                      heartbeat (cond-> {}
                                  status (assoc :status status)
                                  task (assoc :task task)
                                  metrics (assoc :metrics metrics))
                      updated-agent (registry/record-heartbeat! registry
                                                                (:agent/id agent-record)
                                                                heartbeat)
                      new-status (:agent/status updated-agent)]
                  (when (and workflow-id event-stream status)
                    (publish-event! event-stream
                                    (events/cp-agent-heartbeat
                                     event-stream
                                     workflow-id
                                     (:agent/id agent-record)
                                     status
                                     {:task task
                                      :metrics metrics})))
                  (when (and workflow-id
                             event-stream
                             new-status
                             (not= new-status :initializing)
                             (not= old-status new-status))
                    (publish-event! event-stream
                                    (events/cp-agent-state-changed
                                     event-stream
                                     workflow-id
                                     (:agent/id agent-record)
                                     old-status
                                     new-status)))))
              (catch InterruptedException ie
                ;; Re-interrupt so the outer loop's Thread/sleep sees the flag
                ;; and the future shuts down promptly on future-cancel.
                (.interrupt (Thread/currentThread))
                (throw ie))
              (catch Exception e
                (log/warn logger :loop :orchestrator/poll-agent-error
                          {:message (ex-message e)
                           :data {:agent-id (:agent/id agent-record)
                                  :vendor    (:agent/vendor agent-record)
                                  :cause     (ex-data e)}})))))))))

(defn ^{:stratum 1} submit-decision-from-agent!
  "Submit a decision from an agent to the queue.
   Transitions the agent to :blocked.

   Arguments:
   - orchestrator  - Orchestrator map
   - agent-id      - UUID of the agent
   - summary       - Decision summary string
   - opts          - Decision options (see decision-queue/create-decision)

   Returns: The submitted decision."
  [orchestrator agent-id summary & [opts]]
  (let [{:keys [registry decision-manager on-decision-created
                event-stream workflow-id]} orchestrator
        decision (dq/create-decision agent-id summary opts)]
    (dq/submit-decision! decision-manager decision)
    ;; transition-agent! is now atomic and returns an anomaly (not throws)
    ;; when the agent is terminal or the transition is otherwise invalid.
    ;; Intentionally ignore the result: submitting a decision for an already-
    ;; terminal agent is a valid race that does not invalidate the decision.
    (registry/transition-agent! registry agent-id :blocked)
    (on-decision-created decision)
    (when (and event-stream workflow-id)
      (publish-event! event-stream
                      (events/cp-decision-created
                       event-stream
                       workflow-id
                       agent-id
                       (:decision/id decision)
                       summary
                       {:priority (:decision/priority decision)
                        :type (:decision/type decision)
                        :context (:decision/context decision)
                        :options (:decision/options decision)
                        :deadline (:decision/deadline decision)})))
    decision))

(defn ^{:stratum 1} resolve-and-deliver!
  "Resolve a decision and deliver the result back to the agent.

   Arguments:
   - orchestrator - Orchestrator map
   - decision-id  - UUID of the decision
   - resolution   - The human's choice
   - comment      - Optional comment

   Returns: {:resolved decision :delivered? bool}"
  [orchestrator decision-id resolution & [comment]]
  (let [{:keys [registry decision-manager adapters event-stream workflow-id]} orchestrator
        resolved (dq/resolve-decision! decision-manager decision-id resolution comment)]
    (when resolved
      (let [agent-id (:decision/agent-id resolved)
            agent-record (registry/get-agent registry agent-id)
            adapter-map (into {} (map (fn [a]
                                        [(adapter/adapter-id a) a])
                                      adapters))
            adapter (get adapter-map (:agent/vendor agent-record))
            delivery (when adapter
                       (adapter/deliver-decision
                        adapter agent-record resolved))]
        ;; transition-agent! returns an anomaly (not throws) when the
        ;; transition is invalid (e.g. agent deleted between resolve and here).
        ;; Intentionally ignore the result: the decision is resolved regardless.
        (registry/transition-agent! registry agent-id :running)
        (when (and event-stream workflow-id)
          (publish-event! event-stream
                          (events/cp-decision-resolved
                           event-stream
                           workflow-id
                           decision-id
                           resolution
                           comment)))
        {:resolved resolved
         :delivered? (get delivery :delivered? false)}))))

;------------------------------------------------------------------------------ Layer 2

;; Full lifecycle
(defn ^{:stratum 2} start!
  "Start the orchestrator discovery and polling loops.

   Arguments:
   - orchestrator - Orchestrator map from create-orchestrator

   Returns: Updated orchestrator with running futures."
  [orchestrator]
  (let [{:keys [running futures discovery-interval-ms poll-interval-ms
                registry on-agent-unreachable logger]} orchestrator]
    (reset! running true)

    ;; Discovery loop
    (swap! futures conj
           (future
             (while @running
               (try
                 (run-discovery-pass orchestrator)
                 (catch InterruptedException ie
                   ;; Restore the interrupt flag; Thread/sleep below will
                   ;; throw immediately and let the future terminate cleanly.
                   (.interrupt (Thread/currentThread)))
                 (catch Exception e
                   (log/warn logger :loop :orchestrator/discovery-pass-error
                             {:message (ex-message e)
                              :data    {:cause (ex-data e)}})))
               (Thread/sleep discovery-interval-ms))))

    ;; Poll loop
    (swap! futures conj
           (future
             (while @running
               (try
                 (run-poll-pass orchestrator)
                 (catch InterruptedException ie
                   ;; Restore the interrupt flag; Thread/sleep below will
                   ;; throw immediately and let the future terminate cleanly.
                   (.interrupt (Thread/currentThread)))
                 (catch Exception e
                   (log/warn logger :loop :orchestrator/poll-pass-error
                             {:message (ex-message e)
                              :data    {:cause (ex-data e)}})))
               (Thread/sleep poll-interval-ms))))

    ;; Heartbeat watchdog
    (let [wd (heartbeat/start-watchdog registry
                                       {:check-interval-ms poll-interval-ms
                                        :on-unreachable on-agent-unreachable})]
      (swap! futures conj (:future wd))
      (assoc orchestrator :watchdog wd))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; Example usage:
  ;; (def orch (create-orchestrator {:adapters [(claude-code/create-adapter)]}))
  ;; (start! orch)
  ;; ... agents discovered automatically ...
  ;; (submit-decision-from-agent! orch agent-id "Merge PR?")
  ;; (resolve-and-deliver! orch decision-id "yes")
  ;; (stop! orch)
  :end)
