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
(ns ai.miniforge.sandbox-definition.catalog
  "Verify the immutable inputs supplied by the trusted catalog."
  (:require
   [clojure.string :as str])
  (:import
   (java.security MessageDigest)))

;------------------------------------------------------------------------------ Layer 0

(defn- ^{:stratum 0} verified? [catalog [ref kind expected-version]]
  (let [{:keys [version sha256 content] :as entry} (get catalog ref)]
    (and (qualified-keyword? ref) (= kind (:kind entry))
         (string? version) (not (str/blank? version))
         (or (nil? expected-version) (= expected-version version))
         (bytes? content)
         (= sha256 (format "%064x" (BigInteger. 1 (.digest (MessageDigest/getInstance "SHA-256") content)))))))

(defn- ^{:stratum 0} data-inputs [catalog {:keys [kind profile fixture generator-version schema-version sha256]}]
  (case kind
    :empty []
    :static (when (= sha256 (get-in catalog [fixture :sha256]))
              [[fixture :fixture] [(get-in catalog [fixture :schema]) :schema schema-version]])
    :synthetic (let [{:keys [generator schema]} (get catalog profile)]
                 [[profile :profile] [generator :generator generator-version] [schema :schema schema-version]])))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} pins [catalog {:keys [services data readiness]}]
  (when-let [inputs (data-inputs catalog data)]
    ;; A repeated reference may have distinct kinds or version requirements.
    (let [required (distinct (concat inputs (map #(vector (:artifact %) :artifact) services)
                                     (map #(vector (:check %) :check) readiness)))]
      (when (every? (partial verified? catalog) required)
        (into {} (map (fn [[ref]] [ref (select-keys (get catalog ref) [:kind :version :sha256])])) required)))))
