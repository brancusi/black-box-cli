(ns black-box-cli.backfill
  "Reviewed archive work through the running Black Box. No engine, NAS paths or credentials on an editor.
  The inventory command is independent, reading only the local proxy directory entries."
  (:require
   [black-box-cli.app :as app]
   [black-box-cli.flags :as flags]
   [black-box-cli.meta :as meta]
   [black-box-cli.out :as out]
   [black-box-cli.proxies :as proxies]
   [cheshire.core :as json]
   [clojure.string :as str])
  (:import
   (java.time LocalDate)))

(def ^:private kinds ["video" "audio" "photo"])
(def ^:private steps
  ["catalog" "proxy" "metadata" "transcript" "translation" "stills" "embed" "shots"
   "photo_proxy" "photo_embed" "photo_describe" "voices" "faces" "photo_faces"])

(defn- csv [s]
  (mapv str/trim (str/split s #"," -1)))

(defn- choices [{:keys [opts spec]} field allowed]
  (if-let [s (get opts field)]
    (let [asked (set (csv s))]
      (when-not (every? (set allowed) asked)
        (flags/usage! spec (str "Choose --" (name field) " from " (str/join ", " allowed))))
      (filterv asked allowed))
    (if (= :kinds field) allowed (flags/usage! spec "Choose one or more steps with --steps."))))

(defn- day! [spec s]
  (or (when (and s (re-matches #"[1-9]\d{3}-\d\d-\d\d" s))
        (try (LocalDate/parse s) (catch Exception _ nil)))
      (flags/usage! spec "Use a real calendar date in YYYY-MM-DD format.")))

(defn- month! [spec s]
  (when-not (and s (re-matches #"[1-9]\d{3}-(0[1-9]|1[0-2])" s))
    (flags/usage! spec "Select a month in YYYY-MM format."))
  {:month s})

(defn- days-between [spec first-day last-day]
  (when (.isAfter first-day last-day)
    (flags/usage! spec "The start date must be on or before the end date."))
  (when (.isAfter last-day (.plusMonths first-day 240))
    (flags/usage! spec "Select at most 240 months at a time."))
  (take-while #(not (.isAfter % last-day)) (iterate #(.plusDays % 1) first-day)))

(defn- by-month [dates]
  (->> (map str dates)
       distinct
       sort
       (partition-by #(subs % 0 7))
       (mapv (fn [ds] {:month (subs (first ds) 0 7) :days (mapv #(subs % 8) ds)}))))

(defn selection
  "A typed list of calendar scopes. Only an explicit --month sends a month without a days field."
  [{:keys [spec opts]} required?]
  (let [{:keys [day week month from to]} opts
        modes (count (filter some? [day week month (or from to)]))]
    (when (or (> modes 1) (and required? (zero? modes)))
      (flags/usage! spec "Choose one of --day, --week, --month or --from with --to."))
    (let [scopes (cond
                   day (by-month (map #(day! spec %) (mapcat csv day)))
                   week (let [date (day! spec week)
                              monday (.minusDays date (dec (.getValue (.getDayOfWeek date))))]
                          (by-month (days-between spec monday (.plusDays monday 6))))
                   month (mapv #(month! spec %) (sort (distinct month)))
                   (or from to) (by-month (days-between spec (day! spec from) (day! spec to))))]
      (when (> (count scopes) 240) (flags/usage! spec "Select at most 240 months at a time."))
      scopes)))

(defn- ask [{:keys [env]} body]
  (let [[result problem] (app/ask env ["backfill" "request"] (json/generate-string body))]
    (when-let [{:keys [code message]} (or problem (:error result))]
      (out/fail! code message {:help (if (= code "backfill_review")
                                       ["Check the server calendar and review a fresh plan before queueing."]
                                       (app/help-for code "editor backfill"))}))
    result))

(defn- selected? [scopes {:keys [month day]}]
  (or (nil? scopes)
      (and (contains? scopes month)
           (or (nil? (scopes month)) ((scopes month) day)))))

(defn- inventory-for [root selection selected]
  (when-let [inv (proxies/inventory root)]
    (let [scopes (when selection (into {} (map (fn [{:keys [month days]}] [month (when days (set days))])) selection))
          keep (set selected)]
      (filterv #(and (keep (:kind %)) (selected? scopes %)) (:days inv)))))

(defn inventory-cmd [{:keys [meta opts] :as ctx}]
  (let [days (inventory-for meta (selection ctx false) (choices ctx :kinds kinds))]
    [(array-map :source "this Mac" :folder (if days "proxies" "unavailable")
                :totals (proxies/summary days) :total (count days)
                :days (mapv #(out/pick % [:month :day :kind :available :online_only :empty] opts) days))
     ["Use the server calendar to check missing work. Local sync counts alone cannot establish coverage."]]))

(defn- coverage [date k counts]
  (let [{:keys [done missing unindexed changed path_only previous away away_done excluded
                unmatched unchecked checked visible offline visible_unverified catalog_only]}
        (apply merge-with + (cons {} counts))
        ready (or done 0)
        verify (+ (or unindexed 0) (or changed 0) (or unmatched 0) (or unchecked 0))]
    (array-map :date date :kind k :ready ready :total (+ ready (or missing 0) verify)
               :missing (or missing 0) :verify verify :away (or away 0)
               :unindexed (or unindexed 0) :changed (or changed 0) :path_only (or path_only 0)
               :unmatched (or unmatched 0) :unchecked (or unchecked 0)
               :checked (or checked 0) :visible (when (pos? (or checked 0)) visible)
               :offline (or offline 0) :visible_unverified (or visible_unverified 0) :catalog_only (or catalog_only 0)
               :previous (or previous 0) :away_done (or away_done 0) :excluded (or excluded 0))))

(defn- calendar-rows [months selected daily?]
  (for [{:keys [month days]} months
        group (if daily? (map vector days) [days])
        k selected
        :let [date (if daily? (str month "-" (:day (first group))) month)
              row (coverage date k (keep #(get-in % [:proxies (keyword k)]) group))]
        :when (pos? (+ (:total row) (:excluded row) (:away row)))]
    row))

(defn- local-rows [days daily?]
  (let [key-of (fn [{:keys [month day kind]}] [(if daily? (str month "-" day) month) kind])]
    (into (sorted-map)
          (for [[[date kind :as k] group] (group-by key-of days)]
            [k (merge {:date date :kind kind} (select-keys (proxies/summary group) [:available :online_only :empty]))]))))

(defn calendar-cmd [{:keys [opts] :as ctx}]
  (let [sel (selection ctx false)
        selected (choices ctx :kinds kinds)
        reply (ask ctx (cond-> {:action "days"} sel (assoc :selection sel)))
        months (:months reply)
        daily? (or sel (:full opts))
        rows (calendar-rows months selected daily?)
        local (when (:compare opts) (inventory-for (meta/locate ctx) sel selected))
        inventory (local-rows local daily?)
        key-of (juxt :date :kind)
        empty-count (if local 0 nil)
        compare-row (fn [row]
                      (if (:compare opts)
                        (merge row {:available empty-count :online_only empty-count :empty empty-count} (inventory (key-of row)))
                        row))
        present (set (map :month months))
        fields (cond-> [:date :kind :ready :total :visible :checked :missing :verify :away]
                 (:compare opts) (into [:available :online_only :empty]))]
    (when-not (vector? months) (out/fail! "bad-reply" "Black Box did not return a calendar."))
    [(cond-> (array-map :source "server catalog" :unscanned (mapv :month (remove :scanned months))
                        :absent (vec (remove present (map :month sel)))
                        :total (count rows) :coverage (mapv #(out/pick (compare-row %) fields opts) rows))
       (:compare opts) (assoc :local_folder (if local "proxies" "unavailable")
                              :local_only (vec (vals (reduce dissoc inventory (map key-of rows)))))
       (:full opts) (assoc :months months :steps (:steps reply) :profile (:profile reply) :queue (:queue reply)))
     ["Ready counts catalog matches. Visible counts filenames among the sources checked at the last server scan. Rescan if checked is below total."
      "Verify covers unindexed or changed sources, unmatched proxies and missing listings. Use --full for the breakdown."
      (if (:compare opts)
        "Available, online_only and empty are this Mac’s counts. Local-only groups have no server coverage row."
        "Use --compare for local sync counts, or blackbox backfill plan for an estimate.")]]))

(defn scan-cmd [{:keys [spec opts] :as ctx}]
  (let [scope (month! spec (:month opts))
        result (ask ctx {:action "scan" :selection [scope]})]
    (when-not (and (= (:month scope) (:month result)) (nat-int? (:files result)))
      (out/fail! "bad-reply" "Black Box did not return a scan for this month."))
    [(select-keys result [:month :files]) [(str "Run blackbox backfill calendar --month " (:month scope))]]))

(defn status-cmd [{:keys [opts] :as ctx}]
  (let [{:keys [queue] :as response} (ask ctx {:action "status"})]
    (when-not (vector? queue) (out/fail! "bad-reply" "Black Box did not return a queue."))
    [(assoc (select-keys response [:installed :people :worker :profile])
            :total (count queue)
            :queue (mapv #(out/pick (merge {:only [] :active_days nil :added_at nil} %) [:month :only :steps :added_at] opts) queue))
     ["Use blackbox backfill calendar to check coverage."]]))

(def ^:private step-fields
  [:id :requested :eligible :done :queued :blocked :todo :paid :usd :seconds])
(def ^:private step-defaults
  (zipmap (into step-fields [:title :what :photo :auto :needs :usd_at_most :todo_media_hours :unknown_length]) (repeat nil)))

(defn- work [{:keys [opts spec] :as ctx} action]
  (let [dates (selection ctx true)
        ids (choices ctx :steps steps)
        media (choices ctx :kinds kinds)
        queue? (= action "queue")
        confirm (:confirm opts)]
    (when (and queue? (not (re-matches #"[0-9a-f]{64}" (or confirm ""))))
      (flags/usage! spec "Use --confirm with the digest from a reviewed plan."))
    ;; Catch invalid field requests before sending a mutation.
    (out/pick step-defaults step-fields opts)
    (let [body (cond-> {:action action :selection dates :steps ids :kinds media}
                 queue? (assoc :confirm confirm))
          result (ask ctx body)]
      (when-not (and (vector? (:steps result)) (contains? #{"planned" "queued" "complete" "already_queued" "blocked"} (:state result)))
        (out/fail! "bad-reply" "Black Box did not return a review. Check backfill status before retrying."))
      [(assoc (if (:full opts) result (dissoc result :proxies))
              :steps (mapv #(out/pick (merge step-defaults %) step-fields opts) (:steps result)))
       (cond-> []
         (false? (:installed result)) (conj "The server worker is not installed. Queued work will wait.")
         (and (false? (:people result)) (some #{"voices" "faces" "photo_faces"} ids))
         (conj "Prints wait until People is enabled on the server.")
         (pos? (:verify result 0)) (conj "The server will verify sources first. Matching outputs will be reused.")
         (pos? (:conditional result 0)) (conj "Translation depends on the language detected in the transcript.")
         (pos? (:blocked result 0)) (conj "Rescan the month and check unmatched proxies on the server before retrying.")
         (:confirm result) (conj "Review the steps and charges. To submit, repeat the same options with backfill queue --confirm <digest>.")
         (not (:confirm result)) (conj "Run blackbox backfill status to see the server queue."))])))

(defn plan-cmd [ctx] (work ctx "plan"))
(defn queue-cmd [ctx] (work ctx "queue"))
