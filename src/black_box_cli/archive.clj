(ns black-box-cli.archive
  "The commands over what was said: `search`, `line`, `transcript` and `footage`, and what the home view
  shows of the index. Each builds plain data for `out`; the queries run in this Mac's index (black-box-cli.index)."
  (:require
   [babashka.fs :as fs]
   [black-box-cli.db :as db]
   [black-box-cli.ids :as ids]
   [black-box-cli.index :as index]
   [black-box-cli.out :as out]
   [black-box-cli.people :as people]
   [black-box-cli.probe :as probe]
   [black-box-cli.shots :as shots]
   [black-box-cli.sync :as sync]
   [black-box-cli.tc :as tc]
   [cheshire.core :as json]
   [clojure.string :as str])
  (:import
   (java.text Normalizer Normalizer$Form)))

(def video-exts
  "What counts as video for --video: the original's extension."
  ["mp4" "mov" "mxf" "m4v" "avi" "mkv" "mts" "braw" "r3d" "crm"])

(defn- nfc [s] (Normalizer/normalize (str s) Normalizer$Form/NFC))

(defn day-of
  "YYYY-MM-DD from the date folders of `rel`, or nil."
  [rel]
  (when-let [[_ y m d] (re-find #"/(\d{4})/(\d{2})/(\d{2})/" (str "/" rel))]
    (str y "-" m "-" d)))

(defn version-of
  "The transcript version a command reads: --transcripts, else the default."
  [opts]
  (or (:transcripts opts) index/default-version))

(defn- scope
  "The SQL condition on transcripts `t` for the scope flags in `opts`, and its parameters."
  [opts]
  (let [{:keys [day month path video rels]} opts
        dates (concat (map (fn [d] (let [[y m dd] (str/split d #"-")] (str "%/" y "/" m "/" dd "/%"))) day)
                      (map (fn [mo] (let [[y m] (str/split mo #"-")] (str "%/" y "/" m "/%"))) month))
        params (into {:version (version-of opts)}
                     (map-indexed (fn [i v] [(keyword (str "d" i)) v]) dates))
        ors (map-indexed (fn [i _] (str "t.rel LIKE :d" i)) dates)
        where (cond-> ["t.version = :version"]
                (seq ors) (conj (str "(" (str/join " OR " ors) ")"))
                path (conj "t.rel LIKE :path")
                video (conj (str "(" (str/join " OR " (map-indexed (fn [i _] (str "lower(t.source_name) LIKE :v" i))
                                                                   video-exts))
                                 ")"))
                rels (conj "t.rel IN (SELECT value FROM json_each(:rels))"))]
    {:where (str/join " AND " where)
     :params (cond-> params
               path (assoc :path (str "%" (nfc path) "%"))
               rels (assoc :rels (json/generate-string (sort rels)))
               video (into (map-indexed (fn [i e] [(keyword (str "v" i)) (str "%." e)]) video-exts)))}))

(defn scope-words
  "The scope flags in words, for a command's head."
  [{:keys [day month path video] :as opts}]
  (let [parts (cond-> (vec (concat day month))
                path (conj (str "path~" path))
                video (conj "video only")
                (:photos opts) (conj "photos only")
                true (into (probe/words opts)))]
    (if (seq parts) (str/join ", " parts) "everything")))

(defn in-scope?
  "Whether the original at `rel` is in the scope flags' days, months, path and filters (for what isn't in the
  transcripts' index: frames, shots, facts). `video?` says whether it's video when its extension can't."
  ([opts rel] (in-scope? opts rel nil))
  ([{:keys [day month path video rels]} rel video?]
   (let [d (or (day-of rel) "")]
     (boolean
      (and (or (and (empty? day) (empty? month))
               (some #{d} day)
               (some #(str/starts-with? d %) month))
           (or (nil? path) (str/includes? rel (nfc path)))
           (or (not video) video? (some #(str/ends-with? (str/lower-case rel) (str "." %)) video-exts))
           (or (nil? rels) (contains? rels rel)))))))

(defn proxy-of
  "The clip's MP4 or MOV proxy in media_meta, or an exact audio copy at <rel>. Never the NAS."
  [meta rel]
  (when meta
    (some (fn [p] (when (fs/exists? p) (str p)))
          [(fs/path meta "proxies" (str rel ".proxy.mp4"))
           (fs/path meta "proxies" (str rel ".proxy.mov"))
           (fs/path meta "proxies" rel)])))

(def ^:private line-cols
  "c.id, c.transcript_id, c.n, c.start, c.end, c.text, c.speaker, t.rel, t.version, t.json_sha256, t.source_name,
   t.source_sha256, t.duration, t.clock_kind, t.start_tc, t.rate, t.tod_s")

(defn- line-row
  "Every field a line can show, in order; commands pick from these. `voices` is people/voice-names."
  [{:keys [meta voices]} r full]
  (array-map :id (:id r)
             :file (:source_name r)
             :day (day-of (:rel r))
             :at (tc/hms (:start r))
             :end (tc/hms (:end r))
             :speaker (:speaker r)
             :text (out/cut (:text r) full)
             :rel (:rel r)
             :tc (tc/source-tc r (:start r))
             :seconds (tc/round-to (:start r) 3)
             :proxy (proxy-of meta (:rel r))
             :person (get voices [(:rel r) (:version r) (:json_sha256 r) (:speaker r)])))

(def ^:private fields-hint
  "Add `--fields id,file,day,at,speaker,text,tc,proxy` for timecode and proxy")

;; ------------------------------------------------------------------------------------------------ home

(defn home-index
  "What the home view says about the index: its counts and its months, or that it isn't built."
  [{:keys [home] :as ctx}]
  (let [path (:index (index/paths ctx))]
    (if-not (fs/exists? path)
      {:index (array-map :path (out/home-path path home) :state "not built")}
      (let [rows (db/query path "SELECT t.rel, t.duration, (SELECT count(*) FROM cues WHERE transcript_id = t.id) AS n
                                 FROM transcripts t WHERE t.version = :version;"
                           {:version index/default-version})
            months (reduce (fn [acc {:keys [rel duration n]}]
                             (let [d (day-of rel)]
                               (update acc (if d (subs d 0 7) "undated")
                                       (fn [[f h l]] [(inc (or f 0)) (+ (or h 0.0) (or duration 0.0)) (+ (or l 0) n)]))))
                           {} rows)]
        {:index (array-map :path (out/home-path path home)
                           :transcripts index/default-version
                           :files (count rows)
                           :lines (reduce + (map :n rows))
                           :hours (tc/round-to (/ (reduce + (map #(or (:duration %) 0.0) rows)) 3600.0) 1))
         :months (vec (for [[m [f h l]] (sort-by key #(compare %2 %1) months)]
                        (array-map :month m :files f :hours (tc/round-to (/ h 3600.0) 1) :lines l)))}))))

;; ------------------------------------------------------------------------------------------------ search

(defn- person-names
  "The name lines of person `id` (of `kind`, or both when nil) in the index's names."
  [path id kind]
  (filter #(= id (:person %)) (people/names (people/require! path) kind)))

(defn- voices-of
  "Where person `id` is heard, as `rel|version|transcript-sha256|label` keys for heard-sql (| is char 31)."
  [path id]
  (mapv #(str/join (char 31) ((juxt :rel :transcript :transcript_sha256 :label) %)) (person-names path id "voice")))

(def ^:private heard-sql
  "A line heard from one person: its voice's key among theirs (an IN list, so SQLite indexes it once)."
  " AND (t.rel || char(31) || t.version || char(31) || t.json_sha256 || char(31) || c.speaker)
        IN (SELECT value FROM json_each(:who))")

(defn fts-query
  "`terms` as an FTS5 query, each quoted: any of them, or all when `all`."
  [terms all]
  (str/join (if all " AND " " OR ") (map #(str "\"" (str/replace % "\"" "\"\"") "\"") terms)))

;; One moment heard on several devices (the sync map, docs/CONTRACT.md): a camera's line and a recorder's are one
;; moment when the sync map lines their starts up within `moment-s` and they share half or more of their words. Two
;; recorders' lines are one moment the same way through a camera both were heard with, whether or not the camera's
;; own line is among the hits.

(def ^:private moment-s
  "Seconds apart two devices' lines may start, once the sync map lines them up, and still be one moment."
  1.0)

(defn- word-set [text] (set (re-seq #"[\p{L}\p{N}]+" (str/lower-case (str text)))))

(defn- alike?
  "Whether two transcripts of a moment say mostly the same: half or more of all their words shared."
  [a b]
  (let [x (word-set a) y (word-set b) all (count (into x y))]
    (and (pos? all) (>= (* 2 (count (filter x y))) all))))

(defn- in-overlap?
  "Whether camera time `t` is within pair `p`'s overlap, give or take `moment-s`."
  [p t]
  (<= (- (:o0 p) moment-s) t (+ (:o1 p) moment-s)))

(defn- camera-and-recorder?
  "Whether `cam` is a camera's line and `rec` a recorder's of one moment by pair `p` (one of `rec`'s pairs)."
  [p cam rec]
  (and (= (:rel cam) (:camera_rel p)) (= (:source_sha256 cam) (:camera_sha256 p))
       (in-overlap? p (:start cam))
       (<= (abs (- (sync/recorder-time p (:start cam)) (:start rec))) moment-s)))

(defn- two-recorders?
  "Whether recorder lines `a` and `b` are one moment by pairs `p` (one of `a`'s) and `q` (one of `b`'s) with the same
  camera: `a`'s start on the camera's clock is `b`'s on its own."
  [p q a b]
  (and (= (:camera_rel p) (:camera_rel q)) (= (:camera_sha256 p) (:camera_sha256 q))
       (let [t (sync/camera-time p (:start a))]
         (and (in-overlap? p t) (in-overlap? q t)
              (<= (abs (- (sync/recorder-time q t) (:start b))) moment-s)))))

(defn- one-moment?
  "Whether lines `a` and `b` (rows with :rel :source_sha256 :start :text) are one moment, by `by-recorder` (the
  sync map's pairs by [recorder rel, sha256])."
  [by-recorder a b]
  (let [pairs-of #(by-recorder [(:rel %) (:source_sha256 %)])]
    (and (alike? (:text a) (:text b))
         (boolean
          (or (some #(camera-and-recorder? % a b) (pairs-of b))
              (some #(camera-and-recorder? % b a) (pairs-of a))
              (some (fn [p] (some #(two-recorders? p % a b) (pairs-of b))) (pairs-of a)))))))

(defn- moments
  "`rows` in rank order, grouped by moment: [[first-ranked & the same moment on other devices] …]. A line that is
  one moment with lines of several groups joins them into one, so the grouping doesn't depend on the rank order."
  [pairs rows]
  (let [by-recorder (group-by (juxt :recorder_rel :recorder_sha256) pairs)
        rank (zipmap rows (range))]
    (reduce (fn [groups r]
              (let [hit (set (keep-indexed (fn [i g] (when (some #(one-moment? by-recorder % r) g) i)) groups))]
                (if (empty? hit)
                  (conj groups [r])
                  (let [i (apply min hit)
                        joined (vec (sort-by rank (conj (into [] (mapcat groups) (sort hit)) r)))]
                    (into [] (keep-indexed (fn [j g] (cond (= j i) joined (hit j) nil :else g))) groups)))))
            []
            rows)))

(defn search-cmd
  "`blackbox search <words…>`."
  [{:keys [opts args] :as ctx}]
  (let [path (index/require-index! ctx)
        terms (vec (remove str/blank? (:terms args)))
        _ (when (empty? terms) (out/fail! "usage" "no search words" {:help ["Run `blackbox search <words>`"]}))
        {:keys [where params]} (scope opts)
        person (when (:person opts) (people/resolve! (people/require! path) (:person opts)))
        params (cond-> (assoc params :q (fts-query terms (:all opts)) :limit (:limit opts))
                 person (assoc :who (json/generate-string (voices-of path (:id person)))))
        base (str "FROM cues_fts f JOIN cues c ON c.rowid = f.rowid JOIN transcripts t ON t.id = c.transcript_id
                   WHERE cues_fts MATCH :q AND " where
                  (when person heard-sql))
        ctx (assoc ctx :voices (people/voice-names path))
        [[{:keys [total files]}] rows]
        (db/run! path (str "SELECT count(*) AS total, count(DISTINCT t.id) AS files " base ";
                            SELECT " line-cols " " base " ORDER BY bm25(cues_fts), c.id LIMIT :limit;")
                 params)
        rows (or rows [])
        head (cond-> (array-map :query (str/join " " terms)
                                :match (if (:all opts) "all words" "any word")
                                :scope (scope-words opts)
                                :transcripts (version-of opts))
               person (assoc :person (:name person)))]
    (if (empty? rows)
      [(merge head (array-map :count 0 :total 0 :result "0 lines match"))
       (if person
         ["Try fewer or other words, Italian ones too, or leave out --person"
          (str "Run `blackbox footage --person " (pr-str (:name person)) "` for where they're heard")]
         ["Try fewer or other words, Italian ones too (any word matches unless --all)"
          "Run `blackbox footage` to see which months are indexed"])]
      (let [pairs (when-not (:every-device opts) (sync/pairs-among path (map :rel rows)))
            groups (if (seq pairs) (moments pairs rows) (mapv vector rows))
            grouped (boolean (some next groups))
            person-of #(get (:voices ctx) [(:rel %) (:version %) (:json_sha256 %) (:speaker %)])
            ;; also and check are always fields, so --fields can name them; shown by default when anything grouped.
            hits (mapv (fn [[r & others]]
                         (let [row (line-row ctx r (:full opts))
                               names (distinct (keep person-of (cons r others)))]
                           (out/pick (apply array-map
                                            (concat (mapcat identity row)
                                                    [:also (not-empty (str/join ", " (map :id others)))
                                                     :check (when (next names)
                                                              (str "devices name different speakers: "
                                                                   (str/join ", " names)))]))
                                     (if grouped [:id :file :at :text :also :check] [:id :file :at :text])
                                     opts)))
                       groups)
            limit (:limit opts)]
        [(apply array-map (concat (mapcat identity head)
                                  [:count (count hits) :total total :files files :hits hits]))
         (cond-> [(str "Run `blackbox line " (get (first hits) :id "<id>") "` to see a line in context")]
           (> total (count rows))
           (conj (str "Run `blackbox search " (str/join " " terms) " --limit " (min total (* limit 3)) "` for more"))
           true (conj fields-hint))]))))

;; ------------------------------------------------------------------------------------------------ line

(defn line-cmd
  "`blackbox line <id>`."
  [{:keys [meta opts args] :as ctx}]
  (let [path (index/require-index! ctx)
        id (:id args)
        {:keys [clip cue]} (ids/parse id)
        r (db/one path (str "SELECT " line-cols " FROM cues c JOIN transcripts t ON t.id = c.transcript_id
                             WHERE t.version = :version AND t.clip = :clip AND c.n = :n;")
                  {:version index/default-version :clip clip :n cue})
        _ (when-not r
            (out/fail! "not-found" (str "no line " clip "." cue " in the index")
                       {:help ["Run `blackbox search <words>` for line ids"]}))
        context (:context opts)
        around (db/query path (str "SELECT " line-cols " FROM cues c JOIN transcripts t ON t.id = c.transcript_id
                                    WHERE c.transcript_id = :t AND c.n BETWEEN :a AND :b ORDER BY c.n;")
                         {:t (:transcript_id r) :a (- (:n r) context) :b (+ (:n r) context)})
        row (line-row (assoc ctx :voices (people/voice-names path)) r true)
        row (apply array-map (concat (mapcat identity row) [:tc_out (tc/source-tc r (:end r))]))
        shot (shots/at path (:rel r) (:start r))]
    [(apply array-map
            (concat
             [:line (out/pick row [:id :file :day :at :end :speaker :text :tc :tc_out] opts)
              :file (array-map :name (:source_name r)
                               :rel (:rel r)
                               :length (tc/hms (:duration r))
                               :proxy (proxy-of meta (:rel r)))]
             (when shot [:shot (shots/brief shot)])
             [:context (mapv (fn [x] (array-map :id (:id x)
                                                :at (tc/hms (:start x))
                                                :speaker (:speaker x)
                                                :text (out/cut (:text x) (:full opts))
                                                :this (= (:id x) (:id r))))
                             around)]))
     (cond-> [(str "Run `echo '" (:id (first around)) ".." (:id (last around))
                   "' | blackbox edl new - --title <title>` to make these lines an EDL")
              (str "Run `blackbox transcript " (:source_name r) " --day " (day-of (:rel r)) "` for the whole file")]
       shot (conj (str "Run `blackbox shots --file " (:source_name r) " --day " (day-of (:rel r))
                       "` for the file's shots")))]))

;; ------------------------------------------------------------------------------------------------ transcript

(defn- source-root
  "Where the originals are, as the transcripts say (the NAS: shown, never opened): a source_path less its rel."
  [path]
  (when-let [{:keys [source_path rel]} (db/one path "SELECT source_path, rel FROM transcripts
                                                   WHERE source_path LIKE '%/' || rel LIMIT 1;")]
    (subs source_path 0 (- (count source_path) (count rel)))))

(defn- from-facts
  "An original without a transcript (nothing said in it: slow motion records no sound), from its camera facts, as
  a transcript row stands for a file: no lines; its start timecode, or a recorder's time of day, when the facts
  have one (`clock_kind` nil when neither); its source path under the NAS root the transcripts give."
  [path f]
  {:rel (:rel f) :source_name (:name f) :source_sha256 (:sha256 f) :duration (:duration f) :rate (:rate f)
   :clock_kind (cond (and (:timecode f) (:rate f)) "timecode" (:start_s f) "time_of_day")
   :start_tc (when (:rate f) (:timecode f)) :tod_s (:start_s f)
   :source_path (some-> (source-root path) (str (:rel f)))})

(defn original-row
  "The original at `rel` as a transcript row stands for it: its transcript of `version`, else its camera facts
  (no lines, no timecode), else nil."
  [path version rel]
  (or (db/one path "SELECT * FROM transcripts WHERE version = :version AND rel = :rel;" {:version version :rel rel})
      (some->> (get (probe/facts path) rel) (from-facts path))))

(defn find-file
  "One indexed transcript by file name, part of its path or clip id (`k7f3q2ab`, as the review page copies it),
  narrowed by the scope flags. With `facts?`, an
  original nothing is said in is found by its camera facts when it has no transcript (a row without `:id`)."
  ([path opts name] (find-file path opts name false))
  ([path opts name facts?]
   (let [q (str/trim (nfc name))
         {:keys [where params]} (scope opts)
         rows (db/query path (str "SELECT t.* FROM transcripts t WHERE " where
                                  " AND (t.source_name = :q OR t.clip = :q OR t.rel LIKE :like) ORDER BY t.rel;")
                        (assoc params :q q :like (str "%" q "%")))
         exact (filter #(or (= q (:source_name %)) (= q (:clip %)) (str/ends-with? (:rel %) (str "/" q))) rows)
         rows (if (seq exact) exact rows)
         rows (if (or (seq rows) (not facts?))
                rows
                (mapv #(from-facts path %)
                      (filter #(in-scope? opts (:rel %) (= "video" (:kind %)))
                              (probe/find-original (vals (probe/facts path)) q))))]
     (cond
       (empty? rows)
       (out/fail! "not-found" (if facts?
                                (str "no file '" name "' (no transcript in " (version-of opts) ", no camera facts)")
                                (str "no transcript for '" name "' (" (version-of opts) ")"))
                  {:help ["Run `blackbox footage` to list the files" "Run `blackbox search <words>` to find a file"]})

       (next rows)
       (out/fail! "ambiguous" (str (count rows) " files match '" name "': " (str/join ", " (map :rel (take 8 rows)))
                                   (when (> (count rows) 8) " …"))
                  {:help ["Use more of the path, e.g. `09/16/src/fx3/C5274.MP4`, or add --day YYYY-MM-DD"]})

       :else (first rows)))))

(defn- covered-cue? [c covers]
  (when (seq covers)
    (let [mid (/ (+ (double (or (:start c) 0)) (double (or (:end c) 0))) 2.0)]
      (boolean (some (fn [[a b]] (<= a mid b)) covers)))))

(defn transcript-cmd
  "`blackbox transcript <file>`."
  [{:keys [meta opts args] :as ctx}]
  (let [path (index/require-index! ctx)
        t (find-file path opts (:file args))
        main-lines (db/query path "SELECT id, start, end, speaker, text FROM cues WHERE transcript_id = :t ORDER BY n;"
                             {:t (:id t)})
        comps (index/companions-for path (:version t) (:rel t) (:json_sha256 t))
        lines (if (seq comps)
                (let [all-covers (vec (mapcat :covers comps))
                      clip (ids/clip (:rel t))
                      kept (remove #(covered-cue? % all-covers) main-lines)
                      added (for [cp comps q (:cues cp)]
                              {:id (str clip "." (or (:language q) (:language cp) "c") "." (:n q))
                               :start (:start q) :end (:end q) :speaker (:speaker q) :text (:text q)})]
                  (vec (sort-by (juxt :start :end) (concat kept added))))
                main-lines)
        shown (if (:full opts) lines (take (:limit opts) lines))]
    [(array-map :file (array-map :name (:source_name t)
                                 :rel (:rel t)
                                 :day (day-of (:rel t))
                                 :length (tc/hms (:duration t))
                                 :start_tc (:start_tc t)
                                 :language (:language t)
                                 :proxy (proxy-of meta (:rel t))
                                 :transcripts (:version t))
                :count (count shown)
                :total (count lines)
                :lines (if (seq lines)
                         (mapv (fn [x] (array-map :id (:id x) :at (tc/hms (:start x)) :speaker (:speaker x)
                                                  :text (out/cut (:text x) (:full opts))))
                               shown)
                         "0 lines (no speech in this file)"))
     (cond-> []
       (< (count shown) (count lines))
       (conj (str "Run `blackbox transcript " (:file args) " --full` for all " (count lines) " lines"))
       true (conj "Run `blackbox line <id>` for a line in context, with its timecode and proxy"))]))

;; ------------------------------------------------------------------------------------------------ footage

(defn- ranges-text [ranges]
  (when (seq ranges) (str/join ", " (map (fn [[a b]] (str (tc/hms a) "-" (tc/hms b))) ranges))))

(defn- ranges-length [ranges]
  (when (seq ranges) (tc/hms (reduce + (map (fn [[a b]] (- b a)) ranges)))))

(defn- with-person
  "The files of `rows` where person `id` is heard or seen, each with when: the names' ranges, joined on the file's
  rel and transcript."
  [path id rows]
  (let [names (group-by (juxt :rel :transcript :transcript_sha256) (person-names path id nil))]
    (keep (fn [r]
            (let [ns (get names [(:rel r) (:version r) (:json_sha256 r)])
                  heard (sort (mapcat :ranges (filter #(= "voice" (:kind %)) ns)))
                  seen (sort (mapcat :ranges (filter #(= "face" (:kind %)) ns)))]
              (when (or (seq heard) (seq seen))
                (assoc r :heard heard :seen seen))))
          rows)))

(defn footage-cmd
  "`blackbox footage [--person <name>]`."
  [{:keys [opts] :as ctx}]
  (let [path (index/require-index! ctx)
        {:keys [where params]} (scope opts)
        person (when (:person opts) (people/resolve! (people/require! path) (:person opts)))
        rows (db/query path (str "SELECT t.*, (SELECT count(*) FROM cues WHERE transcript_id = t.id) AS n,
                                  (SELECT count(DISTINCT speaker) FROM cues WHERE transcript_id = t.id) AS speakers
                                  FROM transcripts t WHERE " where " ORDER BY t.rel;")
                       params)
        rows (if person (vec (with-person path (:id person) rows)) rows)
        facts (probe/facts path)
        ;; with the camera facts, the files nothing is said in too (slow motion records no sound)
        rows (if (or person (empty? facts))
               rows
               (let [have (set (map :rel rows))]
                 (->> (vals facts)
                      (remove #(have (:rel %)))
                      (filter #(in-scope? opts (:rel %) (= "video" (:kind %))))
                      (map (fn [f] {:source_name (:name f) :rel (:rel f) :duration (:duration f) :n 0 :speakers 0}))
                      (concat rows)
                      (sort-by :rel)
                      vec)))
        head (cond-> (array-map :scope (scope-words opts)) person (assoc :person (:name person)))
        in-photos (when person
                    (->> (people/photo-faces (people/require! path) (:id person))
                         (map :rel) distinct (filter #(in-scope? (dissoc opts :video) %)) count))
        photos-line (when (and in-photos (pos? in-photos))
                      (str "Run `blackbox photos --person " (pr-str (:name person)) "` for the " in-photos
                           " photo" (when (> in-photos 1) "s") " they're in"))]
    (if (empty? rows)
      [(merge head (array-map :count 0 :total 0 :result (cond person (str "0 files where " (:name person) " is heard or seen in scope")
                                                              (seq facts) "0 files in scope"
                                                              :else "0 files with transcripts in scope")))
       (cond-> ["Run `blackbox` to see which months are indexed"]
         photos-line (conj photos-line)
         (probe/asked? opts) (conj "Loosen --device, --fps, --res… (`blackbox footage --fields file,device,res,fps` shows what's there)"))]
      (let [shown (if (:full opts) rows (take (:limit opts) rows))
            row (fn [r] (apply array-map
                               (concat [:file (:source_name r)
                                        :day (day-of (:rel r))
                                        :length (tc/hms (:duration r))
                                        :lines (:n r)
                                        :speakers (:speakers r)
                                        :rel (:rel r)
                                        :start_tc (:start_tc r)
                                        :language (:language r)]
                                       (when (seq facts) (mapcat identity (probe/fields (get facts (:rel r)))))
                                       (when person
                                         [:heard (ranges-length (:heard r))
                                          :seen (ranges-length (:seen r))
                                          :heard_at (ranges-text (:heard r))
                                          :seen_at (ranges-text (:seen r))]))))]
        [(merge head
                (array-map :count (count shown)
                           :total (count rows)
                           :hours (tc/round-to (/ (reduce + (map #(or (:duration %) 0.0) rows)) 3600.0) 2)
                           :files (mapv #(out/pick (row %) (cond person [:file :day :length :heard :seen]
                                                                 (empty? facts) [:file :day :length :lines]
                                                                 (or (:fps opts) (:slow-motion opts))
                                                                 [:file :day :length :lines :device :res :fps :slow_motion]
                                                                 :else [:file :day :length :lines :device :res :fps])
                                                   opts)
                                        shown)))
         (cond-> []
           (< (count shown) (count rows))
           (conj (str "Run the same with `--limit " (count rows) "` for all " (count rows) " files"))
           person (conj "Add `--fields file,day,heard,seen,heard_at,seen_at` for when"
                        (str "Run `blackbox search <words> --person " (pr-str (:name person)) "` for what they said"))
           photos-line (conj photos-line)
           (not person) (conj "Run `blackbox transcript <file>` to read one"
                              "Run `blackbox search <words> --day YYYY-MM-DD` to search one day"))]))))
