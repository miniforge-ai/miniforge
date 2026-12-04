;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.boundary.record-peer
  "Fixed storage entrypoint; no workload, authority, or dynamic program evaluation."
  (:require [ai.miniforge.file-durability.boundary.record-operation :as operation]
            [ai.miniforge.file-durability.boundary.record-protocol :as protocol]
            [ai.miniforge.file-durability.boundary.record-request :as request]
            [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} perform! [limit-bytes]
  ;; This barrier means JVM/BB initialization finished before the host permits record I/O.
  (protocol/ready!)
  (let [body (.readNBytes System/in (inc (request/byte-limit limit-bytes)))
        admitted (request/decode body limit-bytes)]
    (if admitted
      (do (protocol/emit! (operation/perform! admitted limit-bytes)) 0)
      (protocol/refused!))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} -main [& arguments]
  (System/exit
   (try+
     (let [limit-bytes (request/read-limit (first arguments))]
       (if (and (= 1 (count arguments)) limit-bytes)
         (perform! limit-bytes)
         (protocol/refused!)))
     (catch InterruptedException _
       (.interrupt (Thread/currentThread))
       (protocol/refused!)
       protocol/interrupted-exit)
     (catch map? _ (protocol/refused!))
     (catch Exception _ (protocol/refused!)))))

(comment protocol/refused-exit)
