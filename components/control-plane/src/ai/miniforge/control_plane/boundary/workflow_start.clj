;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.boundary.workflow-start
  "One fresh admission, one current owner and one durable start before handoff."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.boundary.initial-attempt :as initial]
            [ai.miniforge.control-plane.full-stop-failure :as failure]
            [ai.miniforge.control-plane.messages :as messages]
            [ai.miniforge.event-stream.interface :as events]
            [ai.miniforge.event-stream.interface.attested :as journal]
            [ai.miniforge.execution-grant.interface :as grant]
            [ai.miniforge.runtime-signing.interface :as signing]
            [ai.miniforge.workflow-identity.interface :as identity]
            [slingshot.slingshot :refer [try+]])
  (:import [java.util Arrays Date]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} refused []
  (anomaly/anomaly :unauthorized (messages/t :initial-attempt/refused) {}))

(defn- ^{:stratum 0} uncertain []
  (anomaly/anomaly :unavailable (messages/t :workflow-start/uncertain) {}))

(defn- ^{:stratum 0} admission [controller signed id]
  (let [{:keys [identity snapshots]} (identity/load-admission controller id)]
    (when (and signed (= signed identity))
      {:subject (assoc (select-keys controller [:tenant/id :authority/root-id])
                       :workflow/id id :workflow/identity-digest (:identity/digest signed))
       :envelope signed :snapshots snapshots})))

(defn- ^{:stratum 0} matched? [snapshots payload]
  (every? (fn [key]
            (let [value (key payload)]
              (and (map? value)
                   (Arrays/equals ^bytes (key snapshots) ^bytes (signing/canonical-bytes value)))))
          [:workflow/spec :workflow/intent]))

(defn- ^{:stratum 0} start-draft [id inputs clock]
  (let [payload (select-keys inputs [:workflow/spec :workflow/intent])
        event (assoc payload :event/id (random-uuid) :event/type :workflow/started
                     :event/version "1.0.0" :event/timestamp (Date/from (clock))
                     :workflow/id id :scope/type :workflow :message (messages/t :workflow-start/started))]
    ;; The publication identity includes both spec and intent. Neither may be silently redacted.
    (when (and (map? (:workflow/spec inputs)) (map? (:workflow/intent inputs))
               (vector? (events/prepare-current-publication event))
               ;; The event adds one level beyond each individually encodable snapshot.
               (bytes? (signing/canonical-bytes event)))
      event)))

(defn- ^{:stratum 0} publish! [{:keys [controller directory]} owner event]
  (let [id (:workflow/id owner)]
    (anomaly/let-ok [store (journal/open! (directory id) controller id 0 (constantly nil))]
      (let [closed (volatile! nil)
            receipt (try+
                      (journal/append! store controller owner event)
                      (finally (vreset! closed (journal/close! store))))]
        (if (anomaly/any-anomaly? @closed) @closed receipt)))))

(defn- ^{:stratum 0} ready? [{:keys [controller pin] :as host}]
  (and (some? (:root pin))
       (= (select-keys pin [:tenant/id :authority/root-id])
          (select-keys controller [:tenant/id :authority/root-id]))
       (fn? (:resolve-inputs controller))
       (every? #(fn? (% host)) [:clock :authorize-start? :consume-start! :directory
                                 :stop-flag :retain-start! :prepare-launch!])))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} prepare! [{:keys [controller retain-start! prepare-launch! authorize-start?] :as host}
                              signed payload owner]
  (let [{:keys [snapshots subject]} (admission controller signed (:workflow/id owner))
        claims (:identity/claims signed)]
    (if (and subject (= (:identity/digest signed) (:workflow/identity-digest owner))
             (matched? snapshots payload) (true? (authorize-start? subject claims)))
      (anomaly/let-ok [receipt (publish! host owner payload)]
        (if (and (= :workflow/started (:event/type receipt))
                 (= (:event/id payload) (:event/id receipt))
                 (= 0 (:event/sequence-number receipt))
                 (journal/verified? controller owner receipt)
                 (matched? snapshots receipt)
                 (true? (retain-start! owner receipt)))
          (if (true? (authorize-start? subject claims))
            (prepare-launch! owner claims snapshots)
            (refused))
          (uncertain)))
      (refused))))

(defn- ^{:stratum 1} acquire! [{:keys [controller pin] :as host} signed id]
  (initial/begin! (assoc host :identity-verifier controller :read-run! (partial admission controller signed))
                  pin id))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} launch! [{:keys [controller pin stop-flag] :as host} request actor]
  (try+
    (if (ready? host)
      (let [payload (volatile! nil)
            resolve-inputs (:resolve-inputs controller)
            capture (fn [input principal]
                      (let [result (resolve-inputs input principal)
                            inputs (:inputs result)]
                        (when-let [draft (start-draft (:workflow/id input) inputs (:clock host))]
                          (vreset! payload draft)
                          result)))
            id (:workflow/id request)]
        (if-let [signed (identity/admit! (assoc controller :resolve-inputs capture) request actor)]
          (anomaly/let-ok [owner (acquire! host signed id)]
            (grant/with-run-attempt! (:root pin) owner (stop-flag id)
                                     (partial prepare! host signed @payload owner)))
          (refused)))
      (refused))
    (catch InterruptedException _
      (.interrupt (Thread/currentThread))
      (uncertain))
    (catch failure/nonfatal? _ (uncertain))))

(comment ::fresh-launch)
