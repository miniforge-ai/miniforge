;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.phase-opsv.prometheus-test-support
  (:require [ai.miniforge.phase-opsv.boundary.prometheus-http :as http]
            [ai.miniforge.phase-opsv.boundary.http-transport :as transport]
            [ai.miniforge.phase-opsv.interface :as phase]
            [ai.miniforge.phase-opsv.measurement-test-support :as measurement]
            [cheshire.core :as json]
            [slingshot.slingshot :refer [try+]])
  (:import [java.io ByteArrayInputStream]
           [java.nio.charset StandardCharsets]
           [java.util Locale]
           [java.util.concurrent Callable CompletableFuture FutureTask]))

;------------------------------------------------------------------------------ Layer 0

(defn ^{:stratum 0} throw-failure! [failure & _args] (throw failure))

(defn ^{:stratum 0} ordinary-failure [cause] (Exception. "secret configuration failure" cause))

(defn ^{:stratum 0} structured-failure [cause]
  (ex-info "secret configuration failure" {:config/resource "secret-path"} cause))

(defn ^{:stratum 0} interrupted-result [operation]
  (try+ (operation) nil
        (catch Object _
          [(:throwable &throw-context) (.isInterrupted (Thread/currentThread))])
        (finally (Thread/interrupted))))

(defn ^{:stratum 0} with-default-locale [locale operation]
  (let [previous (Locale/getDefault)]
    (try+ (Locale/setDefault locale) (operation)
          (finally (Locale/setDefault previous)))))

(defn ^{:stratum 0} settings
  ([] (settings {}))
  ([overrides] (merge {:prometheus/base-url "https://metrics.invalid/prometheus/"} overrides)))

(defn ^{:stratum 0} body [text]
  (ByteArrayInputStream. (.getBytes ^String text StandardCharsets/UTF_8)))

(defn ^{:stratum 0} successful-text [] (json/generate-string (measurement/response)))

(defn ^{:stratum 0} completed [response] (CompletableFuture/completedFuture response))

(defn ^{:stratum 0} failed-future [failure]
  (doto (CompletableFuture.) (.completeExceptionally failure)))

(defn ^{:stratum 0} failed-task [failure]
  (doto (FutureTask. ^Callable (reify Callable (call [_] (throw failure)))) (.run)))

(defn ^{:stratum 0} record-request! [calls pending settings request]
  (swap! calls conj [settings request])
  pending)

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} response
  ([text] (response text {}))
  ([text overrides] (merge {:status transport/success-status
                            :body (body text)
                            :encodings []} overrides)))

(defn ^{:stratum 1} with-response [pending calls operation]
  ;; BB cannot reify java.net.http.HttpResponse. Only its external projection
  ;; is substituted here; the separate JVM fixture exercises the real type.
  (with-redefs [http/start! (partial record-request! calls pending)
                transport/response-fields identity]
    (operation)))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} observe [settings pending calls]
  (with-response pending calls
    (partial phase/observe-prometheus-window! settings (measurement/request))))

(comment ::deterministic-prometheus-wire-fixtures)
