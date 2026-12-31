;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.control-plane.rewind-publication
  "Recheck the old producer under exclusion and confirm the new snapshot receipt."
  (:require [ai.miniforge.control-plane.continuation :as state]
            [ai.miniforge.control-plane.continuation-journal :as history]
            [ai.miniforge.control-plane.full-stop-failure :as failure]
            [ai.miniforge.event-stream.interface :as events]
            [ai.miniforge.workflow-identity.interface.generations :as generations]
            [clojure.java.io :as io]
            [malli.core :as m]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} location [checkpoint-location id]
  (let [paths (checkpoint-location id)]
    ;; Trusted aliases can place the physical run directory outside the root.
    (when (and (m/validate events/CheckpointLocation paths)
               (every? #(= % (.getCanonicalPath (io/file %)))
                       [(:checkpoint/root paths) (:checkpoint/run-directory paths)]))
      paths)))

(defn- ^{:stratum 0} receipt? [{:keys [read-history!] :as host} {:keys [stream owner draft files location]}]
  (let [actual (read-history! (:workflow/id owner))
        event (when (vector? actual) (second (peek actual)))
        path (:workflow/machine-snapshot-path draft)]
    (and event (= stream (pop actual)) (history/confirmed? host owner actual)
         (= :workflow/machine-snapshot-written (:event/type event))
         (= (count stream) (:event/sequence-number event))
         (= "1.1.0" (:event/version event))
         (= location (:checkpoint/location event))
         (= (:workflow/machine-state draft) (:machine/state event))
         (= path (:snapshot/path event))
         (= (alength ^bytes (get files path)) (:snapshot/size-bytes event)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} approved? [{:keys [authorize-rewind? authorize-resume? consume-rewind! stop-flag] :as host}
                                {:keys [actor claims owner selection phase request stream] :as write}]
  (and (true? (authorize-resume? actor claims owner selection))
       (true? (authorize-rewind? actor claims owner selection phase))
       (= (:location write) (location (:checkpoint-location host) (:workflow/id owner)))
       (= stream ((:read-history! host) (:workflow/id owner)))
       (state/unchanged? host request selection)
       (false? @(stop-flag (:workflow/id owner)))
       (true? (consume-rewind! actor owner selection phase))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} publish! [{:keys [controller publish-rewind!] :as host}
                              {:keys [owner selection draft files request phase] :as write}]
  (try+
    (when (approved? host write)
      (let [publish! (fn [manifest data]
                       ;; An unconfirmed snapshot must leave the protected slot pending.
                       (let [readback (publish-rewind! selection phase manifest data)]
                         (when (and readback (receipt? host write)) readback)))
            result (generations/commit! controller owner selection draft files publish!)]
        (when (and result (not= (:reference selection) (:reference result))
                   (state/unchanged? host request result))
          result)))
    (catch InterruptedException _
      (.interrupt (Thread/currentThread))
      nil)
    (catch failure/nonfatal? _ nil)))

(comment ::publication-before-transfer)
