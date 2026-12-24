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
(ns ai.miniforge.llm.protocols.impl.llm-client.system-prompt
  "Delivery of a request's system prompt to a CLI backend through a file.

   Linux caps one argv string at 128 KiB (MAX_ARG_STRLEN), so a system
   prompt carried as one argument stops the CLI from starting at all. A
   backend that declares `:system-prompt-via :file` gets the prompt in a
   temp file for the length of the call instead."
  (:require
   [slingshot.slingshot :refer [try+]]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} ^:private file-prefix
  "Start of each system prompt file's name, so a file a killed call left
   in the temp directory says where it came from."
  "miniforge-system-")

(def ^{:stratum 0} ^:private file-suffix
  "Plain text: the CLI reads the file as the system prompt verbatim."
  ".txt")

(def ^{:stratum 0} ^:private capsule-temp-dir
  "Where a capsule call's system prompt file goes: the capsule's /tmp,
   where the user prompt file and each call's HOME already go."
  "/tmp/")

(defn ^{:stratum 0} file-delivery?
  "True when `backend-config` takes the system prompt from a file and
   `request` has one that no file carries yet."
  [backend-config request]
  (and (= :file (:system-prompt-via backend-config))
       (some? (:system request))
       (nil? (:system-prompt-file request))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} write-system-prompt-file!
  "Write `system` to a new temp file, owner-only (rw-------) on POSIX as
   Files/createTempFile makes it. A failed write deletes the file before
   the error propagates, since the caller never receives it to delete."
  ^java.io.File [system]
  (let [file (.toFile (java.nio.file.Files/createTempFile
                       file-prefix file-suffix
                       (make-array java.nio.file.attribute.FileAttribute 0)))]
    (try+
      (spit file system)
      file
      (catch Throwable t
        (.delete file)
        (throw t)))))

(defn ^{:stratum 1} capsule-request
  "`request` for a call that runs in a task capsule. When `file-delivery?`,
   its `:system-prompt-file` is a new path under the capsule's /tmp and
   `:capsule-files` maps that path to the prompt, for the capsule exec
   function to write there and remove (`capsule-exec`): a host file need
   not exist in the capsule, and in argv a prompt past 128 KiB stops the
   CLI from starting."
  [backend-config request]
  (if (file-delivery? backend-config request)
    (let [path (str capsule-temp-dir file-prefix (random-uuid) file-suffix)]
      (assoc request :system-prompt-file path :capsule-files {path (:system request)}))
    request))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} call-with-system-prompt
  "Call `(f request)`. When `file-delivery?`, `f` gets `request` with
   `:system-prompt-file`, the path of a file holding `(:system request)`,
   and the file is deleted when `f` returns or throws."
  [backend-config request f]
  (if-not (file-delivery? backend-config request)
    (f request)
    (let [file (write-system-prompt-file! (:system request))]
      (try+
        (f (assoc request :system-prompt-file (str file)))
        (finally
          (.delete file))))))

;------------------------------------------------------------------------------ Rich Comment
(comment
  (call-with-system-prompt {:system-prompt-via :file} {:system "You are terse."}
                           (fn [r] [(:system-prompt-file r) (slurp (:system-prompt-file r))]))
  :leave-this-here)
