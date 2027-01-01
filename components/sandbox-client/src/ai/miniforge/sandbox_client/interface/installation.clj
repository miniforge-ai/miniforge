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
(ns ai.miniforge.sandbox-client.interface.installation
  "API surface class 1. Use the installed operator's private local settings."
  (:require
   [ai.miniforge.runtime-signing.interface :as signing]
   [ai.miniforge.sandbox-client.accepted :as accepted]
   [ai.miniforge.sandbox-client.interface.operations :as operations]
   [ai.miniforge.sandbox-client.interface.socket :as socket]
   [ai.miniforge.sandbox-client.local-path :as local-path]
   [clojure.edn :as edn]
   [clojure.string :as str]
   [malli.core :as m])
  (:import
   (java.nio.file Files LinkOption OpenOption Path)
   (java.nio.file.attribute PosixFilePermissions)
   (java.util Arrays Date)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} valid?
  (let [id [:and [:string {:min 36 :max 36}] [:fn #(= % (str (parse-uuid %)))]]
        ref [:and :string [:re #"\A[A-Za-z0-9_-]{1,256}\z"]]
        label [:and [:string {:max 256}] [:fn #(not (str/blank? %))] [:re #"\A[^\p{C}\p{Zl}\p{Zp}]+\z"]]]
    (m/validator
     [:map {:closed true}
      [:schema [:= 1]] [:tenant id] [:operator id] [:target ref] [:caller ref]
      [:created-ms [:int {:min 1 :max 253402300799999}]]
      [:tenant-name label] [:operator-name label] [:target-name label]
      [:profile [:enum :isolation/shared-kernel :isolation/dedicated-kernel]]
      [:limit [:int {:min 1 :max 8388608}]]
      [:timeout-ms [:int {:min 1 :max 30000}]]])))

(defn- ^{:stratum 0} flat-map? [text]
  ;; Outside quoted strings allow only scalar tokens and one pair of braces.
  ;; Consume whole runs without backtracking, even for a long escaped label.
  (boolean (re-matches #"\s*\{(?:[\sa-zA-Z0-9_,:/-]++|\x22(?:[^\x22\\]++|\\[\x22\\])*+\x22)*+\}\s*" text)))

(defn- ^{:stratum 0} installation [^Path dir settings]
  (let [{:keys [tenant operator caller tenant-name operator-name created-ms target target-name]} settings
        id (parse-uuid tenant)]
    {:endpoint (.resolve dir "service.sock") :path (.resolve dir "operator.key")
     :owner {:identity/caller caller
             :identity/tenant {:tenant/id id :tenant/kind :operator :tenant/display-name tenant-name
                               :tenant/created-at (Date. (long created-ms))}
             :identity/principal {:principal/id (parse-uuid operator) :principal/kind :human
                                  :principal/tenant-id id :principal/display-name operator-name}}
     :target {:id target :name target-name} :pins (select-keys settings [:target :tenant :operator])
     :limit (:limit settings) :profile (:profile settings) :timeout-ms (:timeout-ms settings)}))

(defn- ^{:stratum 0} private? [dir path]
  (let [links (into-array LinkOption [LinkOption/NOFOLLOW_LINKS])
        owner (signing/process-owner)]
    (and (local-path/private-directory? dir owner links)
         (Files/isRegularFile path links) (= 1 (Files/getAttribute path "unix:nlink" links))
         (= owner (Files/getOwner path links))
         (#{"rw-------" "r--------"} (PosixFilePermissions/toString (Files/getPosixFilePermissions path links))))))

(defn ^{:stratum 0} record-result!
  "Trusted service only. Publish a separately confirmed reset or clone
   receipt in the active private installation under its service fence.
   Never pass status, event data or a caller-supplied receipt here."
  [local receipt]
  (accepted/record-result! local receipt))

(defn ^{:stratum 0} invoke!
  "Use only with the trusted installation returned by read!. Protect its
   root and ancestors throughout the call. Remember accepted creates
   independently of subsequent status and event requests."
  [{:keys [endpoint owner timeout-ms limit] :as local} command]
  (let [client (assoc (select-keys local [:pins :profile :limit :path])
                      :enrollment owner :send! (partial socket/exchange! endpoint timeout-ms limit))]
    (accepted/invoke! operations/invoke! client command)))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} read-map [path]
  (with-open [in (Files/newInputStream path (into-array OpenOption [LinkOption/NOFOLLOW_LINKS]))]
    (let [data (.readNBytes in 8193)
          text (String. data "UTF-8")]
      ;; The local v1 format is one flat map. Exclude nesting, tags, comments,
      ;; reader macros and trailing forms before invoking the EDN reader.
      (when (and (<= (alength data) 8192) (Arrays/equals ^bytes data (.getBytes text "UTF-8")) (flat-map? text))
        (let [settings (binding [*read-eval* false] (edn/read-string text))]
          (when (valid? settings) settings))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} read!
  "Read one owner-only local.edn under the protected installation root.
   Protect ancestors and ACLs and serialize changes through the entire call.
   This selects an installation. Each request still requires fresh proof."
  [root]
  (try
    (when (and (instance? Path root) (not (.isInterrupted (Thread/currentThread))))
      (let [file (.resolve ^Path root "local.edn")]
        (when (private? root file)
          (some->> (read-map file) (installation root)))))
    (catch Exception _ nil)))

(comment (read! nil))
