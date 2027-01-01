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
(ns ai.miniforge.agent-environment-kubernetes.boundary.transport
  "One self-contained transport for the lifetime of a guarded acquisition."
  (:require
   [ai.miniforge.agent-environment-kubernetes.cluster :as cluster]
   [ai.miniforge.file-durability.interface :as durability]
   [ai.miniforge.resource-cleanup.interface :as cleanup]
   [cheshire.core :as json]
   [clojure.string :as str])
  (:import
   (java.nio.file Files OpenOption Path StandardOpenOption)
   (java.nio.file.attribute FileAttribute PosixFilePermissions)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} fixed? [{:keys [clusters contexts users]} context]
  (let [{:keys [server certificate-authority-data insecure-skip-tls-verify] :as connection} (:cluster (first clusters))
        selected (:context (first contexts))
        {:keys [token username client-certificate-data client-key-data] :as user} (:user (first users))
        present? #(and (string? %) (not (str/blank? %)))]
    (and (= 1 (count contexts) (count clusters) (count users))
         (= context (:name (first contexts))) (= (:cluster selected) (:name (first clusters)))
         (= (:user selected) (:name (first users)))
         (string? server) (str/starts-with? server "https://")
         (not insecure-skip-tls-verify) (not (str/blank? certificate-authority-data))
         (not (contains? connection :certificate-authority))
         (map? user)
         (if (or (contains? user :client-certificate-data) (contains? user :client-key-data))
           (and (present? client-certificate-data) (present? client-key-data))
           (or (present? token) (present? username)))
         (not-any? #(contains? user %) [:tokenFile :exec :auth-provider :client-certificate :client-key]))))

(defn- ^{:stratum 0} protected? [^Path directory]
  (and (instance? Path directory) (.isAbsolute directory)
       (= directory (durability/resolve-protected-directory (.toFile directory)))
       (= :posix (durability/filesystem-profile (.toFile directory)))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} invoke! [runner body ^Path directory settings args stdin]
  (when (protected? directory)
    (let [mode (PosixFilePermissions/asFileAttribute (PosixFilePermissions/fromString "rw-------"))
          file (Files/createTempFile directory "mfs-transport-" ".json" (into-array FileAttribute [mode]))
          result (volatile! nil)]
      (cleanup/finish!
       #(do (Files/write file ^bytes body (into-array OpenOption [StandardOpenOption/WRITE]))
            (vreset! result (runner (assoc settings :kubernetes/kubeconfig (str file) :kubernetes/disable-kuberc? true) args stdin)))
       #(Files/deleteIfExists file))
      @result)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} freeze [{:keys [runner settings] :as runtime} directory]
  (let [args ["config" "view" "--minify" "--flatten" "--raw" "-o" "json"]
        config (when (protected? directory)
                 (cluster/parsed (runner (assoc settings :kubernetes/disable-kuberc? true) args nil)))]
    (when (fixed? config (:kubernetes/context settings))
      (assoc runtime :runner (partial invoke! runner (.getBytes ^String (json/generate-string config) "UTF-8") directory)))))

(comment (fixed? {} "local"))
