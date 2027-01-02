;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.boundary
  "Convert filesystem failures to data without claiming successful durability."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.messages.interface :as messages]
            [ai.miniforge.resource-cleanup.interface :as cleanup]
            [slingshot.slingshot :refer [get-thrown-object throw+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private t
  (messages/create-translator "config/file-durability/messages/system.edn"
                              :file-durability/messages))

(defn- ^{:stratum 0} thrown-anomaly [failure]
  ;; Decode only an actual wrapper. Slingshot's own cause walk can loop.
  (let [value (some-> (cleanup/find-cause ex-data failure) get-thrown-object)]
    (when (anomaly/anomaly? value) value)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} refuse-directory! [path]
  (throw+ (anomaly/sub-anomaly :unauthorized :anomalies.file-durability/unsafe-directory
                               (t :file/unsafe-directory {:path (str path)})
                               {:durability/path (str path)})))

(defn ^{:stratum 1} invalid-input [operation]
  (anomaly/anomaly :invalid-input (t :file/invalid-input)
                   {:durability/operation operation}))

(defn ^{:stratum 1} refuse-acl! [path]
  (let [location (str path)]
    (throw+ (anomaly/sub-anomaly :unauthorized :anomalies.file-durability/unsafe-acl
                                 (t :file/unsafe-acl {:path location})
                                 {:durability/path location}))))

(defn ^{:stratum 1} unverified-publication [path]
  (let [location (str path)]
    (anomaly/anomaly :fault (t :file/unverified-publication {:path location})
                     {:durability/path location})))

(defn ^{:stratum 1} launch-failure [id outcome]
  (anomaly/sub-anomaly :unavailable :anomalies.file-durability/launch-failure
                       (t (case outcome
                            :uncertain :file/launch-uncertain
                            :busy :file/launch-busy
                            :withdrawn :file/launch-withdrawn))
                       {:record/id id :launch/outcome outcome}))

(defn ^{:stratum 1} unverified-locks [path]
  (anomaly/sub-anomaly :unavailable :anomalies.file-durability/unverified-locks
                       (t :file/unverified-locks)
                       {:durability/path (str path)}))

(defn ^{:stratum 1} unqualified-store [path profile]
  (anomaly/sub-anomaly :unavailable :anomalies.file-durability/unqualified-store
                       (t :file/unqualified-store)
                       {:durability/path (str path)
                        :storage/profile profile}))

(defn ^{:stratum 1} released-root [path]
  (anomaly/sub-anomaly :unavailable :anomalies.file-durability/released-root
                       (t :file/released-root)
                       {:durability/path (str path)}))

(defn ^{:stratum 1} unreaped-peer [path]
  (anomaly/sub-anomaly :unavailable :anomalies.file-durability/unreaped-peer
                       (t :file/unreaped-peer)
                       {:durability/path (str path)
                        :durability/cleanup :unresolved}))

(defn- ^{:stratum 1} classify! [failure]
  (cleanup/propagate-if-requested! failure)
  (or (thrown-anomaly failure)
      (let [critical (cleanup/fatal-cause failure)]
        (when (instance? Error critical) (cleanup/propagate! critical))
        (when (instance? InterruptedException critical) (.interrupt (Thread/currentThread))))))

(defn ^{:stratum 1} io-failure [operation file]
  (anomaly/anomaly :fault (t :file/io-failed)
                   {:durability/operation operation
                    :durability/path (str file)}))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} call-with-exception-handling
  ([operation file action]
   (call-with-exception-handling operation file action (constantly file)))
  ([operation file action completed-value]
   (cleanup/on-failure! #(completed-value (action))
                        #(or (classify! %) (io-failure operation file)))))

(comment
  (io-failure :confirm nil))
