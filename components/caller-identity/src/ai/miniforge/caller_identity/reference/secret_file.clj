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
(ns ai.miniforge.caller-identity.reference.secret-file
  "Reading a directory file that holds signing keys. A file whose permissions grant
   anything to group or others is refused before it is read, as ssh refuses a private
   key others can read. Which user owns it is not checked, and the check reads the path
   before the file is opened, so the directory holding it must be writable only by the
   service's user. On Kubernetes, mount it from a Secret with `defaultMode` 0400."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.caller-identity.reference.directory :as directory]
   [ai.miniforge.caller-identity.refusal :as refusal]
   [clojure.java.io :as io]
   [slingshot.slingshot :refer [throw+ try+]])
  (:import
   [java.nio.file Files LinkOption]
   [java.nio.file.attribute PosixFilePermission]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} exposed
  "The permissions anyone but its owner has on the file at `path`, by name, following
   links; else unreadable-directory when they cannot be read, as on a file system
   without POSIX permissions."
  [path]
  (try+
   (let [held (Files/getPosixFilePermissions (.toPath (io/file path)) (make-array LinkOption 0))
         owner #{PosixFilePermission/OWNER_READ PosixFilePermission/OWNER_WRITE PosixFilePermission/OWNER_EXECUTE}]
     (vec (sort (map str (remove owner held)))))
   (catch Error _ (throw+))
   (catch Object _
     (refusal/refusal :invalid-input :anomalies.caller-identity/unreadable-directory {:path (str path)}))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} owner-only
  "Nil when only its owner may use the file at `path`; else exposed-directory, naming the
   other permissions it grants, or unreadable-directory."
  [path]
  (anomaly/let-ok [others (exposed path)]
    (when (seq others)
      (refusal/refusal :invalid-input :anomalies.caller-identity/exposed-directory
                       {:path (str path) :permissions others}))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} read-edn
  "The directory in the EDN file at `path`, once its permissions pass `owner-only`. A
   file that does not read is refused without the reader's message, which can quote
   the text it stopped at, a key included."
  [path]
  (anomaly/let-ok [_ (owner-only path)]
    (let [found (directory/read-edn path)]
      (if (anomaly/anomaly? found) (update found :anomaly/data dissoc :message) found))))

(comment
  (exposed "directory.edn")
  (read-edn "directory.edn"))
