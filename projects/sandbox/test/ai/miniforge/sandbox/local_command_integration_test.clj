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
(ns ai.miniforge.sandbox.local-command-integration-test
  (:require
   [ai.miniforge.sandbox-cli.main :as command]
   [ai.miniforge.sandbox-client.interface.installation :as installation]
   [ai.miniforge.sandbox-http.capabilities :as capabilities]
   [ai.miniforge.sandbox-http.connection :as connection]
   [ai.miniforge.sandbox-http.listener :as listener]
   [ai.miniforge.subprocess.interface :as proc]
   [cheshire.core :as json]
   [clojure.string :as str]
   [clojure.test :refer [deftest is]])
  (:import
   (java.io ByteArrayInputStream)
   (java.nio.file Files LinkOption)
   (java.nio.file.attribute FileAttribute PosixFilePermissions)
   (java.util.concurrent ScheduledThreadPoolExecutor)
   (java.util.concurrent.locks ReentrantLock)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} sample []
  {:schema 1 :operator (str (random-uuid)) :tenant (str (random-uuid)) :caller "operator"
   :target "local" :created-ms 1700000000000 :operator-name "Example" :tenant-name "Example"
   :target-name "Development" :profile :isolation/shared-kernel :limit 8192 :timeout-ms 3000})

(defn- ^{:stratum 0} private-file! [path content]
  (Files/createFile path (into-array FileAttribute
                                     [(PosixFilePermissions/asFileAttribute (PosixFilePermissions/fromString "rw-------"))]))
  (spit (.toFile path) content))

(defn- ^{:stratum 0} reject! [dir path input]
  (let [valid (pr-str input)]
    (doseq [bad [(str valid " {}") (str "#_{} " valid) (str valid valid) (apply str (repeat 8193 " "))
                 (pr-str (assoc input :endpoint "elsewhere")) (pr-str (assoc input :target "../local"))
                 (pr-str (assoc input :operator "")) (pr-str (assoc input :operator "1-1-1-1-1")) (pr-str (assoc input :timeout-ms 0))
                 (pr-str (assoc input :limit Long/MAX_VALUE)) (pr-str (dissoc input :tenant))]]
      (spit (.toFile path) bad)
      (is (nil? (installation/read! dir))))
    (doseq [name ["O'Connor" "R&D" "Lea \"Lee\" \\" "東京 {#_[]} ;" "A.B. + Co."]]
      (spit (.toFile path) (pr-str (assoc input :operator-name name)))
      (is (= name (get-in (installation/read! dir) [:owner :identity/principal :principal/display-name]))))
    (doseq [value ["{}" "[]" "#_1 7" ";comment\n 7" "#inst \"2026\"" (apply str (repeat 3000 "[]"))]]
      (spit (.toFile path) (str/replace valid ":timeout-ms 3000" (str ":timeout-ms " value)))
      (is (nil? (installation/read! dir))))
    (let [data (.getBytes valid "UTF-8")]
      (aset-byte data (.indexOf valid "Example") (byte -1))
      (Files/write path data (make-array java.nio.file.OpenOption 0))
      (is (nil? (installation/read! dir))))
    (spit (.toFile path) valid)
    (Files/setPosixFilePermissions path (PosixFilePermissions/fromString "rw-r-----"))
    (is (nil? (installation/read! dir)))
    (Files/setPosixFilePermissions path (PosixFilePermissions/fromString "rw-------"))))

(defn- ^{:stratum 0} check-owner! [dir]
  (let [name (System/getProperty "user.name")
        settings (installation/read! dir)]
    (try
      (System/setProperty "user.name" (str (random-uuid)))
      (is (some? settings))
      (is (= settings (installation/read! dir)))
      (finally
        (if name (System/setProperty "user.name" name) (System/clearProperty "user.name"))))))

(defn- ^{:stratum 0} execute! [dir verb]
  (command/execute! dir [verb] (ByteArrayInputStream. (byte-array 0))))

