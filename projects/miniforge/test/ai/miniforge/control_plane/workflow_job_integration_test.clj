;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.workflow-job-integration-test
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.control-plane.interface.workflow-job :as job]
            [ai.miniforge.control-plane.workflow-identity-fixtures :as fixture]
            [ai.miniforge.event-journal-test-support :as support]
            [ai.miniforge.event-stream.interface.attested :as journal]
            [ai.miniforge.execution-grant.run-authority-native-fixtures :as native]
            [ai.miniforge.workflow-identity.interface :as identity]
            [clojure.test :refer [deftest is]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} claim! [root dir]
  (let [{:keys [host request actor] :as sample} (fixture/scenario root dir)
        intent {:job/request-digest (apply str (repeat 64 "a"))}
        resolved (assoc-in (fixture/resolution request actor) [:inputs :workflow/intent] intent)
        controller (assoc (:controller host) :resolve-inputs (constantly resolved))
        signed (identity/admit! controller request actor)
        fields [:workflow/id :tenant/id :principal/id :authority/root-id :policy/revision
                :workflow/definition-id :workflow/definition-version :execution/mode]
        claim (assoc (select-keys (:identity/claims signed) fields)
                     :job/attempt 1 :job/intent intent :workflow/identity-digest (:identity/digest signed))
        current (atom claim)
        ports (assoc host :controller (dissoc controller :resolve-inputs)
                     :read-claimed-job! (fn [] @current)
                     ;; Keep the spec valid when only the protected job claim changes.
                     :read-job-spec! (constantly (get-in resolved [:inputs :workflow/spec])))]
    (is (some? signed))
    (assoc sample :control ports :claim claim :current current :signed signed)))

(defn- ^{:stratum 0} preflight! [{:keys [claim control current consumed recorded submitted]}]
  (let [id (:workflow/id claim)
        run! (job/launcher control)]
    (doseq [bad [nil (assoc claim :job/attempt 2) (assoc claim :principal/id (random-uuid))
                 (assoc claim :tenant/id (random-uuid)) (assoc claim :authority/root-id "elsewhere")
                 (assoc claim :workflow/id (random-uuid)) (assoc claim :workflow/definition-id :other)
                 (assoc claim :extra true) (assoc-in claim [:job/intent :extra] true)
                 (assoc claim :policy/revision "r2") (assoc claim :execution/mode :local)
                 (assoc claim :workflow/definition-version "current")
                 (assoc claim :workflow/identity-digest (apply str (repeat 64 "b")))
                 (assoc-in claim [:job/intent :job/request-digest] (apply str (repeat 64 "c")))]]
      (reset! current bad)
      (is (anomaly/any-anomaly? (run! id))))
    (reset! current claim)
    (doseq [bad [(assoc control :read-job-spec! (constantly {}))
                 (assoc control :authorize-start? (constantly false))
                 (assoc-in control [:controller :qualified-target?] (constantly false))
                 (dissoc control :read-claimed-job!)]]
      (is (anomaly/any-anomaly? ((job/launcher bad) id))))
    (is (anomaly/any-anomaly? (run! (random-uuid))))
    (is (nil? @consumed))
    (is (nil? @recorded))
    (is (empty? @submitted))))

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} ^:integration job-start-reuses-the-signed-admission
  (native/call-with-root
   (fn [root]
     (support/with-directory
       (fn [dir]
         (let [{:keys [claim control recorded submitted signed] :as sample} (claim! root dir)
               run! (job/launcher control)
               id (:workflow/id claim)]
           (preflight! sample)
           (is (= ::fixture/launched (run! id)))
           (is (anomaly/any-anomaly? (run! id)))
           (let [[owner receipt] @recorded
                 [proof actual claims snapshots] (first @submitted)]
             (is (= 1 (count @submitted)))
             (is (= @recorded proof))
             (is (= owner actual))
             (is (= 1 (:authority/fence-generation owner)))
             (is (uuid? (:workflow/attempt-id owner)))
             (is (= id (:workflow/id owner) (:workflow/id receipt)))
             (is (= (:identity/digest signed) (:workflow/identity-digest owner)))
             (is (= (:identity/claims signed) claims))
             (is (= 6 (count snapshots)))
             (is (= (:job/intent claim) (:workflow/intent receipt)))
             (is (journal/verified? (:controller control) owner receipt)))))))))

(deftest ^{:stratum 1} ^:integration loss-of-claim-or-permission-during-preparation-prevents-handoff
  (native/call-with-root
   (fn [root]
     (doseq [lost [:claim :permission]]
       (support/with-directory
         (fn [dir]
           (let [{:keys [claim control current recorded submitted]} (claim! root dir)
                 allowed? (atom true)
                 prepare! (fn [& args]
                            (if (= lost :claim) (reset! current nil) (reset! allowed? false))
                            (apply (:prepare-launch! control) args))
                 run! (job/launcher (assoc control :prepare-launch! prepare!
                                           :authorize-start? (fn [_ _] @allowed?)))]
             (is (anomaly/any-anomaly? (run! (:workflow/id claim))))
             (is (some? @recorded))
             (is (empty? @submitted)))))))))

(deftest ^{:stratum 1} ^:integration preserve-preparation-errors-after-committing-the-start
  (native/call-with-root
   (fn [root]
     (let [failure (anomaly/anomaly :unavailable "Reconcile the retained start" {:reference (random-uuid)})]
       (doseq [reply [failure true]]
         (support/with-directory
           (fn [dir]
             (let [{:keys [claim control recorded submitted]} (claim! root dir)
                   run! (job/launcher (assoc control :prepare-launch! (constantly reply)))
                   result (run! (:workflow/id claim))
                   [owner receipt] @recorded]
               (if (= failure reply)
                 (is (= failure result))
                 (is (= :unauthorized (:anomaly/type result))))
               (is (= :workflow/started (:event/type receipt)))
               (is (journal/verified? (:controller control) owner receipt))
               (is (empty? @submitted))))))))))

(comment ::job-start)
