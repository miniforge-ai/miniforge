;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.workflow-start-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.artifact.interface :as artifact]
            [ai.miniforge.artifact.publication-codec :as codec]
            [ai.miniforge.control-plane.interface.workflow-start :as start]
            [ai.miniforge.control-plane.workflow-identity-fixtures :as fixture]
            [ai.miniforge.event-journal-test-support :as support]
            [ai.miniforge.event-stream.interface.attested :as journal]
            [ai.miniforge.event-stream.journal-record :as record]
            [ai.miniforge.execution-grant.run-authority-native-fixtures :as native]
            [ai.miniforge.runtime-signing.interface :as signing]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} check-start! [sample directory]
  (let [{:keys [host request actor recorded submitted]} sample
        launch! (start/launcher host)]
    (is (= ::fixture/launched (launch! request actor)))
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

(defn- ^{:stratum 0} check-close-error! [{:keys [host request actor submitted recorded]}]
  (let [fatal (Error.)
        interrupted (InterruptedException.)
        close! journal/close!
        fail-close! (fn [store] (close! store) (throw fatal))
        launch! (start/launcher host)
        caught (try
                 (with-redefs [journal/append! (fn [& _] (throw interrupted))
                               journal/close! fail-close!]
                   (launch! request actor))
                 (catch Error error error)
                 (finally (Thread/interrupted)))]
    (is (identical? fatal caught))
    (is (= [interrupted] (vec (.getSuppressed fatal))))
    (is (nil? @recorded))
    (is (empty? @submitted))))

(defn- ^{:stratum 0} check-receipt-budget! [{:keys [host actor request consumed copies recorded submitted]}]
  ;; Scale the real encoder ceiling to a few bytes above the unbound artifact.
  ;; Neither a signature nor an attempt may be requested to discover its final size.
  (let [id (:workflow/id request)
        payload (select-keys (:inputs (fixture/resolution request actor)) [:workflow/spec :workflow/intent])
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

(defn- ^{:stratum 0} check-refusal! [sample fault]
  (let [{:keys [host request actor consumed copies submitted recorded stopped?]} sample
        target (case fault
                 :unqualified (assoc-in host [:controller :qualified-target?] (constantly false))
                 :mismatched (assoc-in host [:pin :tenant/id] (random-uuid))
                 :journal (assoc host :directory (constantly nil))
                 :unsupported (assoc-in host [:controller :resolve-inputs]
                                        (fn [input principal]
                                          (assoc-in (fixture/resolution input principal)
                                                    [:inputs :workflow/spec] (byte-array 1))))
                 :artifact-depth
                 (assoc-in host [:controller :resolve-inputs]
                           (fn [input principal]
                             ;; Maps add an entry node per level in artifact traversal.
                             (let [snapshot (nth (iterate #(hash-map :nested %) :leaf) 63)
                                   field (:field sample)]
                               (is (bytes? (signing/canonical-bytes {field snapshot})))
                               (assoc-in (fixture/resolution input principal) [:inputs field] snapshot))))
                 :depth (assoc-in host [:controller :resolve-inputs]
                                  (fn [input principal]
                                    (let [leaf (nth (iterate vector :leaf) 63)
                                          snapshot {:nested leaf}]
                                      (is (bytes? (signing/canonical-bytes snapshot)))
                                      (assoc-in (fixture/resolution input principal) [:inputs (:field sample)] snapshot))))
                 :sensitive (assoc-in host [:controller :resolve-inputs]
                                      (fn [input principal]
                                        (assoc-in (fixture/resolution input principal)
                                                  [:inputs (:field sample) :password] "sensitive")))
                 :revoked (assoc host :authorize-start? (fn [_ _] (nil? @recorded)))
                 :corrupt (assoc host :consume-start! (fn [_] (reset! copies {}) true))
                 :lost (assoc host :retain-start! (fn [owner receipt] (reset! recorded [owner receipt]) nil))
                 :stop (assoc host :prepare-launch!
                              (fn [& args]
                                (dosync (ref-set stopped? true))
                                (apply (:prepare-launch! host) args))))
        result ((start/launcher target) request actor)]
    (is (anomaly/any-anomaly? result) (name fault))
    (is (empty? @submitted) (name fault))
    (is (= (contains? #{:lost :stop :revoked} fault) (some? @recorded))
        (pr-str [fault (:anomaly/type result) (get-in result [:anomaly/data :launch/outcome])
                 (some? @consumed)]))
    (when (contains? #{:unqualified :mismatched :unsupported :sensitive :depth :artifact-depth} fault)
      (is (nil? @consumed))
      (is (empty? @copies))
      (is (empty? @(get-in target [:controller :store]))))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1 :integration true} start-before-handoff
  (native/call-with-root
   (fn [root]
     (support/with-directory (fn [dir] (check-start! (fixture/scenario root dir) dir)))
     (support/with-directory (fn [dir] (check-close-error! (fixture/scenario root dir))))
     (support/with-directory (fn [dir] (check-receipt-budget! (fixture/scenario root dir))))
     (doseq [field [:workflow/spec :workflow/intent]
             fault [:sensitive :depth :artifact-depth]]
       (support/with-directory
         (fn [dir] (check-refusal! (assoc (fixture/scenario root dir) :field field) fault))))
     (doseq [fault [:unqualified :mismatched :unsupported :journal :corrupt :revoked :lost :stop]]
       (support/with-directory (fn [dir] (check-refusal! (fixture/scenario root dir) fault)))))))

(comment ::controller-qualification)
