;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
(ns ai.miniforge.agent-environment.revocation-process-fixture
  "Own and reap only the local child processes created for revocation tests."
  (:require [ai.miniforge.execution-grant.interface :as grant])
  (:import [java.util.concurrent TimeUnit]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0 :private true} stop-seconds 5)

(defn ^{:stratum 0} workload []
  ;; cat stays alive on the parent's open stdin without calling the controller.
  (.start (ProcessBuilder. ^java.util.List ["/bin/cat"])))

(defn ^{:stratum 0} address [environment]
  ((juxt :environment/namespace :environment/uid) environment))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} exited? [^Process child]
  (.waitFor child stop-seconds TimeUnit/SECONDS))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} retire! [^Process child]
  (.destroyForcibly child)
  (exited? child))

(defn ^{:stratum 2} stop! [dir id children stop! observed provider target]
  (when-let [^Process child (get children [(:target/namespace target) (:target/uid target)])]
    (swap! observed conj [(:target/uid target) (:grant/revoked-at (grant/current dir id)) (.isAlive child)])
    (.destroy child)
    (when-not (exited? child)
      (throw (ex-info "Test workload did not terminate" {}))))
  (stop! provider target))

(comment (address {}))
