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
(ns ai.miniforge.identity-federation.local
  "Bind the enrolled operator to a dedicated, owner-only POSIX credential."
  (:require
   [ai.miniforge.anomaly.interface :as anomaly]
   [ai.miniforge.caller-identity.interface :as caller]
   [ai.miniforge.runtime-signing.interface :as signing]
   [slingshot.slingshot :refer [try+]])
  (:import
   (java.io IOException)
   (java.nio.charset StandardCharsets)
   (java.nio.file Files LinkOption OpenOption Path)
   (java.nio.file.attribute PosixFilePermissions)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} private-key [^Path path]
  (try+
    (let [links (into-array LinkOption [LinkOption/NOFOLLOW_LINKS])
          directory (.getParent path)
          current (signing/process-owner)
          owner? #(= current (Files/getOwner % links))
          mode #(PosixFilePermissions/toString (Files/getPosixFilePermissions % links))
          key-size 64] ; caller-identity uses exactly 32 bytes in lower-case hex
      (when (and directory (.isAbsolute path) (Files/isDirectory directory links) (Files/isRegularFile path links)
                 (owner? directory) (owner? path) (= 1 (Files/getAttribute path "unix:nlink" links))
                 (= "rwx------" (mode directory)) (#{"rw-------" "r--------"} (mode path)))
        (with-open [stream (Files/newInputStream path (into-array OpenOption [LinkOption/NOFOLLOW_LINKS]))]
          (let [key (String. (.readNBytes stream (inc key-size)) StandardCharsets/US_ASCII)]
            (when (= key-size (count key)) key)))))
    (catch IOException _ nil)
    (catch SecurityException _ nil)
    (catch UnsupportedOperationException _ nil)))

(defn- ^{:stratum 0} directory [{:identity/keys [tenant principal caller]} key]
  (let [id (:principal/id principal)]
    {:directory/tenants {(:tenant/id tenant) tenant}
     :directory/members {id {:member/principal principal :member/own-runs #{}
                             :member/tenant-runs #{} :member/workflows #{}}}
     :directory/callers {caller #{id}} :directory/signing-keys {caller key}}))

(defn- ^{:stratum 0} plain-map [value]
  ;; A sorted map can reject keyword lookups or collapse distinct keys.
  (when (and (map? value) (not (record? value)))
    (let [copy (into {} value)]
      (when (= (count value) (count copy)) copy))))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} authenticate [owner path material]
  (when (and (instance? Path path)
             (= :operator (get-in owner [:identity/tenant :tenant/kind]))
             (= :human (get-in owner [:identity/principal :principal/kind])))
    (when-let [fields (plain-map material)]
      (when-let [request (plain-map (:material/request fields))]
        (when-let [key (private-key path)]
          (anomaly/let-ok [adapter (caller/signed-reference-adapter (directory owner key))]
            (caller/authenticate adapter (assoc fields :material/request request))))))))

(defn- ^{:stratum 1} checked-signature [owner key material]
  (let [adapter (caller/signed-reference-adapter (directory owner key))
        signature (when-not (anomaly/anomaly? adapter)
                    (caller/request-signature key material))
        verified (when (string? signature)
                   (caller/authenticate adapter (assoc material :material/signature signature)))]
    (when (and (not (anomaly/anomaly? verified)) (= owner verified))
      signature)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} sign [owner path material]
  (when-let [key (and (instance? Path path)
                      (= :operator (get-in owner [:identity/tenant :tenant/kind]))
                      (= :human (get-in owner [:identity/principal :principal/kind]))
                      (private-key path))]
    (checked-signature owner key material)))
