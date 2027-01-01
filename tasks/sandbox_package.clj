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
(ns sandbox-package
  "Build the standalone Babashka client in a trusted checkout."
  (:require
   [ai.miniforge.bb-proc.interface :as proc]
   [babashka.fs :as fs]
   [cheshire.core :as json]
   [clojure.string :as str]
   [jar-slim :as slim]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} artifact [version]
  (let [candidate (when (and (string? version) (<= (count version) 64)) version)
        [_ date] (when candidate (re-matches #"([0-9]{4}\.[0-9]{2}\.[0-9]{2})\.[1-9][0-9]*" candidate))
        released? (when date
                    (try
                      (java.time.LocalDate/parse (str/replace date "." "-"))
                      (catch java.time.format.DateTimeParseException _ nil)))]
    (when (or (= "0.1.0-dev" candidate) released?)
      (str "miniforge-sandbox-client-" candidate ".jar"))))

(defn- ^{:stratum 0} invoke! [directory expected & args]
  (let [env (dissoc (into {} (System/getenv)) "BABASHKA_CLASSPATH" "BABASHKA_PRELOADS" "BABASHKA_EDN" "CLASSPATH")
        {:keys [exit out]} (apply proc/sh {:dir (str directory) :env env :err :inherit} args)]
    (when-not (= expected exit)
      (throw (ex-info "Sandbox client build command failed" {:command (first args) :exit exit})))
    (str/trim out)))

(defn ^{:stratum 0} client-only? [entries]
  (and (every? entries ["ai/miniforge/sandbox_cli/main.clj"
                        "ai/miniforge/sandbox_client/interface.clj"
                        "ai/miniforge/sandbox_cli/version.txt"])
       (every? #{"anomaly" "caller_identity" "config" "conformance" "content_hash"
                 "file_durability" "identity_federation" "ledger_store" "messages"
                 "resource_cleanup" "runtime_signing" "sandbox_cli" "sandbox_client"
                 "sandbox_lifecycle" "tenancy"}
               (keep #(second (re-find #"^ai/miniforge/([^/]+)" %)) entries))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} bundle! [config jar]
  (let [dir "projects/sandbox"
        cp (invoke! dir 0 (proc/clojure-command) "-Srepro" "-Spath" "-A:client-build")]
    (invoke! dir 0 "bb" "--config" config "uberjar" (str jar) "-cp" cp "-m" "ai.miniforge.sandbox-cli.main")
    (slim/slim-jar! (str jar))))

(defn- ^{:stratum 1} verify! [dir config jar version]
  (with-open [archive (java.util.zip.ZipFile. (str jar))]
    (when-not (client-only? (into #{} (map #(.getName %) (enumeration-seq (.entries archive)))))
      (throw (ex-info "Unexpected Sandbox client contents" {}))))
  (let [run! (fn [exit arg]
               (json/parse-string
                (invoke! dir exit "bb" (str "-Duser.home=" dir) "--config" config "--jar" (str jar) "--" arg)))]
    (when-not (and (= {"outcome" "read" "result" {"version" version}} (run! 0 "--version"))
                   (= "configuration" (get-in (run! 3 "doctor") ["error" "code"])))
      (throw (ex-info "Sandbox client smoke test failed" {})))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} build!
  ([] (build! false))
  ([enrolled?]
   (let [version (str/trim (slurp "bases/sandbox-cli/resources/ai/miniforge/sandbox_cli/version.txt"))
         filename (or (artifact version) (throw (ex-info "Invalid Sandbox client version" {})))
         dist (fs/absolutize "dist")]
     (fs/create-dirs dist)
     (fs/with-temp-dir [dir {:dir dist :prefix ".sandbox-"}]
       (let [config (str (fs/path dir "bb.edn"))
             jar (fs/path dir filename)]
         (spit config "{}")
         (bundle! config jar)
         (verify! dir config jar version)
         (when enrolled?
           (invoke! "projects/sandbox" 0 (proc/clojure-command) "-Srepro" "-M:integration" "-m"
                    "ai.miniforge.sandbox.local-command-integration-test" (str jar)))
         (fs/move jar (fs/path dist filename) {:replace-existing true :atomic-move true})
         (println (str "dist/" filename)))))))

(comment (artifact "0.1.0-dev"))
