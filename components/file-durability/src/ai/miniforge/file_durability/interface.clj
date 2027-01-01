;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.file-durability.interface
  "API surface class 1: trusted-process filesystem primitives using caller-owned Files.
   Writes return Files, resolution returns Paths, qualification returns owned handles.
   Failures return anomalies and must propagate; native defaults are not protection proof.
   Stores own path authorization, publication atomicity, and record identity.
   Complete writes force file contents; publication needs a subsequent confirm!."
  (:require [ai.miniforge.file-durability.boundary :as boundary]
            [ai.miniforge.file-durability.core :as core]
            [ai.miniforge.file-durability.record-call-spec :as record-call]
            [ai.miniforge.file-durability.spec :as spec]
            [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} RecordOperationBudget
  "Closed byte, optional startup, operation and cleanup bounds for operate-record!."
  record-call/Budget)

(defn ^{:stratum 0} operate-record!
  "Perform one fixed opaque record operation through a live qualified root.
   Supply explicit byte, operation-time and cleanup-time bounds. Optional
   :record/startup-timeout-ms separately bounds launch through verified readiness;
   otherwise startup consumes the operation budget. Returns a closed
   record reply (including busy/refused), or an anomaly. Protocol failure or timeout
   never proves that no write happened; do not blindly retry uncertain effects.
   The host owns the root lifetime and must not release it during an operation."
  [root request budget]
  (if (m/validate record-call/Arguments [root request budget])
    (core/operate-record! root request budget)
    (boundary/invalid-input :record-operation)))

(def ^{:stratum 0} LaunchRecordCount
  "One to four serial record operations covered by one launch ticket."
  record-call/LaunchRecordCount)

(def ^{:stratum 0} LaunchStopFlag
  "One host-owned boolean ref per run. Once stopped, never reset it for a new attempt."
  record-call/LaunchStopFlag)

(defn ^{:stratum 0} with-current-record!
  "Queue a guarded read with the host's shared per-run stop ref. The trusted
   prepare! checks current authority and returns a zero-argument synchronous
   handoff or an anomaly. The trusted adapter can include :launch/record-count
   in the budget for a composite turn. It scales only the single ticket deadline
   from issue (default one operation). Never wait for a provider response here.
   Call outside transactions and agent actions. Keep the root live until cleanup;
   an uncertain result does not establish non-submission."
  [root id budget stopped? prepare!]
  (if (m/validate record-call/GuardArguments [root id budget stopped? prepare!])
    (core/with-current-record! root id budget stopped? prepare!)
    (boundary/invalid-input :guard-record)))

(defn ^{:stratum 0} prepare-protected-directory!
  "Return a resolved Path or anomaly. New POSIX directories are 0700; refuse
   unsafe owners or writable ancestry without chmod. Native providers retain
   their defaults; this does not establish their isolation or ACL protection."
  [directory]
  (if (m/validate spec/DirectoryFile directory)
    (core/prepare-protected-directory! directory)
    (boundary/invalid-input :prepare-directory)))

(defn ^{:stratum 0} resolve-protected-directory
  "Resolve an existing directory under the same protection policy, without creation."
  [directory]
  (if (m/validate spec/DirectoryFile directory)
    (core/resolve-protected-directory directory)
    (boundary/invalid-input :resolve-directory)))

(defn ^{:stratum 0} private-directory!
  "Check an existing absolute POSIX directory against a trusted OS principal.
   Require a private leaf and protected ancestry without links. Check macOS
   ACLs along the path. Return the Path or an anomaly. Do not create or chmod."
  [directory principal]
  (if (and (m/validate spec/DirectoryFile directory) (instance? java.nio.file.attribute.UserPrincipal principal))
    (core/private-directory! directory principal)
    (boundary/invalid-input :resolve-directory)))

(defn ^{:stratum 0} filesystem-profile
  "Return :posix, :native-defaults, or anomaly; native defaults are not protection proof."
  [file]
  (if (m/validate spec/DirectoryFile file)
    (core/filesystem-profile file)
    (boundary/invalid-input :filesystem-profile)))

(defn ^{:stratum 0} verify-publication!
  "Probe a protected, existing POSIX root for forced create-only and atomic replacement.
   On macOS, refuse ACLs granting additional permissions on the resolved path.
   Returns :publication-verified or an anomaly. Does not establish backend
   persistence or interoperability with another process."
  [root]
  (if (m/validate spec/DirectoryFile root)
    (core/verify-publication! root)
    (boundary/invalid-input :verify-publication)))

