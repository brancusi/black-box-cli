(ns black-box-cli.mcp-tools
  "Closed schemas for the backfill tools. Only these typed values are passed to CLI handlers.
  No shell commands, paths, environment changes or arbitrary flag lists."
  (:require
   [black-box-cli.backfill-input :as input]
   [clojure.string :as str]))

(defn- object [properties required]
  (cond-> {:type "object" :properties properties :additionalProperties false}
    (seq required) (assoc :required required)))

(defn- strings [values]
  {:type "string" :enum values})

(defn- items [item n]
  {:type "array" :items item :minItems 1 :maxItems n :uniqueItems true})

(def ^:private date-input {:type "string" :pattern "^[1-9][0-9]{3}-[0-9]{2}-[0-9]{2}$"})
(def ^:private month-input {:type "string" :pattern "^[1-9][0-9]{3}-(0[1-9]|1[0-2])$"})
(def ^:private digest {:type "string" :pattern "^[a-f0-9]{64}$"})
(def ^:private uuid {:type "string" :pattern "^[a-fA-F0-9]{8}(-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}$"})
(def ^:private offset {:type "integer" :minimum 0 :maximum 2147483648})
(def ^:private kinds (items (strings input/kinds) 3))
(def ^:private steps (items (strings input/steps) (count input/steps)))
(def ^:private fields
  (assoc (items {:type "string" :pattern "^[a-z][a-z0-9_]{0,63}$"} 40)
         :description "Keep only these row fields, in order. Full returns every field."))
(def ^:private dates
  {:month (items month-input 240) :day (items date-input 7440)
   :week (assoc date-input :description "Any date in the Monday to Sunday week.")
   :from date-input :to date-input :kinds kinds})
(def ^:private work (assoc dates :steps steps))
(def ^:private retry-scope {:month month-input :reason (strings input/retry-reasons)})

(defn- batch [submit?]
  (let [day {:type "string" :pattern "^([0-9]{2}|other)$"}
        scope (object {:month month-input :days (items day 32)} ["month"])
        card (object {:id uuid :kinds kinds :steps steps :selection (items scope 240)}
                     (cond-> ["selection" "kinds" "steps"] submit? (conj "id")))]
    {:staged {:type "boolean" :enum [true] :description "Use the current cards on this Mac."}
     :cards (dissoc (items card 24) :uniqueItems)}))

(def ^:private definitions
  ;; The last column gates both discovery and execution. Reads remain available without any switch.
  [["gaps" "Find saved catalog gaps. Defaults to all proxy types. Missing is confirmed, verify needs checking. Group by file for basenames and reasons. Use state excluded to see empty_audio on speech steps. Check unscanned before concluding coverage."
    (assoc dates :group (strings input/groups) :state (strings input/states)
           :steps (items (strings (conj input/steps "all")) (count input/steps))
           :offset offset :limit {:type "integer" :minimum 1 :maximum 100} :snapshot digest)]
   ["months" "Saved monthly inventory, estimates, rates and budget. Use full for the step breakdown."
    (select-keys dates [:month])]
   ["calendar" "Saved coverage by media type. Full adds daily step counts. Compare explicitly checks this Mac’s proxy directory entries."
    (assoc dates :compare {:type "boolean"})]
   ["inventory" "Count this Mac’s proxy directory entries by date and kind. Local availability alone cannot establish server coverage." dates]
   ["status" "Read one server snapshot. Choose queue (default), active for file phases and separate FileFlows activity, stages for checked counts, attempts for recent outcomes or issues for pending failures, recoveries and retry times. Older servers may omit details."
    {:view (strings input/status-views)}]
   ["retries" "Review limited failures on existing requests for one month and cause. Starts no work. Keep the confirmation digest."
    retry-scope ["month" "reason"]]
   ["reset-retries" "Release only reviewed failures after fixing the cause and obtaining user approval. Paid work may resume. Keep the same month, reason and confirmation digest."
    (assoc retry-scope :confirm digest) ["month" "reason" "confirm"] :allow-retry-reset]
   ["staged" "List unsent cards saved on this Mac." {}]
   ["files" "Preview filenames, holds and overlap. Choose dates and steps, or staged or cards for the last card in a batch."
    (assoc (merge work (batch false)) :offset offset)]
   ["plan" "Preview one selection including dependencies, costs and settings. Requires dates and steps. Starts no work."
    work ["steps"]]
   ["review" "Preview a batch. Use staged or cards. Keep the returned IDs and order. Review charges with the user before any submission."
    (batch false)]
   ["stage" "Save one draft in this Mac’s Staged tab. Requires dates and steps. Does not submit work."
    (assoc work :id uuid) ["steps"] :allow-stage]
   ["edit" "Move, replace or remove one unsent card by its exact ID. Only replace takes new dates and steps. Ask before changing a draft."
    (assoc work :id uuid :operation (strings ["earlier" "later" "remove" "replace"])) ["id" "operation"] :allow-edit]
   ["queue" "Submit one reviewed plan. May start paid processing immediately. Use the identical selection and confirm digest only after explicit user approval."
    (assoc work :confirm digest) ["steps" "confirm"] :allow-queue]
   ["submit" "Submit an approved batch. Use staged or exact reviewed cards and confirm digest. May start paid processing immediately."
    (assoc (batch true) :confirm digest) ["confirm"] :allow-queue]
   ["scan" "Ask the server for a fresh storage listing of one month. Requires explicit user approval."
    {:month month-input} ["month"] :allow-scan]])

(defn available
  "The fixed tool list for this process with CLI operation names kept separately from public definitions."
  [permissions]
  (for [[op description props required permission] definitions
        :when (or (nil? permission) (permission permissions))]
    [op {:name (str "blackbox_backfill_" (str/replace op "-" "_"))
         :description description
         :inputSchema (object (cond-> (assoc props :full {:type "boolean" :description "Include all report details."})
                                (#{"gaps" "calendar" "inventory" "status" "files" "plan" "queue"} op)
                                (assoc :fields fields)) required)
         :annotations {:readOnlyHint (nil? permission) :destructiveHint (boolean (#{:allow-queue :allow-edit :allow-retry-reset} permission))
                       :openWorldHint (not (#{"inventory" "staged"} op))}}]))

(defn- accepts? [{:keys [type enum pattern properties required items minItems maxItems uniqueItems minimum maximum]} v]
  (and (or (nil? enum) (some #{v} enum))
       (case type
         "boolean" (boolean? v)
         "integer" (and (integer? v) (<= minimum v maximum))
         "string" (and (string? v) (or (nil? pattern) (re-matches (re-pattern pattern) v)))
         "array" (and (vector? v) (<= minItems (count v) maxItems)
                      (or (not uniqueItems) (apply distinct? v)) (every? #(accepts? items %) v))
         "object" (and (map? v) (every? #(contains? v (keyword %)) required)
                       (every? (fn [[k value]] (and (contains? properties k) (accepts? (get properties k) value))) v))
         false)))

(defn options
  "Check the advertised schema, then translate only typed choice lists into the handler's CSV form."
  [tool args]
  (when (accepts? (:inputSchema tool) args)
    (cond-> args
      (:fields args) (update :fields #(str/join "," %))
      (:kinds args) (update :kinds #(str/join "," %))
      (:steps args) (update :steps #(str/join "," %)))))
