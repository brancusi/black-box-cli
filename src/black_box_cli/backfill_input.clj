(ns black-box-cli.backfill-input
  "The shared CLI and MCP vocabulary. Validate each entire card before a request can leave this Mac."
  (:require
   [black-box-cli.flags :as flags]
   [clojure.data.json :as json]
   [clojure.string :as str])
  (:import (java.time LocalDate)))

(def kinds "Source media types." ["video" "audio" "photo"])
(def steps
  "Split processing identifiers in server order. The legacy combined proxy selector is for single plans only."
  ["catalog" "video_proxy" "audio_copy" "metadata" "transcript" "translation" "stills" "embed" "shots"
   "photo_proxy" "photo_embed" "photo_describe" "voices" "faces" "photo_faces"])
(def groups "Gap report granularities." ["month" "week" "day" "file"])
(def status-views "Local projections of a single activity response." ["queue" "active" "stages" "attempts" "issues"])
(def retry-reasons "Failure classes the server can release after a review."
  ["deepgram-payment" "storage-full" "audio-mix" "picture-index"])
(def states
  "Coverage and evidence filters, including overlapping queue and hold flags."
  ["gaps" "all" "ready" "missing" "verify" "conditional" "blocked" "queued" "away" "excluded"
   "unindexed" "changed" "unmatched" "unchecked" "catalog_only" "path_only" "offline" "previous"
   "visible_unverified" "away_done"])

(defn digest?
  "A review or paging digest returned by the server."
  [s]
  (and (string? s) (boolean (re-matches #"[0-9a-f]{64}" s))))

(defn read-json
  "A single JSON value. Reject trailing input instead of processing only the first batch or request."
  [s]
  (json/read-str (str/trim s) :key-fn keyword :extra-data-fn (fn [_ _] (throw (ex-info "Unexpected trailing JSON." {})))))

(defn- valid-scope? [{:keys [month days] :as scope}]
  (and (map? scope)
       (every? #{:month :days} (keys scope))
       (string? month)
       (re-matches #"[1-9]\d{3}-(0[1-9]|1[0-2])" month)
       (or (not (contains? scope :days))
           (and (vector? days) (<= 1 (count days) 32)
                (every? #(or (= % "other")
                             (and (string? %) (re-matches #"\d\d" %)
                                  (try (LocalDate/parse (str month "-" %)) (catch Exception _ false))))
                        days)))))

(defn- valid-list? [values allowed]
  (and (vector? values) (seq values) (apply distinct? values) (every? (set allowed) values)))

(defn card-id?
  "An ID assigned when a draft was saved."
  [id]
  (and (string? id) (boolean (re-matches #"(?i)[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}" id))))

(defn- valid-card? [{:keys [id selection] :as card}]
  (and (map? card) (= #{:id :selection :steps :kinds} (set (keys card)))
       (card-id? id)
       (vector? selection) (<= 1 (count selection) 240)
       (every? valid-scope? selection) (apply distinct? (map :month selection))
       (valid-list? (:steps card) steps) (valid-list? (:kinds card) kinds)))

(defn drafts?
  "An editor can keep more than one batch in the tray. Only submissions have a 24-card limit."
  [cards]
  (and (vector? cards) (every? valid-card? cards)
       (= (count cards) (count (set (map (comp str/lower-case :id) cards))))))

(defn cards!
  "Mint missing IDs on review only. Preserve supplied IDs, selections and ordering exactly for confirmation."
  [spec cards assign?]
  (when-not (and (vector? cards) (<= 1 (count cards) 24) (every? map? cards))
    (flags/usage! spec "Provide an array of 1 to 24 cards."))
  (let [batch (mapv #(if (and assign? (not (contains? % :id))) (assoc % :id (str (random-uuid))) %) cards)]
    (when-not (drafts? batch)
      (flags/usage! spec "Each card needs a unique UUID, valid selection, kinds and split steps. Keep the reviewed IDs for submit."))
    batch))

(defn stdin-cards
  "Only stdin is supported. A filename or URL is never opened."
  [spec]
  (try (read-json (slurp *in*))
       (catch Exception _ (flags/usage! spec "Read one JSON array of cards from stdin with --cards -."))))
