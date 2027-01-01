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
(ns ai.miniforge.sandbox-http.local-service
  "API surface class 1. One registered listener and its local upgrade checks."
  (:require
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [ai.miniforge.sandbox-http.registered-listener :as listener]
   [ai.miniforge.sandbox-http.response :as response]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.util.concurrent.atomic AtomicLong)
   (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} held? [^ReentrantLock fence]
  (and (.isHeldByCurrentThread fence) (not (.isInterrupted (Thread/currentThread)))))

(defn- ^{:stratum 0} stop! [phase]
  (case @phase
    :new (or (compare-and-set! phase :new :cancelled)
             (compare-and-set! phase :starting :cancelled))
    :starting (compare-and-set! phase :starting :cancelled)
    :serving (compare-and-set! phase :serving :draining)
    (:draining :stopped :cancelled) true
    false))

(defn- ^{:stratum 0} observe! [inventory!]
  (try+
    (inventory!)
    (catch Object _
      (let [fatal (cleanup/fatal-cause (:throwable &throw-context))]
        (cond
          (instance? Error fatal) (throw fatal)
          (instance? InterruptedException fatal) (.interrupt (Thread/currentThread))))
      nil)))

(defn- ^{:stratum 0} reserve! [^ReentrantLock fence phase ^AtomicLong workers]
  (.lock fence)
  (try+
    (when (and (not (.isInterrupted (Thread/currentThread))) (= :serving @phase))
      (.incrementAndGet workers))
    (finally (.unlock fence))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} drained? [{:keys [fence registration]} phase ^AtomicLong workers inventory!]
  (when (and (held? fence) (= :stopped @phase) (zero? (.get workers)))
    (let [now (observe! inventory!)]
      (and (response/plain? now)
           (= {:registration registration :workers 0 :leases 0 :pending 0
               :reconciled? true :durable? true} now)
           (held? fence)))))

(defn- ^{:stratum 1} serve-once! [{:keys [^ReentrantLock fence] :as ports} settings phase]
  (when (and (not (.isHeldByCurrentThread fence)) (compare-and-set! phase :new :starting))
    (let [state! #(case @phase (:starting :serving) :serve :draining :drain nil)
          ready! #(and (held? fence) (= :starting @phase) (true? ((:ready! settings)))
                       (held? fence) (compare-and-set! phase :starting :serving))]
      (try+
        (when (and (true? (listener/serve! ports (assoc settings :state! state! :ready! ready!)))
                   (compare-and-set! phase :draining :stopped))
          :stopped)
        (finally
          (swap! phase #(if (= :stopped %) % :failed)))))))

(defn- ^{:stratum 1} run-worker! [^ReentrantLock fence phase ^AtomicLong workers job]
  (when (and (fn? job) (not (.isHeldByCurrentThread fence)) (reserve! fence phase workers))
    (try+
      (job)
      (finally (.decrementAndGet workers)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} control
  "Create once for a reserved installation. Call serve! outside the fence.
   Its :stopped result confirms listener shutdown only. Call every other
   function under the registration fence except run-worker!. Call that
   outside the fence for each trusted synchronous worker, which must
   still check current authority. Nil can indicate refused admission.
   Never detach work from a worker. Drain before replacing the
   service. Keep withdrawal, publication and reconciliation running.

   After the listener stops, inventory! must independently check this
   registration, all workers, leases, pending effects and receipts, and
   durable recovery state. Require a fresh drained? under the same fence
   through handoff. Never discard a store or infer cleanup from shutdown."
  [{:keys [registration fence] :as ports} settings inventory!]
  (when (and (response/plain? ports) (uuid? registration) (instance? ReentrantLock fence)
             (response/plain? settings) (fn? (:ready! settings)) (fn? inventory!))
    (let [phase (atom :new)
          workers (AtomicLong.)]
      {:serve! #(serve-once! ports settings phase)
       :run-worker! #(run-worker! fence phase workers %)
       :admitting? #(and (held? fence) (= :serving @phase))
       :drain! #(and (.isHeldByCurrentThread ^ReentrantLock fence) (stop! phase))
       :drained? #(drained? ports phase workers inventory!)})))

(comment (control {} {} nil))
