;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.evidence-bundle.phase-provenance-test
  (:require [ai.miniforge.evidence-bundle.attempt-history-test :as fixtures]
            [ai.miniforge.evidence-bundle.attested-test :as publication]
            [ai.miniforge.evidence-bundle.interface.attested :as evidence]
            [ai.miniforge.evidence-bundle.phase-provenance :as provenance]
            [ai.miniforge.workflow-identity.interface :as identity]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} phase-record [controller owner number inputs]
  (let [descriptor (fixtures/descriptor (:workflow/id owner))
        id (:artifact/id descriptor)
        origin (assoc (:artifact/provenance descriptor) :provenance/source-artifacts inputs)
        event-id (:provenance/created-by-event-id origin)
        now (:artifact/created-at descriptor)
        draft (merge owner {:scope/type :workflow :event/sequence-number number :event/timestamp now
                            :event/type :workflow/phase-completed :event/id event-id :event/version "1.0.0"
                            :workflow/phase :verify :phase/artifacts [id] :phase/duration-ms 0
                            :message "Verified" :phase/outcome :success})
        event (identity/bind-record controller owner :workflow/phase-completed (str event-id) draft)
        bytes (.getBytes "abc" "UTF-8")
        signed (evidence/bind-artifact controller owner (assoc descriptor :artifact/provenance origin) bytes)]
    {:id id :pair [owner event] :output {:descriptor signed :content bytes}
     :phase {:phase/name :verify :phase/agent :tester :phase/agent-instance-id (:provenance/agent-instance-id origin)
             :phase/started-at now :phase/completed-at now :phase/duration-ms 0 :phase/output {}
             :phase/artifacts [id] :phase/event-stream-range {:start-seq number :end-seq number}}}))

(defn- ^{:stratum 0} replace-descriptor [{:keys [controller phase-artifacts] :as context} owner id change]
  (let [{:keys [descriptor content]} (get phase-artifacts id)
        next-value (change (dissoc descriptor :record/binding))
        signed (evidence/bind-artifact controller owner next-value content)]
    (is (some? signed))
    (assoc-in context [:phase-artifacts id :descriptor] signed)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} history []
  (let [{:keys [controller owners expected] :as context} (fixtures/fixture)
        prior (phase-record controller (first owners) 1 [])
        current (phase-record controller (second owners) 3 [(:id prior)])
        outputs {(:id prior) (:output prior) (:id current) (:output current)}
        bundle-id (random-uuid)
        base (publication/candidate (:workflow/id expected) bundle-id)
        link (assoc (first (:evidence/event-links base)) :event-links/to-sequence 3 :event-links/event-count 4)]
    {:prior prior :current current
     :context (assoc context :bundle-id bundle-id :verify-links? (constantly true) :phase-artifacts outputs
                     :phase-receipts [(:pair prior) (:pair current)])
     :base (assoc base :evidence/verify (:phase current) :evidence/event-links [link])}))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} bind-earlier-artifacts-even-when-a-phase-runs-again
  (let [{:keys [prior context base]} (history)
        owner (first (:owners context))
        bundle (evidence/seal context base (java.time.Instant/now))
        substitute #(assoc % :artifact/metadata {:revision "another"})
        other (replace-descriptor context owner (:id prior) substitute)
        event (second (:pair prior))
        changed (assoc (dissoc event :record/binding) :message "Revised")
        signed (identity/bind-record (:controller context) owner (:event/type event) (str (:event/id event)) changed)
        replaced (assoc-in context [:phase-receipts 0 1] signed)]
    (is (evidence/verified? context bundle))
    (is (= (mapv :workflow/attempt-id (:owners context)) (mapv :workflow/attempt-id (:evidence/phase-links bundle))))
    (is (= (:id prior) (get-in bundle [:evidence/phase-links 0 :phase/outputs 0 :artifact/id])))
    (doseq [replacement [other replaced]]
      (is (some? (provenance/verified replacement)))
      (is (not (evidence/verified? replacement bundle))))
    (is (not (evidence/verified? (assoc context :phase-receipts [] :phase-artifacts {}) bundle)))))

(deftest ^{:stratum 2} require-matching-phase-projections
  (let [{:keys [context base prior]} (history)
        seal #(evidence/seal context % (java.time.Instant/now))]
    (doseq [changed [(dissoc base :evidence/verify)
                     (assoc base :evidence/verify (:phase prior))
                     (assoc-in base [:evidence/verify :phase/agent] :other)
                     (assoc-in base [:evidence/verify :phase/artifacts] [])
                     (assoc-in base [:evidence/verify :phase/duration-ms] 1)
                     (assoc-in base [:evidence/verify :phase/event-stream-range] {:start-seq 0 :end-seq 2})]]
      (is (nil? (seal changed))))))

(deftest ^{:stratum 2} reject-corrupt-or-incomplete-history
  (let [{:keys [context prior current]} (history)
        [owner successor] (:owners context)
        id (:id prior)
        original (second (:pair prior))
        kind (:event/type original)
        draft (assoc (dissoc original :record/binding) :phase/artifacts [] :workflow/phase :workflow/no-phase)
        invalid (identity/bind-record (:controller context) owner kind (str (:event/id original)) draft)
        sources [:artifact/provenance :provenance/source-artifacts]
        event [:artifact/provenance :provenance/created-by-event-id]]
    (is (some? invalid))
    (doseq [bad [(dissoc context :phase-receipts)
                 (assoc context :phase-receipts [[owner invalid]] :phase-artifacts {})
                 (update context :phase-receipts pop)
                 (update context :phase-receipts conj (:pair current))
                 (assoc context :phase-receipts [(:pair current) (:pair prior)])
                 (assoc-in context [:phase-receipts 0 0] successor)
                 (assoc-in context [:phase-receipts 0 1 :message] "changed")
                 (assoc-in context [:phase-artifacts id :content] (byte-array [1 2 3]))
                 (update context :phase-artifacts dissoc id)
                 (assoc-in context [:phase-artifacts (random-uuid)] (:output prior))
                 (replace-descriptor context successor id identity)
                 (replace-descriptor context owner id #(assoc-in % event (random-uuid)))
                 (replace-descriptor context owner id #(assoc-in % sources [id]))
                 (replace-descriptor context owner id #(assoc-in % sources [(:id current)]))]]
      (is (nil? (provenance/verified bad))))))

(comment ::original-attribution)
