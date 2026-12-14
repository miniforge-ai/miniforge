;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-admission.request
  "What a registry request asks for, read from its method and its target.
   The target to forward is written again from what was read, so the
   registry sees nothing that was not checked."
  (:require
   [ai.miniforge.registry-admission.forms :as forms]
   [ai.miniforge.registry-admission.query :as query]))

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} longest-path
  "The longest path read. The longest repository name fits with the longest
   digest."
  512)

(defn- ^{:stratum 0} meaningful
  "The `pairs` that `parameters` names. A mount that does not say which
   repository it takes the blob from is dropped: a registry may then look in
   every repository. The client gets an upload to make instead."
  [parameters pairs]
  (let [kept (filter (comp (set parameters) first) pairs)]
    (if (some #{"from"} (map first kept))
      kept
      (remove (comp #{"mount"} first) kept))))

;------------------------------------------------------------------------------ Layer 1

(defn- ^{:stratum 1} read-as
  "What a request with `pairs` as its query asks for when it has this form,
   or nil."
  [{:keys [methods pattern parameters paged?]} method raw-path pairs]
  (when-let [[_ repository resource] (and (contains? methods method) (re-matches pattern raw-path))]
    (let [kept (meaningful parameters pairs)
          repositories (into [repository] (keep (fn [[k v]] (when (= "from" k) v))) kept)]
      (when (and (or (not paged?) (= kept pairs))
                 (every? forms/repository? repositories)
                 (or (empty? kept) (apply distinct? (map first kept))))
        {:request/repositories repositories
         :request/target (str "/v2/" repository "/" resource (query/text kept))}))))

;------------------------------------------------------------------------------ Layer 2

(defn ^{:stratum 2} parse
  "The repositories a request touches and the target to forward it to, or
   nil when it is not one a push or a pull makes. A parameter that means
   nothing to the request is dropped, except from a list, which it makes
   unreadable: it may say which page is meant. So does one given twice: the
   registry might take the other value. `from`, the repository a blob is
   mounted from, is touched too."
  [method raw-path raw-query]
  (when (<= (count raw-path) longest-path)
    (when-let [pairs (query/pairs raw-query)]
      (some #(read-as % method raw-path pairs) forms/forms))))

(comment
  (parse "GET" "/v2/tenant/run/app/manifests/latest" nil))
