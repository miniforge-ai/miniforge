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
(ns ai.miniforge.knowledge.interface
  "Public API for the knowledge component (Zettelkasten).

   Provides agent-accessible knowledge management:
   - Zettel (atomic note) CRUD operations
   - Link management with explicit rationale
   - Query and search capabilities
   - Learning capture from agent execution
   - Agent knowledge injection

   Knowledge Structure:
   - Zettel: Atomic unit of knowledge (rule, concept, learning, example, hub)
   - Link: Connection between zettels with stated rationale
   - Hub: Structure note organizing related zettels
   - Dewey: Optional classification using Dewey-style codes"
  (:require
   [ai.miniforge.knowledge.file-tree :as file-tree]
   [ai.miniforge.knowledge.schema :as schema]
   [ai.miniforge.knowledge.zettel :as zettel]
   [ai.miniforge.knowledge.store :as store]
   [ai.miniforge.knowledge.learning :as learning]
   [ai.miniforge.knowledge.loader :as loader]
   [ai.miniforge.knowledge.loader.rules :as rules]
   [ai.miniforge.knowledge.messages :as messages]
   [ai.miniforge.knowledge.policy-lookup :as policy-lookup]
   [ai.miniforge.knowledge.trust]
   [ai.miniforge.knowledge.yaml :as yaml]
   [malli.core :as m]))

;------------------------------------------------------------------------------ Layer 0

