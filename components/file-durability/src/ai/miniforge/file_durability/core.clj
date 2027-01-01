;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.core
  (:require [ai.miniforge.anomaly.interface :as anomaly]
            [ai.miniforge.file-durability.boundary :as boundary]
            [ai.miniforge.file-durability.boundary.attached-directory :as attached]
            [ai.miniforge.file-durability.boundary.directory-lease :as lease]
            [ai.miniforge.file-durability.boundary.launch-coordinator :as coordinator]
            [ai.miniforge.file-durability.boundary.launch-ticket :as ticket]
            [ai.miniforge.file-durability.io :as file-io]
            [ai.miniforge.file-durability.boundary.directory-policy :as directory-policy]
            [ai.miniforge.file-durability.boundary.protected-directory :as directory]
            [ai.miniforge.file-durability.boundary.runtime-locks :as locks]
            [ai.miniforge.file-durability.boundary.publication-probe :as publication-probe]
            [ai.miniforge.file-durability.boundary.qualified-root :as qualified-root]
            [ai.miniforge.file-durability.boundary.record-call :as record-call]
            [ai.miniforge.file-durability.boundary.record-guard :as guard]
            [ai.miniforge.file-durability.boundary.root-qualification :as qualification]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} operate-record! [root request budget]
  (boundary/call-with-exception-handling :record-operation nil
                                         (partial record-call/operate! root request budget) identity))

(defn- ^{:stratum 0} handoff! [turn start!]
  (cond
    (not (fn? start!)) (boundary/invalid-input :guard-record)
    (ticket/claim! turn) (start!)
    :else (boundary/launch-failure (:id turn) :withdrawn)))

(defn ^{:stratum 0} prepare-protected-directory! [file]
  (boundary/call-with-exception-handling :prepare-directory file (partial directory/prepare! file) identity))

(defn ^{:stratum 0} resolve-protected-directory [file]
  (boundary/call-with-exception-handling :resolve-directory file (partial directory/existing! file) identity))

(defn ^{:stratum 0} private-directory! [file principal]
  (boundary/call-with-exception-handling :resolve-directory file (partial directory/private-for! file principal) identity))

(defn ^{:stratum 0} filesystem-profile [file]
  (boundary/call-with-exception-handling :filesystem-profile file (partial directory-policy/filesystem-profile file) identity))

(defn ^{:stratum 0} verify-publication! [root]
  (boundary/call-with-exception-handling :verify-publication root
                                         #(publication-probe/check! (directory/existing! root)) identity))

(defn ^{:stratum 0} qualify-local-root! [root profile peer limits]
  (boundary/call-with-exception-handling :qualify-local-root root
                                         (partial qualification/qualify! root profile peer limits) identity))

(defn ^{:stratum 0} release-qualified-root! [root]
  (boundary/call-with-exception-handling :release-qualified-root nil
                                         (partial lease/release! root) (constantly :qualified-root-released)))

(defn ^{:stratum 0} resolve-qualified-root [root]
  (boundary/call-with-exception-handling :resolve-qualified-root nil
                                         (partial qualified-root/resolve-root root) identity))

(defn ^{:stratum 0} verify-runtime-locks! [root peer limits]
  (boundary/call-with-exception-handling :verify-runtime-locks root
                                         (partial locks/verify! root peer limits) identity))

(defn ^{:stratum 0} verify-attached-directory [parent child]
  (boundary/call-with-exception-handling :verify-attached-directory child
                                         (partial attached/check! parent child) identity))

(defn ^{:stratum 0} file-protection [file]
  (boundary/call-with-exception-handling :file-protection file (partial directory-policy/protected-regular-file? file) identity))

(defn ^{:stratum 0} write-new-text! [file encoded]
  (boundary/call-with-exception-handling :write-new file
                                         (partial file-io/write-new-text! file encoded)))

(defn ^{:stratum 0} write-temporary-bytes! [file bytes]
  (boundary/call-with-exception-handling :write-temporary file
                                         (partial file-io/write-temporary-bytes! file bytes)))

(defn ^{:stratum 0} sync-ancestry! [directory]
  (boundary/call-with-exception-handling :sync-ancestry directory
                                         (partial file-io/sync-ancestry! directory)))

(defn ^{:stratum 0} confirm! [file]
  (boundary/call-with-exception-handling :confirm file (partial file-io/confirm! file)))

(defn ^{:stratum 0} publish-bytes! [file bytes publish!]
  (boundary/call-with-exception-handling
   :publish file (partial file-io/publish-bytes! file bytes publish!) identity))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} launch! [root id budget prepare! turn]
  (let [guarded (partial guard/guard! root id budget prepare! (partial handoff! turn))
        result (boundary/call-with-exception-handling :guard-record id guarded identity)]
    (if (and (anomaly/anomaly? result) (= :claimed @(:phase turn)))
      (assoc-in result [:anomaly/data :launch/outcome] :uncertain)
      result)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} with-current-record! [root id budget stopped? prepare!]
  (let [turn (ticket/issue id stopped? budget)]
    (coordinator/submit! turn (partial launch! root id (dissoc budget :launch/record-count) prepare!))))

(comment
  ::durability-boundary)
