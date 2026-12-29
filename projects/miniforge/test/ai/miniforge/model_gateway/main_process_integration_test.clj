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
(ns ai.miniforge.model-gateway.main-process-integration-test
  "Runs the gateway program as its sidecar does, `bb -cp <program dir> -m
   ai.miniforge.model-gateway.main <config.edn>` over the files
   `program-files` lists, and stops it as the runtime does, with SIGTERM,
   while a request is in flight, or lets its lifetime end it. Only these
   tests run `-main` and its shutdown hook. Each starts a babashka process
   and takes 70 to 400 ms, so they run with the project's tests
   (`bb test:integration`)."
  (:require
   [ai.miniforge.model-gateway.interface :as gateway]
   [ai.miniforge.model-gateway.request-test :as fixture]
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.test :refer [deftest is testing]]
   [org.httpkit.client :as http])
  (:import
   (java.io File)
   (java.net InetAddress ServerSocket)
   (java.util.concurrent TimeUnit)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:stratum 0} value
  "A fake provider key, long enough for the redactor."
  "FAKE-provider-key-FAKE-provider-key")

(defn- ^{:stratum 0} temp-dir []
  (doto (File/createTempFile "model-gateway-process" "")
    (.delete)
    (.mkdirs)))

(defn- ^{:stratum 0} free-port []
  (with-open [socket (ServerSocket. 0)]
    (.getLocalPort socket)))

(defn- ^{:stratum 0} program-dir!
  "Copies each file `program-files` lists from the classpath into `dir`, as
   the executor copies them into the sidecar, and returns `dir`."
  [^File dir]
  (doseq [path gateway/program-files]
    (let [target (io/file dir path)]
      (io/make-parents target)
      (with-open [in (io/input-stream (io/resource path))]
        (io/copy in target))))
  dir)

(defn- ^{:stratum 0} silent-upstream
  "A listener on 127.0.0.1 that accepts one connection and never answers,
   so a relay to it waits for the response headers. `:reached` is
   delivered when the relay connects."
  []
  (let [server  (ServerSocket. 0 1 (InetAddress/getByName "127.0.0.1"))
        reached (promise)
        held    (atom nil)]
    (future
      (try (reset! held (.accept server))
           (deliver reached true)
           (catch Exception _ nil)))
    {:server server :reached reached :held held}))

(defn- ^{:stratum 0} start-gateway!
  "Starts babashka on the program in `program` with the config at
   `config`, its stderr going to `err`. Each stdout line is read as EDN
   into `:lines`, and `:ready` is delivered at the ready line. `:reader`
   ends when stdout closes."
  [^File program ^File config ^File err]
  (let [process (.start (doto (ProcessBuilder. ^java.util.List
                               ["bb" "-cp" (str program) "-m" "ai.miniforge.model-gateway.main"
                                (str config)])
                          (.redirectError err)))
        lines   (atom [])
        ready   (promise)
        reader  (future
                  (with-open [r (io/reader (.getInputStream process))]
                    (doseq [line (line-seq r)]
                      (let [entry (edn/read-string line)]
                        (swap! lines conj entry)
                        (when (:model-gateway/ready entry) (deliver ready true))))))]
    {:process process :lines lines :ready ready :reader reader}))

(defn- ^{:stratum 0} delete-tree! [^File f]
  (doseq [child (reverse (file-seq f))]
    (.delete ^File child)))

(defn- ^{:stratum 0} gateway-config
  "The gateway's config for a gateway on `port` that relays to `upstream`,
   reads its secret from `secret` and ends after `lifetime-ms`."
  [^File secret upstream port lifetime-ms]
  {:declaration         (assoc fixture/declaration :stream-interrupted
                               {:event "error" :data {:type "error" :error {:type "api_error"}}})
   :upstream            upstream
   :port                port
   :max-body            4096
   :max-event           4096
   :drain-ms            5000
   :lifetime-ms         lifetime-ms
   :response-timeout-ms 60000
   :secret-file         (str secret)
   :secret-wait-ms      10000})

;------------------------------------------------------------------------------ Layer 1

(deftest ^{:stratum 1} test-sigterm-writes-the-in-flight-request-line-before-the-drained-line
  (testing "given a running gateway whose one request waits on a silent upstream → SIGTERM ends it, its line comes before the drained line, and that line counts it"
    (let [dir      (temp-dir)
          upstream (silent-upstream)
          port     (free-port)
          secret   (io/file dir "secret.edn")
          config   (io/file dir "config.edn")
          err      (io/file dir "stderr.log")]
      (spit secret (pr-str {:token fixture/token :value value :bind "127.0.0.1"}))
      (spit config (pr-str (gateway-config secret (str "http://127.0.0.1:" (.getLocalPort ^ServerSocket (:server upstream)))
                                           port 600000)))
      (let [{:keys [^Process process lines ready reader]} (start-gateway! (program-dir! (io/file dir "program"))
                                                                          config err)]
        (try
          (is (deref ready 30000 false) (slurp err))
          (let [response (http/post (str "http://127.0.0.1:" port "/v1/messages")
                                    {:headers fixture/bearer :body "{}"})]
            (is (deref (:reached upstream) 10000 false) "the relay reached the upstream")
            ;; SIGTERM, as the runtime's stop sends. `Process.destroy` would also close
            ;; this end of the gateway's stdout, losing the lines the hook prints.
            (.destroy (.toHandle process))
            (is (.waitFor process 20 TimeUnit/SECONDS) "the gateway exited after SIGTERM")
            (deref reader 10000 nil)
            (let [entries @lines]
              (is (= [{:route "POST /v1/messages" :reason "client-closed"}]
                     (map #(select-keys % [:route :reason]) (filter :route entries))))
              (is (= {:model-gateway/drained true :model-gateway/requests 1} (last entries)))
              (is (= (- (count entries) 2) (first (keep-indexed #(when (:route %2) %1) entries)))
                  "the request's line comes just before the drained line"))
            (is (not (re-find (re-pattern value) (slurp err))) "stderr never holds the value")
            (deref response 10000 nil))
          (finally
            (.destroyForcibly process)
            (.close ^ServerSocket (:server upstream))
            (some-> ^java.net.Socket @(:held upstream) (.close))
            (delete-tree! dir)))))))

(deftest ^{:stratum 1} test-the-lifetime-ends-the-gateway-with-the-drained-line-last
  (testing "given a running gateway whose lifetime is 300 ms → it exits 0 by itself, and its lifetime line comes just before the drained line that ends its output"
    (let [dir    (temp-dir)
          port   (free-port)
          secret (io/file dir "secret.edn")
          config (io/file dir "config.edn")
          err    (io/file dir "stderr.log")]
      (spit secret (pr-str {:token fixture/token :value value :bind "127.0.0.1"}))
      (spit config (pr-str (gateway-config secret "http://127.0.0.1:9" port 300)))
      (let [{:keys [^Process process lines ready reader]} (start-gateway! (program-dir! (io/file dir "program"))
                                                                          config err)]
        (try
          (is (deref ready 30000 false) (slurp err))
          (is (.waitFor process 20 TimeUnit/SECONDS) "the gateway exited by itself")
          (is (= 0 (.exitValue process)))
          (deref reader 10000 nil)
          (is (= [{:model-gateway/ready true :port port}
                  {:model-gateway/lifetime-ended true}
                  {:model-gateway/drained true :model-gateway/requests 0}]
                 @lines))
          (finally
            (.destroyForcibly process)
            (delete-tree! dir)))))))