(defn- ^{:stratum 0} with-service! [dir check!]
  (let [{:keys [endpoint] :as local} (installation/read! dir)
        timer (doto (ScheduledThreadPoolExecutor. 1) (.setRemoveOnCancelPolicy true))
        offer (assoc (select-keys local [:owner :path :target]) :routes {} :profiles [(:profile local)] :current? (constantly true))
        config {:timer timer :endpoint endpoint :timeout-ms 3000 :request-limit 8192 :response-limit 8192
                :settings! #(capabilities/settings offer) :fence (ReentrantLock.)}
        serve! (fn [server]
                 (let [task (future (connection/serve-one! config (.accept server)))
                       success? (check!)]
                   (and success? (true? (deref task 5000 :stalled)))))]
    (try
      (true? (listener/run-bound! endpoint 2 serve!))
      (finally (.shutdownNow timer)))))

(def ^{:private true :stratum 0} expected
  {"apiVersion" "1.0" "sandboxEventVersion" "1.0"
   "isolationProfile" "shared-kernel" "operations" []})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} exchange! [dir secret verb]
  (let [check! (fn []
                 (let [{:keys [exit stdout]} (execute! dir verb)
                       result (get (json/parse-string stdout) "result")]
                   (is (zero? exit))
                   (is (not (str/includes? stdout secret)))
                   (if (= "doctor" verb)
                     (is (= expected result))
                     (is (= "local" (get-in result ["target" "id"]))))
                   true))]
    (is (with-service! dir check!))))

(defn- ^{:stratum 1} doctor! [jar home]
  (let [cmd ["bb" (str "-Duser.home=" home) "--config" "bb.edn" "--jar" jar "--" "doctor"]
        opts {:env {"PATH" (System/getenv "PATH") "HOME" (str home) "TMPDIR" (str home)}
              :dir home :timeout-ms 10000 :max-bytes 8192}
        {:keys [outcome exit out]} (proc/run-bounded cmd opts)]
    (and (= :exited outcome) (= 0 exit)
         (= {"outcome" "read" "result" expected} (json/parse-string out)))))

;------------------------------------------------------------------------------ Layer 2

(deftest ^{:stratum 2} test-local-command
  (let [dir (.toRealPath (Files/createTempDirectory "s" (make-array FileAttribute 0)) (make-array LinkOption 0))
        config (.resolve dir "local.edn")
        key (.resolve dir "operator.key")
        secret (apply str (repeat 64 "a"))]
    (try
      (is (zero? (:exit (execute! dir "--help"))))
      (is (zero? (:exit (execute! dir "--version"))))
      (is (= 3 (:exit (execute! dir "capabilities"))))
      (is (= 3 (:exit (execute! dir "doctor"))))
      (is (str/includes? (:stdout (execute! dir "--help")) "doctor"))
      (private-file! config "")
      (private-file! key secret)
      (reject! dir config (sample))
      (is (= 1 (:exit (execute! dir "capabilities"))))
      (check-owner! dir)
      (is (= 1 (:exit (execute! dir "doctor"))))
      (is (= 2 (:exit (command/execute! dir ["doctor" "--key" "K"] (ByteArrayInputStream. (byte-array 0))))))
      (exchange! dir secret "capabilities")
      (exchange! dir secret "doctor")
      (finally
        (doseq [file [key config dir]] (Files/deleteIfExists file))))))

(defn ^{:stratum 2} -main [jar]
  (let [attrs (make-array FileAttribute 0)
        home (.toRealPath (Files/createTempDirectory "mfs" attrs) (make-array LinkOption 0))
        dir (.resolve home ".miniforge-sandbox")
        config (.resolve dir "local.edn")
        key (.resolve dir "operator.key")
        empty-config (.resolve home "bb.edn")]
    (try
      (Files/createDirectory dir (into-array FileAttribute
                                             [(PosixFilePermissions/asFileAttribute (PosixFilePermissions/fromString "rwx------"))]))
      (private-file! config (pr-str (sample)))
      (private-file! key (apply str (repeat 64 "a")))
      (private-file! empty-config "{}")
      (when-not (with-service! dir #(doctor! jar home))
        (throw (ex-info "Packaged Sandbox doctor failed" {})))
      (finally
        (shutdown-agents)
        (doseq [file [key config dir empty-config home]] (Files/deleteIfExists file))))))

(comment (test-local-command))