(defn ^{:stratum 0} qualify-local-root!
  "Return an opaque, process-local root or an anomaly. Call from trusted host
   configuration with the other installed runtime and its absolute classpath.
   Caller supplies finite pin, lock and probe limits and must release the handle after use.
   The proof runs in a child process bound to the pinned directory's identity.
   The host must separately establish persistence of the configured store."
  [root profile peer limits]
  (if (m/validate spec/QualificationArguments [root profile peer limits])
    (core/qualify-local-root! root profile peer limits)
    (boundary/invalid-input :qualify-local-root)))

(defn ^{:stratum 0} release-qualified-root!
  "Close the native inode pin idempotently; return :qualified-root-released or anomaly.
   Released handles cannot resolve. The host must not release a handle still in use."
  [root]
  (if (m/validate spec/QualifiedRoot root)
    (core/release-qualified-root! root)
    (boundary/invalid-input :release-qualified-root)))

(defn ^{:stratum 0} resolve-qualified-root
  "Return the unchanged protected root as a Path, or an anomaly."
  [root]
  (if (m/validate spec/QualifiedRoot root)
    (core/resolve-qualified-root root)
    (boundary/invalid-input :resolve-qualified-root)))

(defn ^{:stratum 0} file-protection
  "Return boolean or anomaly: existing regular file, trusted owner, no non-owner writes; no-follow POSIX attributes."
  [file]
  (if (m/validate spec/DirectoryFile file)
    (core/file-protection file)
    (boundary/invalid-input :file-protection)))

(defn ^{:stratum 0} write-new-text!
  "Create and force a new UTF-8 file without replacing existing files or links."
  [file text]
  (if (m/validate spec/TextWrite [file text])
    (core/write-new-text! file text)
    (boundary/invalid-input :write-new)))

(defn ^{:stratum 0} verify-runtime-locks!
  "Return :runtime-locks-verified or an anomaly for an existing canonical POSIX root.
   Trusted host configuration supplies an opposite installed runtime, absolute
   classpath and finite :lock/timeout-ms, :lock/poll-interval-ms, :lock/exit-timeout-ms.
   Proof waits share a host deadline; cleanup has its own :lock/exit-timeout-ms budget.
   Unconfirmed termination retains private scratch and returns an anomaly.
   This disposable native proof does not qualify backend persistence or authorize effects."
  [root peer limits]
  (if (m/validate spec/RuntimeLockArguments [root peer limits])
    (core/verify-runtime-locks! root peer limits)
    (boundary/invalid-input :verify-runtime-locks)))

(defn ^{:stratum 0} verify-attached-directory
  "Return a canonical protected direct child on the parent's device, or refuse.
   The caller must already have established qualification of the parent store."
  [parent child]
  (if (m/validate spec/AttachedDirectoryArguments [parent child])
    (core/verify-attached-directory parent child)
    (boundary/invalid-input :verify-attached-directory)))

(defn ^{:stratum 0} write-temporary-bytes!
  "Fill and force an existing fresh temporary file without following a final symlink."
  [file bytes]
  (if (m/validate spec/ByteWrite [file bytes])
    (core/write-temporary-bytes! file bytes)
    (boundary/invalid-input :write-temporary)))

(defn ^{:stratum 0} publish-bytes!
  "Force temporary bytes, invoke publish! once, then force the held file and
   destination ancestry. publish! returns the destination java.io.File after
   applying permissions and atomic rename. The caller owns paths and cleanup.
   Holding the writable channel permits publication with read-only permissions."
  [file bytes publish!]
  (if (m/validate spec/PublicationWrite [file bytes publish!])
    (core/publish-bytes! file bytes publish!)
    (boundary/invalid-input :publish)))

(defn ^{:stratum 0} sync-ancestry!
  "Force directory entries from the supplied directory through its ancestors."
  [directory]
  (if (m/validate spec/File directory)
    (core/sync-ancestry! directory)
    (boundary/invalid-input :sync-ancestry)))

(defn ^{:stratum 0} confirm!
  "Force the published file and all ancestor directory entries before acknowledging."
  [file]
  (if (m/validate spec/File file)
    (core/confirm! file)
    (boundary/invalid-input :confirm)))

(comment
  (verify-runtime-locks! nil nil nil)
  (verify-attached-directory nil nil))
