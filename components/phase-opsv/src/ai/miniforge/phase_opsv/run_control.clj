;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.run-control
  "Coordinate shared admission, load-abort requests and durable grant revocation."
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.opsv-actuation.interface :as actuation]
            [ai.miniforge.phase-opsv.run-control-boundary :as boundary]
            [ai.miniforge.phase-opsv.run-control-cleanup :as cleanup]
            [ai.miniforge.phase-opsv.run-control-state :as state]
            [clojure.string :as str])
  (:import [java.time Instant]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} run? [handle] (= :run (:kind (state/record handle))))

(defn ^{:stratum 0} stopped? [handle]
  (let [run (state/record handle)]
    (or (:stopped? (actuation/mutation-status (:fence run)))
        (:stopped? (actuation/mutation-status (:fence @(:parent run)))))))

(defn ^{:stratum 0} bound-to? [handle workflow-id directory fence]
  (let [run (state/record handle)]
    (and (state/registered? run)
         (not (state/fully-stopped? run))
         (= workflow-id (:workflow-id run))
         (= directory (:authority-directory run))
         (identical? fence (:fence run)))))

(defn- ^{:stratum 0} stop-run! [now run]
  (state/close-forward! run)
  (actuation/stop-mutations! (:registration-fence run))
  (let [status (actuation/mutation-status (:fence run))
        registrations (actuation/mutation-status (:registration-fence run))
        abort (cleanup/abort! run)
        revocations (into (mapv #(cleanup/revoke! run % now) @(:grants run))
                          (cleanup/retry-abandoned! run now))
        recovering @(:recoveries run)
        outstanding (count @(:recovery-grants run))]
    {:workflow/id (:workflow-id run)
     :mutation-status status
     :recovery-in-flight recovering
     :outstanding-recovery-grants outstanding
     :abort-requested? (true? abort)
     :abort-failure (when (anomaly/any-anomaly? abort) abort)
     :grant-revocations revocations
     :cleanup-confirmed? (and (zero? recovering) (zero? outstanding)
                              (zero? (:in-flight registrations))
                              (true? abort) (every? #(or (:revoked? %) (:absent? %)) revocations))}))

(defn ^{:stratum 0} register-control! [supervisor workflow-id directory request-abort! ownership]
  (if-not (and (= :supervisor (:kind (state/record supervisor)))
               (uuid? workflow-id) (string? directory) (not (str/blank? directory))
               (fn? request-abort!))
    (boundary/failure :invalid-input :invalid-registration)
    (if-let [handle (state/register! supervisor workflow-id directory request-abort! ownership)]
      (state/registration handle)
      (boundary/failure :conflict :registration-refused))))

(defn- ^{:stratum 0} locally-settled? [report]
  (and (zero? (get-in report [:mutation-status :in-flight]))
       (zero? (:recovery-in-flight report))
       (zero? (:outstanding-recovery-grants report))))

(defn ^{:stratum 0} track-recovery! [handle operation]
  ;; Not permission: the caller must still verify independent exact recovery authority.
  (if-not (fn? operation)
    (boundary/failure :invalid-input :invalid-recovery-operation)
    (if-let [counter (state/begin-recovery! handle)]
      (try (operation) (finally (swap! counter dec)))
      (boundary/failure :unavailable :inactive-recovery-run))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} retry-stopped-grant!
  "After releasing admission, finish any revocation that lost to that lock.
   Only registered forward grants participate, never independent recovery."
  [handle id clock]
  (when-let [run (state/record handle)]
    (when (and (:grants run) (contains? @(:grants run) id) (stopped? handle))
      (boundary/call-with-exception-handling #(cleanup/revoke! run id (clock))))))

(defn ^{:stratum 1} register! [supervisor workflow-id directory request-abort!]
  (register-control! supervisor workflow-id directory request-abort! :authority/unbound))

(defn ^{:stratum 1} stop-child! [handle now]
  (stop-run! now (state/record handle)))

(defn ^{:stratum 1} at-boundary! [handle operation]
  (if (and (run? handle) (fn? operation))
    (let [run (state/record handle)]
      (actuation/at-mutation-boundary! (:fence @(:parent run))
                                       #(actuation/at-mutation-boundary! (:fence run) operation)))
    (boundary/failure :invalid-input :invalid-run)))

(defn ^{:stratum 1} track-grant! [handle issued now]
  (let [run (state/record handle)]
    (swap! (:grants run) conj (:grant/id issued))
    (if-not (stopped? handle)
      issued
      (let [result (cleanup/revoke! run (:grant/id issued) now)]
        (if (anomaly/any-anomaly? result) result
            (assoc-in (boundary/failure :unavailable :stopped) [:anomaly/data :opsv/stopped?] true))))))

(defn ^{:stratum 1} stop! [supervisor now]
  (if (and (= :supervisor (:kind (state/record supervisor))) (instance? Instant now))
    (let [runs (state/stop-snapshot! supervisor)
          _ (doseq [run runs] (actuation/stop-mutations! (:fence run)))
          reports (mapv (partial stop-run! now) runs)]
      {:stopped? true :runs reports :cleanup-confirmed? (every? :cleanup-confirmed? reports)
       :effects-settled? (every? locally-settled? reports)})
    (boundary/failure :invalid-input :invalid-stop)))

(defn ^{:stratum 1} retire! [handle now]
  (if-not (and (run? handle) (instance? Instant now))
    (boundary/failure :invalid-input :invalid-run)
    (let [report (stop-run! now (state/record handle))
          retired? (and (:cleanup-confirmed? report) (locally-settled? report)
                        (state/forget-idle! handle))]
      (assoc report :retired? retired?))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} at-registration-boundary! [handle operation]
  (at-boundary! handle
                #(actuation/at-mutation-boundary! (:registration-fence (state/record handle)) operation)))
