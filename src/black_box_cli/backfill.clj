(ns black-box-cli.backfill
  "Reviewed archive work through the running Black Box. No engine, NAS paths or credentials on an editor.
  The inventory command is independent, reading only the local proxy directory entries."
  (:require
   [black-box-cli.app :as app]
   [black-box-cli.backfill-input :as input]
   [black-box-cli.backfill-status :as status]
   [black-box-cli.flags :as flags]
   [black-box-cli.meta :as meta]
   [black-box-cli.out :as out]
   [black-box-cli.proxies :as proxies]
   [cheshire.core :as json]
   [clojure.string :as str])
  (:import
   (java.time LocalDate)))

(def ^:private kinds input/kinds)
(def ^:private steps (into ["proxy"] input/steps))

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

(defn- request-help [action code]
  (cond
    (and (#{"retries" "reset_retries"} action) (= code "backfill_review"))
    ["Check blackbox backfill status --view issues. Review the month and reason again with blackbox backfill retries."]
    (= code "backfill_review") ["Check the server calendar and review a fresh plan before queueing."]
    (#{"no-black-box" "black-box-too-old" "app_not_running" "no_server" "no_role" "server_too_old"} code)
    (app/help-for code "editor backfill")
    (#{"queue" "submit"} action)
    ["Check blackbox backfill status --full for the request or receipt before considering another submission."]
    (= action "reset_retries")
    ["Check blackbox backfill status --view issues. If the receipt was lost, resend only the same confirmation."]
    (#{"draft" "edit"} action)
    ["Check blackbox backfill staged on this Mac before changing the draft again."]
    (= "engine_unavailable" code)
    ["Check the server connection. If a log reference is shown, give it to the owner to find backfill.request.failed."]
    :else (app/help-for code "editor backfill")))

(defn- ask [{:keys [env spec]} body]
  (let [request (cond-> body
                  (#{"days" "months" "files" "plan" "stage"} (:action body)) (assoc :cached true))
        wire (json/generate-string request)
        _ (when (> (alength (.getBytes wire "UTF-8")) 65536)
            (flags/usage! spec "Choose a smaller selection or batch. The app accepts up to 64 KiB."))
        [result problem] (app/ask env ["backfill" "request"] wire)]
    (when-let [{:keys [code message]} (or problem (:error result))]
      (out/fail! code message {:help (request-help (:action body) code)}))
    result))

(defn- paging! [{:keys [opts spec]}]
  (when-not (<= 0 (:offset opts 0) 2147483648)
    (flags/usage! spec "Choose a nonnegative --offset up to 2147483648."))
  (when-not (<= 1 (:limit opts 40) 100)
    (flags/usage! spec "Choose a --limit from 1 to 100."))
  (when (and (:snapshot opts) (not (input/digest? (:snapshot opts))))
    (flags/usage! spec "Use the --snapshot value from the first page.")))

(defn- gap-request [{:keys [opts spec] :as ctx}]
  (paging! ctx)
  (doseq [[key values] [[:state input/states] [:group input/groups]]]
    (when (and (key opts) (not (some #{(key opts)} values)))
      (flags/usage! spec (str "Choose --" (name key) " from " (str/join ", " values)))))
  (let [sel (selection ctx false)]
    (cond-> (assoc (select-keys opts [:state :group :limit :offset :snapshot]) :action "gaps")
      sel (assoc :selection sel)
      (:kinds opts) (assoc :kinds (choices ctx :kinds kinds))
      (:steps opts) (assoc :steps (if (= "all" (:steps opts)) input/steps (choices ctx :steps input/steps))))))

(def ^:private gap-counts [:total :eligible :ready :missing :verify :conditional :queued :blocked :away :excluded :matched])
(def ^:private gap-file [:date :kind :step :id :name :state :reason :queued :blocked :hold])

(defn gaps-cmd
  "One paged catalog query. The server counts all matching pairs before limiting the result."
  [{:keys [opts] :as ctx}]
  (let [request (gap-request ctx)
        file? (= "file" (:group opts))
        fields (if file? gap-file (into [:date :kind :step] gap-counts))
        extra (if file?
                [:needs :size :scanned_at :listing :flags]
                [:checked :visible :offline :catalog_only :path_only :previous :visible_unverified :away_done :reasons])
        _ (out/pick (zipmap (into fields extra) (repeat nil)) fields opts)
        {:keys [rows steps summary total snapshot scans unscanned next_offset] :as reply} (ask ctx request)]
    (when-not (and (vector? rows) (vector? steps) (vector? scans) (vector? unscanned)
                   (nat-int? total) (every? #(nat-int? (% summary)) gap-counts)
                   (input/digest? snapshot) (= (:offset opts 0) (:offset reply))
                   (= (:group opts "month") (:group reply)) (= (:state opts "gaps") (:state reply)))
      (out/fail! "bad-reply" "Black Box did not return a catalog gap report."))
    [(let [dates (sort (keep :scanned_at scans))
           details (if (:full opts) reply
                       (-> reply
                           (dissoc :scans :profile)
                           (assoc :scanned_months (count scans)
                                  :oldest_scan (first dates) :newest_scan (last dates)
                                  :steps (mapv #(out/pick % (into [:step] gap-counts) {}) steps))))
           report (assoc details :shown (count rows) :rows (mapv #(out/pick % fields opts) rows))
           order [:source :coverage :group :state :kinds :files :matched_files :summary :steps :inapplicable_steps :unscanned :scanned_months
                  :oldest_scan :newest_scan :scans :profile :installed :people :total :shown :offset :next_offset :snapshot :rows]]
       (out/pick report (filterv #(contains? report %) order) {}))
     (cond-> ["Saved server scans only. Missing is confirmed. Verify needs a check. Conditional depends on language."
              "Total counts matching rows. Summary counts source and step pairs before filtering. Queued and blocked can overlap gaps."]
       (pos? (:conditional summary))
       (conj "Summary total includes conditional translations. Eligible counts only known applicable steps.")
       (seq (:inapplicable_steps reply))
       (conj "Steps outside the selected media types are listed in inapplicable_steps.")
       (or (empty? scans) (seq unscanned))
       (conj "Coverage is unknown for unscanned months. Ask before requesting a server scan.")
       next_offset (conj (str "Continue with --offset " next_offset " --snapshot " snapshot))
       (not file?) (conj "Use --group file for filenames and reasons. Use --full for scan dates and evidence."))]))

(defn months-cmd
  "The Backfill overview, including the budget, profile and optional full per-step estimates."
  [{:keys [opts] :as ctx}]
  (let [sel (selection ctx false)
        {:keys [months] :as reply} (ask ctx (cond-> {:action "months" :split true} sel (assoc :selection sel)))
        present (set (map :month months))]
    (when-not (vector? months) (out/fail! "bad-reply" "Black Box did not return a monthly overview."))
    [(assoc reply :total (count months) :unscanned (mapv :month (remove :scanned months))
            :absent (vec (remove present (map :month sel)))
            :months (if (:full opts) months
                        (mapv #(select-keys % [:month :scanned :scanned_at :files :bytes :kinds :not_here_yet]) months)))
     ["Known months from saved scans and catalog records. Use --full for every step and estimate."]]))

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
        reply (ask ctx (cond-> {:action "days" :split true} sel (assoc :selection sel)))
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
       (:full opts) (merge reply))
     ["Ready counts catalog matches. Visible counts filenames among the sources checked at the last server scan. Rescan if checked is below total."
      "Verify covers unindexed or changed sources, unmatched proxies and missing listings. Use --full for the breakdown."
      (if (:compare opts)
        "Available, online_only and empty are this Mac’s counts. Local-only groups have no server coverage row."
        "Use backfill gaps --group file for details, --compare here for local counts, or backfill plan for an estimate.")]]))

(defn scan-cmd [{:keys [spec opts] :as ctx}]
  (let [scope (month! spec (:month opts))
        result (ask ctx {:action "scan" :selection [scope]})]
    (when-not (and (= (:month scope) (:month result)) (nat-int? (:files result)))
      (out/fail! "bad-reply" "Black Box did not return a scan for this month."))
    [(select-keys result [:month :files]) [(str "Run blackbox backfill calendar --month " (:month scope))]]))

(defn- speech-estimate? [total {:keys [provider recordings known_seconds unknown_length estimated_usd] :as speech}]
  (if total
    (and (#{"deepgram" "local"} provider)
         (pos-int? recordings) (<= recordings total) (nat-int? unknown_length) (<= unknown_length recordings)
         (number? known_seconds) (<= 0 known_seconds)
         (if (pos? unknown_length)
           (nil? estimated_usd)
           (and (number? estimated_usd) (<= 0 estimated_usd))))
    (nil? speech)))

(defn- retry-report? [{:keys [month reason confirm]} {:keys [state files attempts steps sample notice receipt] :as reply}]
  (and (= month (:month reply)) (= reason (:reason reply))
       (nat-int? files) (nat-int? attempts) (<= files attempts)
       (map? steps) (= (zero? files) (empty? steps))
       (every? #(and (pos-int? %) (<= % files)) (vals steps))
       (speech-estimate? (:transcript steps) (:speech reply))
       (vector? sample) (= (min 5 files) (count sample))
       (every? #(and (string? %) (re-matches #"[0-9a-f]{16}" %)) sample)
       (string? notice) (not (str/blank? notice))
       (if confirm
         (and (pos? files) (#{"reset" "already_reset"} state) (= receipt confirm) (nil? (:confirm reply)))
         (and (nil? receipt)
              (if (pos? files)
                (and (= "review" state) (input/digest? (:confirm reply)))
                (and (= "empty" state) (zero? attempts) (nil? (:confirm reply))))))))

(defn- retries [{:keys [spec opts] :as ctx} apply?]
  (let [{:keys [month reason confirm]} opts
        scope (month! spec month)]
    (when-not (some #{reason} input/retry-reasons)
      (flags/usage! spec (str "Choose --reason from " (str/join ", " input/retry-reasons))))
    (when (and apply? (not (input/digest? confirm)))
      (flags/usage! spec "Use --confirm with the digest returned by blackbox backfill retries."))
    (let [body (cond-> {:action (if apply? "reset_retries" "retries") :selection [scope] :reason reason}
                 apply? (assoc :confirm confirm))
          {:keys [state wake installed] :as reply} (ask ctx body)]
      (when-not (retry-report? opts reply)
        (out/fail! "bad-reply" "Black Box did not return a matching retry report."
                   {:help (request-help (:action body) "bad-reply")}))
      [(select-keys reply [:state :month :reason :files :attempts :steps :speech :sample :notice :confirm :receipt :installed :wake])
       (case state
         "empty" ["No eligible limited failures matched. Check blackbox backfill status --view issues for other holds."]
         "review" ["Confirm the cause is fixed and review any paid steps before resuming."
                   (str "blackbox backfill reset-retries --month " month " --reason " reason " --confirm " (:confirm reply))]
         (cond-> ["Check blackbox backfill status --view issues for progress. A reset is not a completion receipt."]
           (= state "already_reset") (conj "This confirmation was already applied. No further attempts were released.")
           (false? installed) (conj "The server worker is not installed. Queued work will wait.")
           (false? wake) (conj "The worker did not wake. The normal schedule still applies.")))])))

(defn retries-cmd
  "Review eligible limited failures with one explicit month and cause."
  [ctx]
  (retries ctx false))

(defn reset-retries-cmd
  "Apply a reviewed retry reset to already queued work."
  [ctx]
  (retries ctx true))

(defn status-cmd
  "One activity request, regardless of the selected view."
  [{:keys [spec opts] :as ctx}]
  (status/validate! spec opts)
  (status/report (ask ctx {:action "activity"}) opts))

(defn- work-request [{:keys [spec] :as ctx} action]
  (let [dates (selection ctx true)
        ids (choices ctx :steps steps)
        both? (some #{"proxy"} ids)]
    (when (and both? (some #{"video_proxy" "audio_copy"} ids))
      (flags/usage! spec "Choose video_proxy and audio_copy separately or use proxy for both."))
    (cond-> {:action action :selection dates :steps ids :kinds (choices ctx :kinds kinds)}
      (not both?) (assoc :split true))))

(defn- drafts [ctx request]
  (let [{:keys [cards]} (ask ctx request)]
    (when-not (input/drafts? cards) (out/fail! "bad-reply" "Black Box did not return this Mac’s staged cards."))
    cards))

(defn- draft-list [cards]
  [{:source "this Mac" :total (count cards) :cards cards}
   [(cond (empty? cards) "Use backfill stage to save a selection on this Mac."
          (> (count cards) 24) "Review up to 24 cards at a time with backfill review --cards -."
          :else "Use backfill review --staged to check the batch and charges.")]])

(defn staged-cmd
  "This Mac's unsent choices. They contain no reusable cost approvals."
  [ctx]
  (draft-list (drafts ctx {:action "drafts"})))

(defn- save-card [{:keys [spec opts] :as ctx} request id]
  (let [choices (select-keys (work-request ctx "plan") [:selection :kinds :steps])
        card (assoc choices :id (or id (str (random-uuid))))
        plan (ask ctx (assoc request :cards (input/cards! spec [card] false)))]
    (when-not (and (= (:id card) (:card plan)) (vector? (:steps plan)) (nat-int? (:work plan)))
      (out/fail! "bad-reply" "Check backfill staged before retrying this card."))
    [{:source "this Mac" :state "staged" :card card :plan (if (:full opts) plan (dissoc plan :proxies :jobs))}
     ["Saved in Staged on this Mac. No processing started. Check overlaps and charges with backfill review --staged."]]))

(defn stage-cmd
  "Append exactly one draft through the running app. The app previews it before saving."
  [{:keys [opts] :as ctx}]
  (save-card ctx {:action "draft"} (:id opts)))

(defn edit-cmd
  "Address a saved draft by ID. A replacement is previewed and saved with a new ID."
  [{:keys [spec opts] :as ctx}]
  (let [{:keys [operation id]} opts
        body {:action "edit" :operation operation :target id}]
    (when-not (and (input/card-id? id) (#{"replace" "earlier" "later" "remove"} operation))
      (flags/usage! spec "Use the exact staged --id and --operation replace, earlier, later or remove."))
    (if (= operation "replace")
      (save-card ctx body nil)
      (do
        (when (some opts [:day :week :month :from :to :kinds :steps])
          (flags/usage! spec "Only replace accepts dates, kinds and steps."))
        (draft-list (drafts ctx body))))))

(defn- batch [{:keys [spec opts] :as ctx} submit?]
  (let [{:keys [staged cards]} opts]
    (when (or (= (boolean staged) (some? cards)) (some opts [:day :week :month :from :to :kinds :steps]))
      (flags/usage! spec "Choose --staged or --cards - alone, without date, kinds or step flags."))
    (cond
      staged (let [saved (drafts ctx {:action "drafts"})]
               (when (empty? saved) (out/fail! "no-cards" "There are no staged cards on this Mac."))
               (input/cards! spec saved false))
      (= "-" cards) (input/cards! spec (input/stdin-cards spec) (not submit?))
      (vector? cards) (input/cards! spec cards (not submit?))
      :else (flags/usage! spec "Use --cards - with one JSON array on stdin."))))

(defn- review-batch [{:keys [spec opts] :as ctx} submit?]
  (when (and submit? (not (input/digest? (:confirm opts))))
    (flags/usage! spec "Use --confirm with the digest from a reviewed batch."))
  (let [cards (batch ctx submit?)
        body (cond-> {:action (if submit? "submit" "stage") :cards cards}
               submit? (assoc :confirm (:confirm opts)))
        {:keys [plans state confirm] :as result} (ask ctx body)]
    (when-not (and (vector? plans) (or (nil? confirm) (input/digest? confirm))
                   (if submit? (#{"queued" "received"} state) (= state "staged"))
                   (if (= state "received") (empty? plans) (= (mapv :id cards) (mapv :card plans))))
      (out/fail! "bad-reply" "Black Box did not return the reviewed cards in order. Check backfill status before retrying."))
    [(assoc result :total (count cards) :cards cards
            :plans (if (:full opts) plans (mapv #(dissoc % :jobs :proxies) plans)))
     (cond-> [(if submit? "Check backfill status for progress."
                  "Preview only. Use --full for filenames. Overlapping cards stay independent. The runner rechecks completed work.")]
       confirm (conj "Review every card and charge before backfill submit. Use the identical cards and --confirm digest.")
       (and (not submit?) (nil? confirm)) (conj "Nothing can be submitted. Check completed steps, holds and unavailable months.")
       (= state "received") (conj "This batch was already received. No additional work was queued.")
       (false? (:installed result)) (conj "The server worker is not installed. Queued work will wait."))]))

(defn review-cmd
  "Request a server preview without writing local drafts or sending work."
  [ctx]
  (review-batch ctx false))

(defn submit-cmd
  "Confirm the exact reviewed batch. The server rechecks the selection, profiles, coverage and charges."
  [ctx]
  (review-batch ctx true))

(defn files-cmd
  "Preview a single selection or the last card in a batch including overlaps with its predecessors."
  [{:keys [opts] :as ctx}]
  (paging! ctx)
  (let [offset (:offset opts 0)
        fields [:id :name :month :day :kind :steps :verify :conditional :held :hold :covered]
        defaults (zipmap (conj fields :size) (repeat nil))
        _ (out/pick defaults fields opts)
        request (if (or (:staged opts) (:cards opts))
                  {:action "files" :cards (batch ctx false)}
                  (work-request ctx "files"))
        {:keys [jobs job_count] :as result} (ask ctx (assoc request :offset offset))]
    (when-not (and (vector? jobs) (nat-int? job_count) (= offset (:offset result)))
      (out/fail! "bad-reply" "Black Box did not return a file preview."))
    [(assoc (if (:full opts) result (select-keys result [:card :files :affected :work :overlap :blocked :snapshot :offset]))
            :total job_count :shown (count jobs) :jobs (mapv #(out/pick (merge defaults %) fields opts) jobs))
     (cond-> ["Preview only. Covered steps overlap earlier requests. Review work and cost before submission."]
       (< (+ offset (count jobs)) job_count)
       (conj (str "Continue with --offset " (+ offset (count jobs)) ". Compare snapshot values across pages.")))]))

(def ^:private step-fields
  [:id :requested :eligible :done :queued :blocked :todo :paid :usd :seconds])
(def ^:private step-defaults
  (zipmap (into step-fields [:title :what :photo :auto :needs :usd_at_most :todo_media_hours :unknown_length]) (repeat nil)))

(defn- work [{:keys [opts spec] :as ctx} action]
  (let [{ids :steps :as request} (work-request ctx action)
        queue? (= action "queue")
        confirm (:confirm opts)]
    (when (and queue? (not (input/digest? confirm)))
      (flags/usage! spec "Use --confirm with the digest from a reviewed plan."))
    ;; Catch invalid field requests before sending a mutation.
    (out/pick step-defaults step-fields opts)
    (let [body (cond-> request queue? (assoc :confirm confirm))
          result (ask ctx body)]
      (when-not (and (vector? (:steps result)) (contains? #{"planned" "queued" "complete" "already_queued" "blocked"} (:state result)))
        (out/fail! "bad-reply" "Black Box did not return a review. Check backfill status before retrying."))
      [(assoc (if (:full opts) result (dissoc result :proxies))
              :steps (mapv #(out/pick (merge step-defaults %) step-fields opts) (:steps result)))
       (cond-> []
         (false? (:installed result)) (conj "The server worker is not installed. Queued work will wait.")
         (true? (:wake result)) (conj "The server requested a worker start.")
         (false? (:wake result)) (conj "Work was queued. The server will check on its usual schedule.")
         (and (false? (:people result)) (some #{"voices" "faces" "photo_faces"} ids))
         (conj "Prints wait until People is enabled on the server.")
         (pos? (:verify result 0)) (conj "The server will verify sources first. Matching outputs will be reused.")
         (pos? (:conditional result 0)) (conj "Translation depends on the language detected in the transcript.")
         (pos? (:blocked result 0)) (conj "Rescan the month and check unmatched proxies on the server before retrying.")
         (:confirm result) (conj "Review the steps and charges. To submit, repeat the same options with backfill queue --confirm <digest>.")
         (not (:confirm result)) (conj "Run blackbox backfill status to see the server queue."))])))

(defn plan-cmd [ctx] (work ctx "plan"))
(defn queue-cmd [ctx] (work ctx "queue"))
