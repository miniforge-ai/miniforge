;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.artifact.accepted
  "Require current authority and a confirmed acceptance of the retained record."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.artifact.accepted-binding :as binding]
            [ai.miniforge.artifact.candidate :as candidate]
            [ai.miniforge.artifact.interface :as artifact]
            [ai.miniforge.artifact.publication-boundary :as boundary]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} called [id f value]
  (boundary/call-with-exception-handling id :unavailable :candidate/access-unavailable #(f value)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} authorized! [authorize! request]
  (let [id (:artifact/id request)]
    (anomaly/let-ok [permit (called id authorize! request)]
      (if (and (m/validate binding/Permit permit) (= request (:access/request permit)))
        permit
        (candidate/denied id)))))

(defn- ^{:stratum 1} accepted! [read-acceptance! binding]
  (let [id (:artifact/id binding)]
    (anomaly/let-ok [answer (called id read-acceptance! binding)]
      (if (binding/confirmed-proof? binding answer)
        (:acceptance/proof answer)
        (candidate/denied id)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} read! [target {:keys [authorize! read-acceptance!]} request]
  (anomaly/let-ok [permit (authorized! authorize! request)
                   artifact (artifact/inspect-candidate target (binding/inspection-access request permit))
                   digest (artifact/content-digest artifact)
                   proof (accepted! read-acceptance! (binding/acceptance-binding request permit digest))
                   current (authorized! authorize! request)]
    (if (binding/still-permitted? request (:artifact/content artifact) permit current)
      {:accepted/artifact artifact :accepted/proof proof :accepted/candidate-hash digest}
      (candidate/denied (:artifact/id request)))))
