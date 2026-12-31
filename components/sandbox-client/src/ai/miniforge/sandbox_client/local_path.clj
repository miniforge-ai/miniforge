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
(ns ai.miniforge.sandbox-client.local-path
  "Owner and ancestry checks shared by the local settings and socket."
  (:import
   (java.nio.file Files LinkOption Path)
   (java.nio.file.attribute PosixFilePermissions)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} protected? [^Path directory owner links]
  ;; Check actual owners from the root down. A sticky shared ancestor
  ;; protects the entry of a trusted child against replacement.
  (and (Files/isDirectory directory links)
       (or (= owner (Files/getOwner directory links))
           (zero? (Files/getAttribute directory "unix:uid" links)))
       (let [mode (Files/getAttribute directory "unix:mode" links)]
         (or (zero? (bit-and mode 8r022)) (bit-test mode 9)))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} private-directory? [^Path dir owner links]
  (and dir owner (.isAbsolute dir) (= dir (.normalize dir))
       (every? #(protected? % owner links)
               (reverse (take-while some? (iterate #(.getParent ^Path %) dir))))
       (= dir (.toRealPath dir (make-array LinkOption 0)))
       (= owner (Files/getOwner dir links))
       (= "rwx------" (PosixFilePermissions/toString (Files/getPosixFilePermissions dir links)))))

(comment (private-directory? nil nil nil))
