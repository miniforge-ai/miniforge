;; Title: Miniforge.ai
;; Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
;; Licensed under the Apache License, Version 2.0.
(ns ai.miniforge.registry-admission.forms
  "The requests a push or a pull makes (OCI distribution specification).")

;------------------------------------------------------------------------------ Layer 0

(def ^{:private true :stratum 0} repository-name
  "A repository name: lowercase path components, none empty, `.` or `..`."
  (let [component "[a-z0-9]+(?:(?:[._]|__|-+)[a-z0-9]+)*"]
    (str component "(?:/" component ")*")))

(def ^{:private true :stratum 0} longest-name
  "The longest repository name that clients use."
  255)

(def ^{:private true :stratum 0} tag "[A-Za-z0-9_][A-Za-z0-9._-]{0,127}")

(def ^{:private true :stratum 0} digest "[a-z0-9]+(?:[+._-][a-z0-9]+)*:[A-Fa-f0-9]{32,}")

(def ^{:private true :stratum 0} upload-session "[A-Za-z0-9_-][A-Za-z0-9._=-]*")

;------------------------------------------------------------------------------ Layer 1

(defn ^{:stratum 1} repository?
  "True when `text` is a repository name."
  [text]
  (and (<= (count text) longest-name) (some? (re-matches (re-pattern repository-name) text))))

(defn- ^{:stratum 1} form
  "A request a push or a pull makes: its methods, its path after the
   repository, and the query parameters that mean something to it."
  [methods resource parameters]
  {:methods methods
   :pattern (re-pattern (str "/v2/(" repository-name ")/(" resource ")"))
   :parameters parameters})

;------------------------------------------------------------------------------ Layer 2

(def ^{:stratum 2} forms
  "Every request served. Deleting, and listing every repository, are left
   out: no run needs them. One that is `:paged?` links to its next page. A
   parameter it does not name may be the registry's own cursor, so it cannot
   be dropped: the client would get the first page again."
  [(form #{"GET" "HEAD" "PUT"} (str "manifests/(?:" tag "|" digest ")") [])
   (form #{"GET" "HEAD"} (str "blobs/" digest) [])
   (form #{"POST"} "blobs/uploads/" ["digest" "mount" "from"])
   (form #{"GET" "PATCH" "PUT"} (str "blobs/uploads/" upload-session) ["_state" "digest"])
   (assoc (form #{"GET"} "tags/list" ["n" "last"]) :paged? true)
   (assoc (form #{"GET"} (str "referrers/" digest) ["artifactType" "n" "last"]) :paged? true)])