;; Schema re-exports
(def ^{:stratum 0} Zettel
  "Malli schema (a `[:map ...]`) for an atomic unit of knowledge.
   Required keys: :zettel/id (uuid), :zettel/uid, :zettel/title,
   :zettel/content, :zettel/type, :zettel/created (inst), :zettel/author.
   Optional keys cover Dewey, tags, links, backlinks, source, modified,
   revision identity (:zettel/revision-id, :zettel/digest), and Fleet
   share intent (:fleet/*, :privacy/classification, :zettel/trust-level).
   Use with `malli.core/validate` to check a zettel map."
  schema/Zettel)

(def ^{:stratum 0} ZettelSummary
  "Malli schema (a `[:map ...]`) for a lightweight zettel reference used
   in listings. Required keys: :zettel/id (uuid), :zettel/uid (string),
   :zettel/title (string), :zettel/type. Optional: :zettel/dewey,
   :zettel/tags."
  schema/ZettelSummary)

(def ^{:stratum 0} Link
  "Malli schema (a `[:map ...]`) for a connection between zettels with
   explicit rationale. Required keys: :link/target-id (uuid), :link/type
   (a LinkType), :link/rationale (string, min 10 chars — must explain WHY).
   Optional: :link/strength (double 0.0-1.0), :link/bidirectional? (bool)."
  schema/Link)

(def ^{:stratum 0} LinkType
  "Malli schema — an `[:enum ...]` of link kinds between zettels:
   :supports, :contradicts, :extends, :applies-to, :example-of,
   :questions, :answers, :supersedes, :related."
  schema/LinkType)

(def ^{:stratum 0} ZettelType
  "Malli schema — an `[:enum ...]` of knowledge-unit categories:
   :rule, :concept, :learning, :example, :hub, :question, :decision."
  schema/ZettelType)

(def ^{:stratum 0} Source
  "Malli schema (a `[:map ...]`) for zettel provenance. Required key:
   :source/type (a SourceType). Optional: :source/agent (keyword),
   :source/task-id (uuid), :source/context (string),
   :source/confidence (double 0.0-1.0)."
  schema/Source)

(def ^{:stratum 0} SourceType
  "Malli schema — an `[:enum ...]` of how knowledge was created:
   :manual, :inner-loop, :meta-loop, :import, :migration."
  schema/SourceType)

(def ^{:stratum 0} KnowledgeQuery
  "Malli schema (a `[:map ...]`) for a knowledge-retrieval query. All keys
   optional: :agent-role, :task-type, :tags, :dewey-range (tuple),
   :dewey-prefixes, :include-types, :exclude-types, :min-strength,
   :related-to, :traverse-links?, :max-hops (1-5), :limit, :text-search."
  schema/KnowledgeQuery)

(def ^{:stratum 0} AgentManifest
  "Malli schema (a `[:map ...]`) for an agent role's knowledge-injection
   config. Required key: :agent-role (keyword). Optional: :dewey-prefixes,
   :tags, :types, :hubs (hub UIDs), :always-include (UIDs), :max-zettels."
  schema/AgentManifest)

(def ^{:stratum 0} LearningCapture
  "Malli schema (a `[:map ...]`) for input when capturing a new learning.
   Required keys: :type (a SourceType), :title (string), :content (string).
   Optional: :agent, :task-id, :tags, :dewey, :links, :confidence (0.0-1.0)."
  schema/LearningCapture)

;; Fleet-share enums (added in #807). Surfaced through the interface
;; so downstream components reference them without reaching into
;; `knowledge.schema` directly (Polylith dependency rule).
(def ^{:stratum 0} ShareScope
  "Malli schema — an `[:enum ...]` of audience scopes a zettel is intended
   for when shared via Fleet: :org, :team, :repo, :workflow."
  schema/ShareScope)

(def ^{:stratum 0} Classification
  "Malli schema — an `[:enum ...]` of privacy classifications (Fleet
   Decision 8): :public-org, :internal, :restricted, :secret. Governs how
   far a shared zettel may travel and the scanner's veto bar."
  schema/Classification)

;; Per-revision trust enum (closes #836). Surfaced here so fleet's
;; producer-side share-learning gate can reference it without
;; reaching into `knowledge.schema` directly.
(def ^{:stratum 0} TrustLevel
  "Malli schema — an `[:enum ...]` of per-revision trust values:
   :untrusted (default) and :trusted (set only by promote-learning, reset
   on any content rotation). Fleet's share-learning gate keys off this."
  schema/TrustLevel)

;; Policy-pack rule lookup schemas. Callers may validate their own
;; inputs against PolicyQuery before passing to lookup-policy-rules.
(def ^{:stratum 0} PolicyQuery
  "Malli schema (a `[:map ...]`) for policy-pack rule lookup input. All
   keys optional (omitting all returns every loaded :rule zettel); multiple
   criteria are ANDed: :query (case-insensitive substring on title + body),
   :tags (vector keyword; at-least-one match), :dewey-prefix (prefix string)."
  schema/PolicyQuery)

(def ^{:stratum 0} PolicyResult
  "Malli schema (a `[:map ...]`) for a compact rule result from
   lookup-policy-rules. Keys: :rule/title (string), :rule/content (string)."
  schema/PolicyResult)

;; Store creation
(def ^{:stratum 0} create-store
  "Create an in-memory knowledge store.

   Options:
   - :logger - Logger instance for structured logging

   Example:
     (create-store)
     (create-store {:logger my-logger})"
  store/create-store)

(def ^{:stratum 0} create-file-backed-store
  "Create a file-backed persistent knowledge store.

   On startup, scans the directory and loads all .edn files into
   in-memory indices for fast querying. Writes are atomic (temp + rename).

   Options:
   - :path   - Base directory (default: ~/.miniforge/knowledge)
   - :logger - Logger instance

   Example:
     (create-file-backed-store)
     (create-file-backed-store {:path \"/repo/.miniforge/knowledge\"})"
  store/create-file-backed-store)

;; Zettel CRUD
(def ^{:stratum 0} create-zettel
  "Create a new zettel with required fields.

   Arguments:
   - uid     - Human-readable unique identifier
   - title   - Short descriptive title
   - content - Markdown content body
   - type    - Zettel type (:rule, :concept, :learning, :example, :hub, :question, :decision)

   Options:
   - :dewey  - Dewey classification code (e.g., '210')
   - :tags   - Vector of keyword tags
   - :links  - Vector of Link maps
   - :source - Source/provenance map
   - :author - Author string (default: 'user')

   Example:
     (create-zettel '210-clojure-ns' 'Namespace Conventions'
                    'Follow Polylith structure...' :rule
                    :dewey '210' :tags [:clojure :namespace])"
  zettel/create-zettel)

(defn ^{:stratum 0} put-zettel
  "Store a zettel in the knowledge store. Returns the stored zettel."
  [knowledge-store zettel-data]
  (store/put-zettel knowledge-store zettel-data))

(defn ^{:stratum 0} get-zettel
  "Retrieve a zettel by ID (UUID) or UID (string)."
  [knowledge-store id-or-uid]
  (if (uuid? id-or-uid)
    (store/get-zettel-by-id knowledge-store id-or-uid)
    (store/get-zettel-by-uid knowledge-store id-or-uid)))

(defn ^{:stratum 0} delete-zettel
  "Remove a zettel from the store by ID."
  [knowledge-store id]
  (store/delete-zettel knowledge-store id))

(defn ^{:stratum 0} list-zettels
  "List all zettels as lightweight summaries."
  [knowledge-store]
  (store/list-zettels knowledge-store))

(def ^{:stratum 0} update-zettel
  "Update a zettel with new values, setting modified timestamp."
  zettel/update-zettel)

(def ^{:stratum 0} validate-zettel
  "Validate a zettel against the schema.
   Returns {:valid? bool :errors ...}"
  zettel/validate-zettel)

(def ^{:stratum 0} zettel-summary
  "Extract a lightweight summary from a zettel."
  zettel/zettel-summary)

;; Link management
(def ^{:stratum 0} create-link
  "Create a link to another zettel.

   Arguments:
   - target-id  - UUID of the target zettel
   - type       - Link type (:supports, :contradicts, :extends, :applies-to, :example-of, etc.)
   - rationale  - Explanation of WHY this connection exists (required!)

   Options:
   - :strength        - Relevance weight 0.0-1.0
   - :bidirectional?  - Whether to create backlink

   Example:
     (create-link target-uuid :extends
                  'Adds namespace details to the base Clojure rule')"
  zettel/create-link)

(def ^{:stratum 0} add-link
  "Add a link to a zettel. Returns updated zettel."
  zettel/add-link)

(def ^{:stratum 0} remove-link
  "Remove a link from a zettel by target ID. Returns updated zettel."
  zettel/remove-link)

(def ^{:stratum 0} get-links
  "Get links from a zettel.
   Direction: :outgoing, :incoming, or :both"
  zettel/get-links)

(def ^{:stratum 0} compute-backlinks
  "Given a collection of zettels, compute backlinks for each.
   Returns map of zettel-id -> [source-ids...]"
  zettel/compute-backlinks)

;; Query and search
(defn ^{:stratum 0} query-knowledge
  "Query zettels matching criteria.

   Query options:
   - :tags            - Filter by tags (zettel must have at least one)
   - :dewey-prefixes  - Filter by Dewey prefix (e.g., ['210' '220'])
   - :include-types   - Include only these zettel types
   - :exclude-types   - Exclude these zettel types
   - :text-search     - Case-insensitive text search in title/content
   - :limit           - Maximum results to return

   Returns vector of matching zettels."
  [knowledge-store query-map]
  (store/query knowledge-store query-map))

(def ^{:stratum 0} find-related
  "Find zettels related through links.

   Options:
   - :max-hops  - Maximum link traversal depth (default 1)
   - :direction - :outgoing, :incoming, or :both (default :both)

   Returns vector of related zettels sorted by hop distance."
  store/find-related)

(def ^{:stratum 0} search
  "Full-text search across zettel titles and content.
   Returns matching zettels sorted by relevance."
  store/search)

(defn ^{:stratum 0} lookup-policy-rules
  "Search loaded policy-pack rules by keyword, dewey code, or tag.

   Only :rule-type zettels are searched — those loaded from .mdc rule files
   or compiled policy packs. Validates the query against PolicyQuery schema
   before delegating; returns an empty vector when the query is invalid.

   Arguments:
   - knowledge-store  KnowledgeStore instance (nil-safe — returns [])
   - policy-query     {:query string :tags [keyword] :dewey-prefix string}
                      All fields are optional. Multiple criteria are ANDed.

   Returns a vector of {:rule/title string :rule/content string}.
   Returns an empty vector on no match or invalid / nil store.

   Examples:
     (lookup-policy-rules store {:query \"try+\"})
     (lookup-policy-rules store {:tags [:clojure]})
     (lookup-policy-rules store {:dewey-prefix \"210\"})
     (lookup-policy-rules store {:query \"namespace\" :tags [:clojure]})"
  [knowledge-store policy-query]
  (let [q (or policy-query {})]
    (if (m/validate schema/PolicyQuery q)
      (policy-lookup/lookup-policy-rules knowledge-store q)
      [])))

;; Agent injection
(def ^{:stratum 0} get-agent-manifest
  "Get the knowledge injection manifest for an agent role.
   Returns configuration specifying which knowledge to inject."
  store/get-agent-manifest)

(def ^{:stratum 0} inject-knowledge
  "Retrieve relevant knowledge for an agent based on role and context.

   Arguments:
   - store      - Knowledge store
   - agent-role - Agent role keyword (:planner, :implementer, :tester, etc.)
   - context    - Optional map with :task-type, :tags, etc.

   Returns vector of zettels relevant to the agent.

   See also: inject-knowledge-with-manifest for zettels + selection manifest."
  store/inject-knowledge)

(def ^{:stratum 0} inject-knowledge-with-manifest
  "Retrieve relevant knowledge for an agent with a selection manifest.

   Like inject-knowledge, but returns a map containing both the matched
   zettels and a manifest describing why each was selected. The manifest
   enables observability into which rules influenced agent behavior.

   Arguments:
   - store      - Knowledge store
   - agent-role - Agent role keyword (:planner, :implementer, :tester, etc.)
   - context    - Optional map with :task-type, :tags, etc.

   Returns:
   {:zettels  [zettel...]
    :manifest [{:id uuid, :title string, :role keyword,
                :tags-matched [keyword...], :score number}]}"
  store/inject-knowledge-with-manifest)

(def ^{:stratum 0} format-for-prompt
  "Format a collection of zettels as a markdown knowledge block for LLM context.

   Arguments:
   - zettels - Collection of zettels to format
   - role    - Agent role keyword (for header)

   Returns markdown string, or nil if no zettels."
  store/format-for-prompt)

(defn ^{:stratum 0} inject-and-format
  "Inject knowledge for an agent role and format for prompt inclusion.
   Combines inject-knowledge + format-for-prompt into a single safe call.

   Arguments:
   - knowledge-store - KnowledgeStore instance (or nil — returns nil)
   - role            - Agent role keyword (:planner, :implementer, etc.)
   - tags            - Vector of keyword tags for context filtering

   Returns formatted markdown string, or nil if no store or no matches."
  [knowledge-store role tags]
  (when knowledge-store
    (try
      (let [zettels (store/inject-knowledge knowledge-store role {:tags tags})]
        (when (seq zettels)
          (store/format-for-prompt zettels role)))
      (catch Exception _e nil))))

;; Learning capture
(def ^{:stratum 0} capture-learning
  "Capture a new learning from agent execution.

   Arguments:
   - store   - Knowledge store
   - learning - Map with:
     - :type      - Source type (:inner-loop, :meta-loop)
     - :title     - Short title
     - :content   - Detailed markdown content
     - :agent     - (optional) Agent role
     - :task-id   - (optional) Task UUID
     - :tags      - (optional) Keywords
     - :confidence - (optional) 0.0-1.0

   Returns the created learning zettel."
  learning/capture-learning)

(def ^{:stratum 0} capture-inner-loop-learning
  "Convenience function to capture learning from repair cycle."
  learning/capture-inner-loop-learning)

(defn ^{:stratum 0} capture-repair-learning!
  "Capture a learning when a repair cycle succeeds.
   Safe to call unconditionally — no-ops when store is nil or iterations <= 1.

   Arguments:
   - knowledge-store - KnowledgeStore instance (or nil)
   - agent-role      - Keyword (:implementer, :reviewer, etc.)
   - task-title      - Task title string
   - iterations      - Number of repair iterations"
  [knowledge-store agent-role task-title iterations]
  (when (and knowledge-store (> iterations 1))
    (let [display-title (or task-title (name agent-role))
          params {:title display-title
                  :agent (name agent-role)
                  :iterations iterations}]
      (try
        (learning/capture-inner-loop-learning
         knowledge-store
         {:agent agent-role
          :title (messages/t :learning/repair-title params)
          :content (messages/t :learning/repair-content params)
          :tags [:repair :inner-loop (keyword (name agent-role))]})
        (catch Exception _e nil)))))

(defn ^{:stratum 0} capture-feedback-learning!
  "Capture review feedback as a learning.
   Safe to call unconditionally — no-ops when store is nil or feedback is empty.

   Arguments:
   - knowledge-store - KnowledgeStore instance (or nil)
   - agent-role      - Keyword (:reviewer, etc.)
   - task-title      - Task title string
   - feedback        - Feedback string or data"
  [knowledge-store agent-role task-title feedback]
  (when (and knowledge-store feedback)
    (try
      (learning/capture-learning
       knowledge-store
       {:type :inner-loop
        :agent agent-role
        :title (messages/t :learning/feedback-title {:title task-title})
        :content (str (messages/t :learning/feedback-header)
                      (if (string? feedback) feedback (pr-str feedback)))
        :tags [:review :feedback :inner-loop]
        :confidence 0.6})
      (catch Exception _e nil))))

(def ^{:stratum 0} capture-meta-loop-learning
  "Convenience function to capture learning from observed patterns."
  learning/capture-meta-loop-learning)

(def ^{:stratum 0} detect-recurring-patterns
  "Detect recurring patterns among learnings by grouping on tags.

   Scans all learnings and flags tags with 3+ occurrences.

   Options:
   - :min-occurrences - Minimum occurrences to flag (default 3)
   - :exclude-tags    - Tags to ignore (default #{:inner-loop :repair})

   Returns vector of {:tag :count :learnings}."
  learning/detect-recurring-patterns)

(def ^{:stratum 0} synthesize-recurring-patterns!
  "Detect recurring patterns and capture them as meta-loop learnings.

   Scans learnings for recurring tags, creates a meta-loop learning for each
   new pattern found. Skips patterns that already have a corresponding learning.

   Returns count of new patterns synthesized."
  learning/synthesize-recurring-patterns!)

(def ^{:stratum 0} promote-learning
  "Promote a validated learning to a rule.

   Options:
   - :new-uid     - New UID for the rule
   - :dewey       - Assign Dewey classification
   - :reviewed-by - Who reviewed/approved this"
  learning/promote-learning)

(def ^{:stratum 0} list-learnings
  "List all learnings, optionally filtered.

   Options:
   - :min-confidence - Minimum confidence threshold
   - :agent          - Filter by agent role
   - :promotable?    - Only return high-confidence learnings"
  learning/list-learnings)

;; Serialization
(def ^{:stratum 0} zettel->markdown
  "Serialize a zettel to Markdown with YAML frontmatter."
  zettel/zettel->markdown)

(def ^{:stratum 0} markdown->zettel
  "Parse Markdown content (a string) with YAML frontmatter into a zettel.
   Returns nil if parsing fails."
  zettel/markdown->zettel)

(def ^{:stratum 0} split-frontmatter
  "Split markdown content into frontmatter and body.
   Returns {:frontmatter string :body string} or nil if no frontmatter."
  yaml/split-frontmatter)

(def ^{:stratum 0} parse-yaml-frontmatter
  "Parse YAML frontmatter into EDN map.
   Handles basic YAML: key: value, arrays, lists."
  yaml/parse-yaml-frontmatter)

;; Rule and documentation loading
(def ^{:stratum 0} load-rules-from-directory
  "Load all .mdc rule files from a directory into the knowledge store.

   Arguments:
   - knowledge-store - KnowledgeStore instance
   - rules-dir       - Path to .cursor/rules directory (string or File)

   Returns:
   - {:loaded int :failed int :zettels [zettel...]}

   Example:
     (load-rules-from-directory store \".cursor/rules\")"
  rules/load-rules-from-directory)

(def ^{:stratum 0} files-under
  "The files under a directory, a path or a File, as a vector in the order
   `file-seq` finds them. Links are followed, each real directory read once.
   Empty when it is not a directory."
  file-tree/files-under)

(def ^{:stratum 0} load-project-docs
  "Load project instruction files (AGENTS.md, CLAUDE.md, .claude/CLAUDE.md,
   etc.) into knowledge store. Names match case-insensitively; a file
   reached under two names (e.g. a symlink) loads once.

   Arguments:
   - knowledge-store - KnowledgeStore instance
   - project-root    - Path to project root directory (string or File)

   Returns:
   - {:loaded int :failed int :files [string...]}
     :files are root-relative paths with each file's real name.

   Example:
     (load-project-docs store \".\")"
  loader/load-project-docs)

(def ^{:stratum 0} initialize-knowledge-store!
  "Initialize a knowledge store with rules and documentation.

   This is the main entry point for loading knowledge at system startup.

   Arguments:
   - knowledge-store - KnowledgeStore instance
   - options         - Optional configuration map with:
     :rules-dir       - Path to rules directory (default: \".cursor/rules\")
     :project-root    - Path to project root (default: \".\")
     :skip-rules?     - Skip loading rules (default: false)
     :skip-docs?      - Skip loading docs (default: false)

   Returns:
   - {:rules {:loaded int :failed int}
      :docs {:loaded int :failed int}
      :total int}

   Example:
     (initialize-knowledge-store! store)
     (initialize-knowledge-store! store {:rules-dir \"custom/rules\"})"
  loader/initialize-knowledge-store!)

;; Trust validation (N1 §2.10.2)
(defn ^{:stratum 0} make-pack-ref
  "Create a pack reference with trust information.

   Arguments:
   - pack-id       - Unique identifier for the pack
   - trust-level   - :trusted, :untrusted, or :tainted
   - authority     - :authority/instruction or :authority/data

   Options:
   - :dependencies - Vector of pack-ids this pack depends on

   Returns pack reference map.

   Example:
     (make-pack-ref \"my-pack\" :trusted :authority/instruction
                    :dependencies [\"base-pack\"])"
  [pack-id trust-level authority & {:keys [dependencies]}]
  (ai.miniforge.knowledge.trust/make-pack-ref
   pack-id trust-level authority :dependencies dependencies))

(def ^{:stratum 0} validate-transitive-trust
  "Validate all transitive trust rules for a pack graph.

   Checks:
   1. Instruction authority is not transitive
   2. Trust level inheritance is correct
   3. Cross-trust references are valid (no cycles, missing deps)
   4. Tainted content is isolated from instruction authority

   Arguments:
   - pack-graph - Map of pack-id -> pack-ref

   Returns:
   - {:valid? true :packs [...]} if all rules pass
   - {:valid? false :errors [...]} if any rule fails

   Example:
     (validate-transitive-trust {\"pack-a\" pack-ref-a \"pack-b\" pack-ref-b})"
  ai.miniforge.knowledge.trust/validate-transitive-trust)

(def ^{:stratum 0} compute-inherited-trust-level
  "Compute the inherited trust level from a collection of packs.

   Rule 2: When pack A includes content from pack B, the combined content
   MUST be assigned the lower trust level.

   Arguments:
   - pack-refs - Collection of pack references being combined

   Returns the lowest trust level from all packs.

   Example:
     (compute-inherited-trust-level [trusted-pack untrusted-pack])
     ;; => :untrusted"
  ai.miniforge.knowledge.trust/compute-inherited-trust-level)

;------------------------------------------------------------------------------ Rich Comment
(comment
  ;; Create a knowledge store
  (def store (create-store))

  ;; Add a rule
  (put-zettel store
              (create-zettel "210-clojure" "Clojure Conventions"
                             "Main Clojure coding rules..." :rule
                             :dewey "210" :tags [:clojure]))

  ;; Query by tags
  (query-knowledge store {:tags [:clojure]})

  ;; Inject knowledge for an implementer agent
  (inject-knowledge store :implementer {:tags [:namespace]})

  ;; Inject with manifest for observability
  (inject-knowledge-with-manifest store :implementer {:tags [:namespace]})
  ;; => {:zettels [...] :manifest [{:id ... :title ... :role :implementer ...}]}

  ;; Capture a learning from inner loop
  (capture-inner-loop-learning store
                               {:agent :implementer
                                :title "Protocol naming collision"
                                :content "Avoid JVM method names in protocols..."
                                :tags [:clojure :protocol]})

  ;; List promotable learnings
  (list-learnings store {:promotable? true})

  ;; Serialize to markdown
  (println (zettel->markdown (get-zettel store "210-clojure")))

  :leave-this-here)
