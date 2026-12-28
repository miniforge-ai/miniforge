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
(ns ai.miniforge.sandbox-lifecycle.replay
  "Build a complete result from one authorized operation read. The source
   holds its read boundary through the final permission check. Check scope,
   each item or projection, and the complete response including derived fields."
  (:require
   [ai.miniforge.sandbox-lifecycle.cursor :as cursor]
   [ai.miniforge.sandbox-lifecycle.window :as window]
   [cheshire.core :as json]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} max-events
  "The v1 reader accepts up to 100 events per page, subject to the transport byte limit."
  100)

(defn- ^{:stratum 0} visible? [context state allowed?]
  (and (cursor/binding? context) (= (:stream context) (:scope state)) (true? (allowed? (:scope state)))))

(defn- ^{:stratum 0} result [custody context page]
  (if-let [position (:through page)]
    (if-let [token (cursor/issue custody context position)]
      {:events (:events page) :nextCursor token}
      :unavailable)
    page))

(defn- ^{:stratum 0} prefix [page allowed?]
  ;; Stop before the first withheld event. Its size must not influence the reply.
  (if (seq (:events page))
    (let [visible (vec (take-while #(true? (allowed? %)) (:events page)))]
      (if (seq visible) {:events visible :through (get (peek visible) "position")} :forbidden))
    page))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} bounded [custody context position page limit]
  ;; A cursor is part of the encoded body. Never advance past a withheld
  ;; event or return an empty page when the first event cannot fit.
  (if (and limit (:through page))
    (let [items (:events page)]
      (loop [lo (min 1 (count items)) hi (count items) best :unavailable]
        (if (> lo hi)
          best
          (let [n (quot (+ lo hi) 2)
                reply (result custody context {:events (subvec items 0 n) :through (+ position n)})]
            (cond
              (not (map? reply)) :unavailable
              (<= (alength (.getBytes ^String (json/generate-string reply) "UTF-8")) limit)
              (recur (inc n) hi reply)
              :else (recur lo (dec n) best))))))
    (result custody context page)))

(defn ^{:stratum 1} snapshot [custody context state projection allowed?]
  (if (and (visible? context state allowed?) (true? (allowed? projection)))
    (if-let [token (cursor/issue custody context (:high state))]
      (let [id (get-in context [:stream "operationId"])
            response (assoc projection :position (:high state) :cursor token
                            ;; No cancellation handler is active. Never infer control from read access.
                            :operationRevision (:revision state) :operationId id :cancellable false
                            :eventsUrl (str "/v1/operations/" id "/events"))]
        (if (and (true? (allowed? response)) (visible? context state allowed?))
          response
          :forbidden))
      :unavailable)
    :forbidden))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} page
  ([custody context state token allowed?]
   (page custody context state token allowed? nil))
  ([custody context state token allowed? limit]
   (if (visible? context state allowed?)
     (if-let [position (if (nil? token) 0 (cursor/verify custody context token))]
       (let [items (window/page state position max-events (if limit (constantly true) allowed?))
             candidate (if limit (prefix items allowed?) items)
             response (bounded custody context position candidate limit)]
         (if (and (or (not (map? response)) (true? (allowed? response)))
                  (visible? context state allowed?))
           response
           :forbidden))
       :invalid)
     :forbidden)))
