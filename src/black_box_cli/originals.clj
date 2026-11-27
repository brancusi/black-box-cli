(ns black-box-cli.originals
  "`blackbox original`: a copy of an original on this Mac, to open and edit safely. Read from the NAS through the path
  Black Box keeps the same on every Mac (/VideoSource/<rel>: the NAS's MMM, whatever the mode; AGENTS.md rule 1), with
  the sidecars beside it (a raw's .xmp), into a new folder of their own. The originals are only read: an app that
  writes beside its files (Lightroom's XMP) writes beside the copies."
  (:require
   [babashka.fs :as fs]
   [black-box-cli.cuts :as cuts]
   [black-box-cli.index :as index]
   [black-box-cli.look :as look]
   [black-box-cli.out :as out]
   [black-box-cli.stills :as stills]
   [black-box-cli.tools :as tools]
   [clojure.string :as str]))

(def default-root
  "Where the originals are on every Mac: Black Box's link to the NAS's MMM, never switched (rel starts with media/)."
  "/VideoSource")

(defn root
  "The originals' root: $BLACKBOX_ORIGINALS (tests), else /VideoSource."
  [env]
  (or (not-empty (get env "BLACKBOX_ORIGINALS")) default-root))

(defn- base-dir
  "Where the copies go unless --to says: a folder in this Mac's temporary folder ($TMPDIR)."
  [env]
  (str (fs/path (or (not-empty (get env "TMPDIR")) (System/getProperty "java.io.tmpdir")) "black-box-originals")))

(defn sidecars
  "The files beside `file` that belong to it: P0001.xmp and P0001.ARW.xmp (any case), sorted."
  [file]
  (let [dir (fs/parent file)
        name (str (fs/file-name file))
        stem (str/replace name #"\.[^.]*$" "")
        ok #{(str/lower-case (str stem ".xmp")) (str/lower-case (str name ".xmp"))}]
    (->> (fs/list-dir dir)
         (filter #(and (fs/regular-file? %) (ok (str/lower-case (str (fs/file-name %))))))
         (map str)
         sort
         vec)))

(defn- item
  "The original `what` names, as {:what :rel :name :kind :from}, or [nil problem]."
  [ctx path base what]
  (try
    (let [t (look/target ctx path {} what)
          from (str (fs/path base (:rel t)))]
      (if (fs/regular-file? from)
        [{:what what :rel (:rel t) :name (str (fs/file-name from)) :kind (or (:kind t) "video") :from from} nil]
        [nil (str what ": " (:rel t) " isn't at " from)]))
    (catch clojure.lang.ExceptionInfo e
      (if-let [err (out/error-of e)] [nil (str what ": " (:message err))] (throw e)))))

(defn- new-folder!
  "A new folder in `dir`, named by the time (and -2, -3 … for another in the same second): created, never reused."
  [dir]
  (let [stamp (cuts/stamp)]
    (some (fn [n]
            (let [f (fs/path dir (if (= 1 n) stamp (str stamp "-" n)))]
              (try (fs/create-dir f) f (catch java.nio.file.FileAlreadyExistsException _ nil))))
          (range 1 100))))

(defn- size-words [n]
  (let [mb (/ (double n) 1e6)]
    (if (>= mb 1000) (format "%.1f GB" (/ mb 1000)) (format "%.1f MB" mb))))

(defn original-cmd
  "`blackbox original <what…> [--open] [--app NAME] [--to DIR]`."
  [{:keys [env home opts args] :as ctx}]
  (let [path (index/require-index! ctx)
        base (root env)
        _ (when-not (fs/directory? base)
            (out/fail! "no-originals" (str "the originals aren't reachable at " base)
                       {:help ["Mount the NAS (Black Box links /VideoSource to it), then run it again"]}))
        to (some->> (:to opts) (stills/out-dir ctx))
        results (mapv #(item ctx path base %) (distinct (:what args)))
        problems (vec (keep second results))
        items (vec (keep first results))
        dupes (->> items (map :name) frequencies (keep (fn [[n c]] (when (> c 1) n))) sort)
        problems (cond-> problems
                   (seq dupes) (conj (str "two originals have the same name: " (str/join ", " dupes)
                                          " (copy them one at a time)")))]
    (when (seq problems)
      (out/fail! "invalid-originals" (str (count problems) " problem" (when (next problems) "s") "; nothing was copied")
                 {:problems problems :help ["Fix them and run it again" "Run `blackbox original --help` for the forms"]}))
    (let [dir (or to (base-dir env))
          _ (fs/create-dirs dir)
          folder (new-folder! dir)
          copied (mapv (fn [{:keys [from] :as it}]
                         (let [files (into [from] (sidecars from))
                               copies (mapv #(str (fs/copy % (fs/path folder (fs/file-name %)) {:copy-attributes true}))
                                            files)]
                           (assoc it :copy (first copies) :sidecars (mapv #(str (fs/file-name %)) (rest copies))
                                  :size (fs/size from))))
                       items)
          app (:app opts)]
      (when (:open opts)
        (tools/spawn! (concat ["/usr/bin/open"] (when app ["-a" app]) (map :copy copied))))
      [(array-map :folder (out/home-path folder home)
                  :originals (mapv #(array-map :what (:what %) :file (:name %) :kind (:kind %) :size (size-words (:size %))
                                               :sidecars (if (seq (:sidecars %)) (str/join ", " (:sidecars %)) "none")
                                               :copy (out/home-path (:copy %) home)
                                               :original (:from %))
                                   copied)
                  :opened (cond (not (:open opts)) "no (add --open)"
                                app (str "the copies, in " app)
                                :else "the copies, in each file's default app"))
       (cond-> ["Edit the copies freely: the originals were only read, and nothing is written beside them"]
         (not (:open opts)) (conj (str "Run `blackbox original " (str/join " " (map :what copied))
                                       " --open --app \"Adobe Lightroom\"` to open the copies in Lightroom"))
         (not to) (conj "The copies are in this Mac's temporary folder; pass --to <folder> to keep them somewhere"))])))
