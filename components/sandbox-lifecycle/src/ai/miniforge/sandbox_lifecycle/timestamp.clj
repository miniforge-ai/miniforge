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
(ns ai.miniforge.sandbox-lifecycle.timestamp
  "UTC ordering keys for the N3 Sandbox event profile."
  (:require
   [slingshot.slingshot :refer [try+]])
  (:import (java.time DateTimeException OffsetDateTime)))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} leap-days
  ;; UTC insertion dates through IERS Bulletin C 72. Review with each bulletin.
  ;; https://hpiers.obspm.fr/iers/bul/bulc/Leap_Second.dat lists the following midnights.
  #{"1972-06-30" "1972-12-31" "1973-12-31" "1974-12-31" "1975-12-31" "1976-12-31"
    "1977-12-31" "1978-12-31" "1979-12-31" "1981-06-30" "1982-06-30" "1983-06-30"
    "1985-06-30" "1987-12-31" "1989-12-31" "1990-12-31" "1992-06-30" "1993-06-30"
    "1994-06-30" "1995-12-31" "1997-06-30" "1998-12-31" "2005-12-31" "2008-12-31"
    "2012-06-30" "2015-06-30" "2016-12-31"})

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} insertions-before [day]
  (count (filter #(neg? (compare % day)) leap-days)))

(defn ^{:stratum 1} utc [value]
  (when (string? value)
    (when-let [[_ day minute second-part fraction]
               (re-matches #"([0-9]{4}-[0-9]{2}-[0-9]{2})[Tt]([0-9]{2}:[0-9]{2}):([0-5][0-9]|60)(?:\.([0-9]+))?Z" value)]
      (when (or (not= "60" second-part) (and (= "23:59" minute) (leap-days day)))
        (try+
          ;; Compare within the minute so :60 sorts strictly before the next midnight.
          [(.toEpochSecond (OffsetDateTime/parse (str day "T" minute ":00Z")))
           second-part (bigdec (str "0." (or fraction "0")))]
          (catch DateTimeException _ nil))))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} seconds [value]
  (when-let [[minute second-part fraction] (utc value)]
    (let [whole (+ minute (parse-long second-part) (insertions-before (subs value 0 10)))]
      (.add ^java.math.BigDecimal fraction (bigdec whole)))))
