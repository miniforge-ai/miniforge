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
(ns ai.miniforge.sandbox-http.orders-acquisition
  "API surface class 1. Run a reviewed local create through the guarded worker."
  (:require
   [ai.miniforge.agent-environment.interface.protocol :as provider]
   [ai.miniforge.agent-environment-kubernetes.interface :as kube]
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [ai.miniforge.sandbox-admission.interface :as admission]
   [ai.miniforge.sandbox-http.acquisition :as acquisition]
   [ai.miniforge.sandbox-http.handoff :as handoff]
   [ai.miniforge.sandbox-http.orders-approval :as approval]
   [ai.miniforge.sandbox-http.orders-runtime :as runtime]
   [ai.miniforge.sandbox-http.response :as response]
   [ai.miniforge.sandbox-http.worker :as worker]
   [ai.miniforge.sandbox-lifecycle.interface.cancellation :as cancel]
   [slingshot.slingshot :refer [try+]])
  (:import (java.nio.file Files LinkOption Path)
           (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} disjoint? [{:keys [^Path credentials ^Path transport-directory]}]
  (when (and (instance? Path credentials) (instance? Path transport-directory))
    (try+
      ;; POSIX isSameFile compares device and inode across mount aliases.
      ;; A descendant alias would require at least one child directory.
      (let [links (into-array LinkOption [LinkOption/NOFOLLOW_LINKS])
            flat? (fn [^Path root]
                    (and (Files/isDirectory root links)
                         (with-open [items (Files/newDirectoryStream root)]
                           (every? #(Files/isRegularFile % links) (seq items)))))]
        (and (not (Files/isSameFile credentials transport-directory))
             (flat? credentials) (flat? transport-directory)))
      (catch java.io.IOException _ false)
      (catch SecurityException _ false))))

(defn- ^{:stratum 0} clear? [config id]
  (= :clear (cancel/state! config id)))

(defn- ^{:stratum 0} owner? [{:keys [tenant target runtime]} context]
  (let [actor (:acting runtime)]
    (and (response/plain? actor) (response/plain? context) (= target (:target runtime))
         (= tenant (:acting/tenant-id actor) (get-in context [:principal :principal/tenant-id]))
         (uuid? (:acting/principal-id actor))
         (= (:acting/principal-id actor) (get-in context [:principal :principal/id])))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} reviewed! [{:keys [review! current! current?] :as config} original basis]
  (let [id (:operation-id basis)
        valid? (fn []
                 (let [fresh (when (clear? config id) (current! id))]
                   (and (clear? config id) (current? fresh) (clear? config id)
                        (approval/recheck! (assoc config :context fresh) original) (clear? config id))))
        review (when (and (= basis (:admission original)) (valid?)) (review! basis))]
    (when (and (response/plain? review) (= #{:input :settings} (set (keys review))) (valid?))
      (assoc review :approval original))))

(defn- ^{:stratum 1} prepare! [{:keys [current! ports] :as config} id]
  (let [context (when (clear? config id) (current! id))
        cfg (assoc config :context context)
        {:keys [basis current?]} (when (and (owner? config context) (clear? config id))
                                   (admission/review-input! ports context id))
        approved (when (and (= id (:operation-id basis)) (clear? config id))
                   (approval/confirm! cfg basis false))]
    (when (and approved (clear? config id))
      {:settings (assoc cfg :current? current?) :basis basis :original approved})))

(defn- ^{:stratum 1} available? [{:keys [ports session-until! exclusive-endpoint? cluster transport-hash] :as config} id {:keys [resolve! basis session]}]
  (let [end (when (clear? config id) (:expires-at (resolve! basis)))
        until (when end (session-until! session))
        now (when (and (instance? java.time.Instant until) (clear? config id)
                       (true? (exclusive-endpoint? cluster transport-hash))) ((:clock ports)))]
    (and (instance? java.time.Instant now) (.isBefore ^java.time.Instant now end) (.isBefore ^java.time.Instant now until)
         (not (.isInterrupted (Thread/currentThread))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} acquire!
  "Trusted worker only. Reconcile prior dispatch first. Call outside the lock with a provider-free
   runtime, approved kube-system UUID in :cluster, approved policy, credential installation,
   dedicated private runtime Path in :transport-directory,
   current! session lookup, session-until! for the verified session deadline and a read-only review!.
   Require exclusive-endpoint? to confirm only the approved cluster authenticates under that transport.
   Hold that decision stable under the authority fence through submission."
  [config id]
  (try+
    (let [{:keys [fence ports runtime current! review! authorized? session-until! exclusive-endpoint?]} (when (response/plain? config) config)
          ready? (and (uuid? id) (uuid? (:cluster config)) (instance? ReentrantLock fence) (not (.isHeldByCurrentThread ^ReentrantLock fence))
                      (disjoint? config)
                      (response/plain? runtime) (not (contains? runtime :provider))
                      (every? fn? [current! review! authorized? session-until! exclusive-endpoint? (:clock ports)]))
          pair (when ready?
                 (handoff/under-fence!
                  fence
                  (fn []
                    (when-let [{:keys [settings basis original]} (prepare! config id)]
                      (let [runtime-config (assoc settings :clock (:clock ports) :principal (:principal original)
                                                  :approved! (partial reviewed! settings original))]
                        (some-> (runtime/prepare! runtime-config basis) (assoc :basis basis :session (:session (:context settings)))))))))
          provider (when pair
                     (kube/guard-acquisition (:provider pair) (:cluster config)
                                             #(available? config id pair) (:transport-directory config) (:transport-hash config) exclusive-endpoint?))
          bound (when provider
                  (acquisition/attach (assoc config :resolve! (:resolve! pair)) (assoc runtime :provider provider)))]
      (if (and bound (handoff/under-fence! fence #(available? config id pair))
               (= [] (provider/probe provider {:environment/isolation :isolation/shared-kernel})))
        (worker/acquire! bound id)
        :blocked))
    (catch Object _
      (let [fatal (cleanup/fatal-cause (:throwable &throw-context))]
        (cond
          (instance? Error fatal) (throw fatal)
          (instance? InterruptedException fatal) (.interrupt (Thread/currentThread))))
      :unconfirmed)))

(comment (acquire! {} nil))
