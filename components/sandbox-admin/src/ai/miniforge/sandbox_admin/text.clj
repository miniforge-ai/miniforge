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
(ns ai.miniforge.sandbox-admin.text
  "Words, times and amounts as the portal shows them. A state this version
   does not know reads as unknown, never as healthy."
  (:require
   [ai.miniforge.messages.interface :as messages]
   [clojure.string :as str])
  (:import
   [java.time Duration Instant]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} catalog
  (messages/load-catalog "config/sandbox-admin/messages/en-US.edn" :sandbox-admin/messages))

(def ^{:private true :stratum 0} tones
  "The semantic color set each state uses, always beside its label."
  {"ready" :ok "active" :ok "applied" :ok "passed" :ok "pass" :ok "confirmed" :ok "healthy" :ok
   "failed" :bad "fail" :bad "seed-failed" :bad "refused" :bad "unhealthy" :bad
   "expired" :warn "withdrawn" :warn "uncertain" :warn "pending" :warn "unknown" :warn "unrun" :warn "partial" :warn "unproven" :warn})

(defn- ^{:stratum 0} seconds-between [^Instant start ^Instant end]
  (max 0 (.getSeconds (Duration/between start end))))

(defn- ^{:stratum 0} seconds-left [^Instant at time]
  (.getSeconds (Duration/between at (Instant/parse time))))

(defn- ^{:stratum 0} later?
  "True when `end` is more than `limit` past `start`."
  [^Duration limit ^Instant start ^Instant end]
  (pos? (compare (Duration/between start end) limit)))

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} t
  ([k] (messages/t catalog k))
  ([k params] (messages/t catalog k params)))

(defn- ^{:stratum 1} known? [k] (contains? (messages/all catalog) k))

(defn- ^{:stratum 1} span [seconds]
  (let [[n unit] (cond (< seconds 60) [seconds :time/seconds]
                       (< seconds 3600) [(quot seconds 60) :time/minutes]
                       (< seconds 172800) [(quot seconds 3600) :time/hours]
                       :else [(quot seconds 86400) :time/days])]
    (messages/t catalog unit {:n n})))

(defn ^{:stratum 1} past?
  "True when no whole second is left until `time`."
  [{:keys [at]} time]
  (not (pos? (seconds-left at time))))

(defn ^{:stratum 1} stale?
  "True when `time` cannot describe the present: too old, ahead of the clock,
   or missing. `now` holds the time a page is made, `:at`, and the greatest
   age an observation may have, `:stale-after`."
  [{:keys [at stale-after]} time]
  (or (nil? time) (later? stale-after (Instant/parse time) at) (later? stale-after at (Instant/parse time))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} label
  "The catalog's word for `value` in `group`, e.g. `(label :state \"ready\")`.
   A label group's prefix holds labels only, so that no value can name other copy."
  [group value]
  (let [k (keyword (name group) (str value))]
    (if (known? k) (t k) (t :label/unknown))))

(defn ^{:stratum 2} tone
  "The tone of `value`; a value with no label in `group` is a warning."
  [group value]
  (if (known? (keyword (name group) (str value))) (get tones value :neutral) :warn))

(defn ^{:stratum 2} duration
  "All of `seconds`, for a length of time the person agrees to. An age or the
   time left is rounded down instead."
  [seconds]
  (let [[parts] (reduce (fn [[parts left] [size unit]]
                          [(cond-> parts (<= size left) (conj (t unit {:n (quot left size)}))) (rem left size)])
                        [[] seconds] [[86400 :time/days] [3600 :time/hours] [60 :time/minutes] [1 :time/seconds]])]
    (str/join " " parts)))

(defn ^{:stratum 2} elapsed
  "Time from the reported `start` to the instant `end`."
  [start end]
  (span (seconds-between (Instant/parse start) end)))

(defn ^{:stratum 2} until
  "How long until `time`, or that it has passed."
  [{:keys [at] :as now} time]
  (if (past? now time)
    (t :time/expired)
    (t :time/left {:span (span (seconds-left at time))})))

(defn ^{:stratum 2} cost [{:keys [status amountUsd]}]
  (if (and (contains? #{"reported" "estimated"} status) amountUsd)
    (t (keyword "cost" status) {:amount (String/format java.util.Locale/ROOT "%.2f" (object-array [(double amountUsd)]))})
    (t :cost/unknown)))

(defn ^{:stratum 2} age
  "How old an observation is; says so when it is stale or there is none."
  [{:keys [at stale-after]} time]
  (cond
    (nil? time) (t :time/never-observed)
    (later? stale-after at (Instant/parse time)) (t :time/ahead)
    :else (t (if (later? stale-after (Instant/parse time) at) :time/stale :time/observed)
             {:span (span (seconds-between (Instant/parse time) at))})))
