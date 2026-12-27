;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.workflow-start-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.artifact.interface :as artifact]
            [ai.miniforge.artifact.publication-codec :as codec]
            [ai.miniforge.control-plane.interface.workflow-start :as start]
            [ai.miniforge.event-journal-test-support :as support]
            [ai.miniforge.event-stream.interface.attested :as journal]
            [ai.miniforge.event-stream.journal-record :as record]
            [ai.miniforge.execution-grant.run-authority-native-fixtures :as native]
            [ai.miniforge.runtime-signing.interface :as signing]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} write! [store key revision value]
  (let [before @store
        entry {:ledger/revision (inc (or revision 0)) :ledger/entry value}]
    (when (and (= revision (get-in before [key :ledger/revision]))
               (compare-and-set! store before (assoc before key entry)))
      entry)))

(defn- ^{:stratum 0} resolution [_ actor]
  {:inputs {:workflow/definition {:workflow/id :build :workflow/version "1"}
            :workflow/spec {:workflow/id :build} :workflow/intent {:repo "example"}
            :workflow/contract {:phases [:plan]} :execution/constraints {:network :deny}
            :policy/baseline {:revision "r1"}}
   :principal/id actor :policy/revision "r1" :execution/allowed-runtime-classes #{:k8s}})

(defn- ^{:stratum 0} check-start! [sample directory]
  (let [{:keys [host request actor recorded submitted]} sample
        launch! (start/launcher host)]
    (is (= ::launched (launch! request actor)))
    (is (anomaly/anomaly? (launch! request actor)))
    (is (= 1 (count @submitted)))
    (let [[evidence owner claims snapshots] (first @submitted)
          [producer receipt] @recorded
          reopened (journal/open! directory (:controller host) (:workflow/id request) 1 (constantly producer))]
      (is (= [owner receipt] evidence))
      (is (= producer owner))
      (is (= :governed (:execution/mode claims)))
      (is (= 6 (count snapshots)))
      (is (= :workflow/started (:event/type receipt)))
      (is (= {:workflow/id :build} (:workflow/spec receipt)))
      (is (= [receipt] (:attested/history reopened)))
      (when (:journal reopened) (journal/close! reopened)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} check-receipt-budget! [{:keys [host actor request consumed copies recorded submitted]}]
  ;; Scale the real encoder ceiling to a few bytes above the unbound artifact.
  ;; Neither a signature nor an attempt may be requested to discover its final size.
  (let [id (:workflow/id request)
        payload (select-keys (:inputs (resolution request actor)) [:workflow/spec :workflow/intent])
        draft (assoc payload :workflow/id id :event/type :workflow/started :event/id (random-uuid)
                     :event/version "1.0.0" :scope/type :workflow :event/timestamp (java.util.Date.)
                     :message "Workflow started")
        value (record/wrap-event [:workflow id] draft)
        encoded (artifact/encode-snapshot value)
        room-for-draft (+ 128 (alength (.getBytes ^String encoded "UTF-8")))]
    (with-redefs [codec/maximum-bytes room-for-draft]
      (is (string? (artifact/encode-snapshot value)))
      (is (false? (journal/portable-draft? (:controller host) draft)))
      (is (anomaly/any-anomaly? ((start/launcher host) request actor))))
    (is (empty? @(get-in host [:controller :store])))
    (is (empty? @copies))
    (is (nil? @consumed))
    (is (nil? @recorded))
    (is (empty? @submitted))))

(defn- ^{:stratum 1} scenario [root directory]
  (let [id (random-uuid)
        actor (random-uuid)
        scope {:tenant/id (random-uuid) :authority/root-id "alpha"}
        store (atom {})
        copies (atom {})
        consumed (atom nil)
        recorded (atom nil)
        stopped? (ref false)
        submitted (atom [])
        controller (assoc scope :issuer "test" :custody (signing/memory-custody)
                          :store store :qualified-target? (constantly true)
                          :ledger {:durable? (constantly true) :one-based-contiguous? (constantly true)
                                   :read-entry (fn [database key] (get @database key)) :write-entry! write!}
                          :authorize? (fn [_ claims _ principal] (= actor principal (:principal/id claims)))
                          :resolve-inputs resolution
                          :retain-snapshot! (fn [k digest data] (swap! copies assoc [k digest] data) true)
                          :read-snapshot (fn [k digest] (get @copies [k digest])))]
    {:request {:workflow/id id} :actor actor :recorded recorded :submitted submitted
     :consumed consumed :copies copies :stopped? stopped?
     :host {:controller controller :pin (assoc scope :root root)
            :clock #(java.time.Instant/now) :directory (constantly directory)
            :authorize-start? (fn [_ claims] (= actor (:principal/id claims)))
            :consume-start! #(compare-and-set! consumed nil %)
            :stop-flag (constantly stopped?)
            :retain-start! #(compare-and-set! recorded nil [%1 %2])
            :prepare-launch! (fn [owner claims snapshots]
                               (fn []
                                 (swap! submitted conj [@recorded owner claims snapshots])
                                 ::launched))}}))

(defn- ^{:stratum 1} check-refusal! [sample fault]
  (let [{:keys [host request actor consumed copies submitted recorded stopped?]} sample
        target (case fault
                 :unqualified (assoc-in host [:controller :qualified-target?] (constantly false))
                 :mismatched (assoc-in host [:pin :tenant/id] (random-uuid))
                 :journal (assoc host :directory (constantly nil))
                 :unsupported (assoc-in host [:controller :resolve-inputs]
                                        (fn [input principal]
                                          (assoc-in (resolution input principal)
                                                    [:inputs :workflow/spec] (byte-array 1))))
                 :artifact-depth
                 (assoc-in host [:controller :resolve-inputs]
                           (fn [input principal]
                             ;; Maps add an entry node per level in artifact traversal.
                             (let [snapshot (nth (iterate #(hash-map :nested %) :leaf) 63)
                                   field (:field sample)]
                               (is (bytes? (signing/canonical-bytes {field snapshot})))
                               (assoc-in (resolution input principal) [:inputs field] snapshot))))
                 :depth (assoc-in host [:controller :resolve-inputs]
                                  (fn [input principal]
                                    (let [leaf (nth (iterate vector :leaf) 63)
                                          snapshot {:nested leaf}]
                                      (is (bytes? (signing/canonical-bytes snapshot)))
                                      (assoc-in (resolution input principal) [:inputs (:field sample)] snapshot))))
                 :sensitive (assoc-in host [:controller :resolve-inputs]
                                    (fn [input principal]
                                      (assoc-in (resolution input principal)
                                                [:inputs (:field sample) :password] "sensitive")))
                 :revoked (assoc host :authorize-start? (fn [_ _] (nil? @recorded)))
                 :corrupt (assoc host :consume-start! (fn [_] (reset! copies {}) true))
                 :lost (assoc host :retain-start! (fn [owner receipt] (reset! recorded [owner receipt]) nil))
                 :stop (assoc host :prepare-launch!
                              (fn [& args]
                                (dosync (ref-set stopped? true))
                                (apply (:prepare-launch! host) args))))]
    (is (anomaly/any-anomaly? ((start/launcher target) request actor)))
    (is (empty? @submitted))
    (is (= (contains? #{:lost :stop :revoked} fault) (some? @recorded)))
    (when (contains? #{:unqualified :mismatched :unsupported :sensitive :depth :artifact-depth} fault)
      (is (nil? @consumed))
      (is (empty? @copies))
      (is (empty? @(get-in target [:controller :store]))))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2 :integration true} start-before-handoff
  (native/call-with-root
    (fn [root]
      (support/with-directory (fn [dir] (check-start! (scenario root dir) dir)))
      (support/with-directory (fn [dir] (check-receipt-budget! (scenario root dir))))
      (doseq [field [:workflow/spec :workflow/intent]
              fault [:sensitive :depth :artifact-depth]]
        (support/with-directory
          (fn [dir] (check-refusal! (assoc (scenario root dir) :field field) fault))))
      (doseq [fault [:unqualified :mismatched :unsupported :journal :corrupt :revoked :lost :stop]]
        (support/with-directory (fn [dir] (check-refusal! (scenario root dir) fault)))))))

(comment ::controller-qualification)
