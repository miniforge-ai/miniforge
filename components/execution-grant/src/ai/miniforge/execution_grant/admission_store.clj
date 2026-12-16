;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.execution-grant.admission-store
  "Identify the shared authority root before taking a model ownership lock."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.execution-grant.messages :as msg]
            [ai.miniforge.execution-grant.store-codec :as codec]
            [ai.miniforge.execution-grant.store-path :as path]
            [ai.miniforge.execution-grant.store-publication :as publication]
            [ai.miniforge.execution-grant.store-read :as reader]
            [clojure.java.io :as io]
            [malli.core :as m])
  (:import [java.io File]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} Backend
  [:map {:closed true}
   [:store/marker-file :string]
   [:store/lock-root :string]
   [:store/effect-root :string]
   [:store/control-root :string]])

(defn ^{:stratum 0} dispatch-backend [store]
  (select-keys store [:store/backend :store/lock-domain]))

(defn- ^{:stratum 0} marker [dir]
  (io/file dir "grants" ".admission-store.edn"))

(defn- ^{:stratum 0} failure []
  (anomaly/anomaly :unavailable (msg/t :store/read-failed) {}))

(defonce ^{:stratum 0 :private true} local-process (random-uuid))

(defn- ^{:stratum 0} spend-generation [dir]
  (io/file (path/model-effect-directory {:store/directory dir}) ".ownership-root"))

(defn- ^{:stratum 0} control-generation [dir]
  (io/file (path/model-control-directory {:store/directory dir}) ".ownership-root"))

(defn- ^{:stratum 0} read-store [marker]
  (reader/read-record marker :store/kind :model-authority
                      [:map {:closed true} [:store/kind [:= :model-authority]] [:store/id :uuid]]
                      #(anomaly/anomaly :unavailable (msg/t :store/read-failed) {})))

;------------------------------------------------------------------------------ Layer 1

(def ^{:stratum 1} AuthorityPin
  [:map {:closed true} [:store/id :uuid] [:store/backend Backend] [:store/lock-domain :uuid]])

(def ^{:stratum 1} DispatchBackend
  [:map {:closed true}
   [:store/backend Backend]
   [:store/lock-domain :uuid]
   [:store/lock-file :string]])

(defn- ^{:stratum 1} lock-domain []
  ;; Linux exposes a kernel boot ID shared by processes on the same node.
  ;; On other platforms prove recovery ownership only within this process.
  (try
    (java.util.UUID/fromString (.trim ^String (slurp "/proc/sys/kernel/random/boot_id")))
    (catch Exception _ local-process)))

(defn- ^{:stratum 1} get-or-create! [file candidate current!]
  (or (current!)
      (publication/publish-with-exception-handling!
       file (codec/wire-text candidate) candidate failure #(or (current!) (failure)))))

(defn- ^{:stratum 1} physical-backend [dir]
  (let [^File file (marker dir)
        effect-root (io/file (path/model-effect-directory {:store/directory dir}))
        control-root (io/file (path/model-control-directory {:store/directory dir}))
        locator {:store/marker-file (path/file-identity file false)
                 :store/lock-root (path/file-identity (.getParentFile file) true)
                 :store/effect-root (path/file-identity effect-root true)
                 :store/control-root (path/file-identity control-root true)}]
    (when (and (every? string? (vals locator)) (path/safe? file))
      locator)))

(defn ^{:stratum 1} controls-current? [{:store/keys [directory id backend]}]
  (when-let [root (and directory (:store/control-root backend))]
    (let [^File generation (control-generation directory)]
      (and (= root (path/file-identity (.getParentFile generation) true))
           (= id (:store/id (read-store generation)))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} recovery-allowed?
  "The held lock must be the original lock, unless the operator verifies
   that the original owner can no longer run."
  [store previous current effect-id]
  (let [verify! (:store/verify-owner-gone! store)]
    (and (m/validate DispatchBackend previous)
         (or (= previous current)
             (and verify!
                  (true? (verify! {:effect/id effect-id :store/id (:store/id store)
                                   :previous-backend previous :current-backend current})))))))

(defn ^{:stratum 2} open! [dir]
  (let [absolute (str (.normalize (.toPath (.getAbsoluteFile (io/file dir)))))
        file (marker absolute)
        spend (spend-generation absolute)
        controls (control-generation absolute)
        candidate {:store/kind :model-authority :store/id (random-uuid)}]
    (anomaly/let-ok [existing (read-store file)
                     generation (if existing (read-store spend)
                                    (get-or-create! spend candidate #(read-store spend)))
                     _ (if generation (publication/confirm! spend generation failure) (failure))
                     control-id (if existing (read-store controls)
                                    (get-or-create! controls generation #(read-store controls)))
                     _ (if (= generation control-id) (publication/confirm! controls control-id failure) (failure))
                     current (or existing (get-or-create! file generation #(read-store file)))
                     confirmed (publication/confirm! file current failure)]
      (if-let [backend (when (= confirmed generation) (physical-backend absolute))]
        (assoc confirmed :store/directory absolute :store/backend backend :store/lock-domain (lock-domain))
        (failure)))))

(defn ^{:stratum 2} current? [{:store/keys [directory id backend]}]
  (and directory (uuid? id) (some? backend)
       (= backend (physical-backend directory))
       (= id (:store/id (read-store (marker directory)))
             (:store/id (read-store (spend-generation directory)))
             (:store/id (read-store (control-generation directory))))))

(comment (open! nil))
