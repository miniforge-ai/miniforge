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
(ns ai.miniforge.web-dashboard.filter-facets
  "Facet computation for filter options."
  (:require
   [ai.miniforge.web-dashboard.filter-specs :as specs]))

;------------------------------------------------------------------------------ Layer 0

;; Value extraction (duplicated from filter_eval for now, could be shared)
(defn ^{:stratum 0} extract-value
  "Extract value from item using filter spec."
  [item {:keys [filter/value]}]
  (case (:kind value)
    :path
    (get-in item (:path value))

    :derived
    (if-let [extractor (get specs/derived-fields (:derived/id value))]
      (extractor item)
      nil)

    :multi-path
    (keep #(get-in item %) (:paths value))

    nil))

;------------------------------------------------------------------------------ Layer 1

;; Facet computation
(defn ^{:stratum 1} compute-facets
  "Compute faceted counts for filter options.

   Arguments:
   - items: Collection of items
   - filter-id: Filter to compute facets for
   - pane: Current pane

   Returns: Map of value -> count"
  [items filter-id pane]
  (let [spec (specs/get-filter-spec-by-id filter-id)]
    (when (and spec (contains? (:filter/applicable-to spec) pane))
      (->> items
           (map #(extract-value % spec))
           (filter some?)
           frequencies
           (sort-by val >)))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} compute-all-facets
  "Compute facets for all applicable filters in a pane.

   Arguments:
   - items: Collection of items
   - pane: Current pane keyword

   Returns: Map of filter-id -> {value count}"
  [items pane]
  (let [applicable-specs (filter #(contains? (:filter/applicable-to %) pane)
                                 (specs/get-filter-specs))]
    (into {}
          (map (fn [spec]
                 [(:filter/id spec)
                  (compute-facets items (:filter/id spec) pane)])
               applicable-specs))))
