(ns black-box-cli.scripts
  "Expected Unicode scripts and writing direction by language code, for catching wrong-script speech recognition
  (e.g. Deepgram `multi` writing Armenian speech in Persian/Arabic script when a companion transcript hasn't replaced
  it yet). Read-only, pure, no external tables."
  (:require
   [clojure.string :as str]))

(defn normalize-lang
  "Lowercase base ISO language code (`hy-AM` → `hy`), or nil when blank or `?`."
  [lang]
  (when (string? lang)
    (let [s (-> lang str/trim str/lower-case (str/split #"[-_]") first)]
      (when (and (seq s) (not= "?" s) (re-matches #"[a-z]{2,3}" s))
        s))))

(def rtl-languages
  "Base language codes written right-to-left."
  #{"ar" "ckb" "dv" "fa" "he" "iw" "ps" "sd" "ug" "ur" "yi"})

(defn rtl?
  "Whether `lang` is a right-to-left language."
  [lang]
  (contains? rtl-languages (normalize-lang lang)))

;; Character class matchers for each major Unicode script. Every matcher matches letters/syllables of that script
;; (not punctuation, spaces or digits).
(def ^:private script-patterns
  {:latin      #"[A-Za-z\u00C0-\u024F\u1E00-\u1EFF]"
   :armenian   #"[\u0531-\u0556\u0561-\u0587\uFB13-\uFB17]"
   :arabic     #"[\u0620-\u064A\u066E-\u06D3\u06D5\u06EE-\u06EF\u06FA-\u06FC\u0750-\u077F\u08A0-\u08FF\uFB50-\uFDFF\uFE70-\uFEFF]"
   :hebrew     #"[\u05D0-\u05EA\u05F0-\u05F2\uFB1D-\uFB4F]"
   :greek      #"[\u0370-\u03FF\u1F00-\u1FFF]"
   :cyrillic   #"[\u0400-\u04FF\u0500-\u052F]"
   :georgian   #"[\u10A0-\u10FF\u1C90-\u1CBF\u2D00-\u2D2F]"
   :devanagari #"[\u0900-\u097F]"
   :bengali    #"[\u0980-\u09FF]"
   :gurmukhi   #"[\u0A00-\u0A7F]"
   :gujarati   #"[\u0A80-\u0AFF]"
   :tamil      #"[\u0B80-\u0BFF]"
   :telugu     #"[\u0C00-\u0C7F]"
   :kannada    #"[\u0C80-\u0CFF]"
   :malayalam  #"[\u0D00-\u0D7F]"
   :thai       #"[\u0E00-\u0E7F]"
   :lao        #"[\u0E80-\u0EFF]"
   :myanmar    #"[\u1000-\u109F]"
   :khmer      #"[\u1780-\u17FF]"
   :ethiopic   #"[\u1200-\u137F]"
   :hangul     #"[\uAC00-\uD7AF\u1100-\u11FF\u3130-\u318F]"
   :kana       #"[\u3040-\u30FF\u31F0-\u31FF]"
   :han        #"[\u3400-\u4DBF\u4E00-\u9FFF]"})

(def ^:private non-latin-scripts
  (disj (set (keys script-patterns)) :latin))

(def ^:private lang-scripts
  "Expected script(s) for each language code. Languages that legitimately use two scripts (e.g. Serbian, Japanese)
  list all of them."
  {"hy" #{:armenian}
   "ar" #{:arabic} "fa" #{:arabic} "ur" #{:arabic} "ps" #{:arabic} "sd" #{:arabic} "ckb" #{:arabic} "ug" #{:arabic}
   "he" #{:hebrew} "iw" #{:hebrew} "yi" #{:hebrew}
   "el" #{:greek}
   "ka" #{:georgian}
   "ru" #{:cyrillic} "uk" #{:cyrillic} "bg" #{:cyrillic} "be" #{:cyrillic} "mk" #{:cyrillic} "kk" #{:cyrillic}
   "ky" #{:cyrillic} "mn" #{:cyrillic} "tg" #{:cyrillic}
   "sr" #{:cyrillic :latin} "bs" #{:latin :cyrillic} "uz" #{:latin :cyrillic} "az" #{:latin :cyrillic :arabic}
   "hi" #{:devanagari} "mr" #{:devanagari} "ne" #{:devanagari} "sa" #{:devanagari}
   "bn" #{:bengali} "as" #{:bengali}
   "pa" #{:gurmukhi :arabic}
   "gu" #{:gujarati}
   "ta" #{:tamil}
   "te" #{:telugu}
   "kn" #{:kannada}
   "ml" #{:malayalam}
   "th" #{:thai}
   "lo" #{:lao}
   "my" #{:myanmar}
   "km" #{:khmer}
   "am" #{:ethiopic} "ti" #{:ethiopic}
   "ko" #{:hangul :han}
   "ja" #{:kana :han}
   "zh" #{:han} "yue" #{:han}
   "af" #{:latin} "ca" #{:latin} "cs" #{:latin} "cy" #{:latin} "da" #{:latin} "de" #{:latin} "en" #{:latin}
   "es" #{:latin} "et" #{:latin} "eu" #{:latin} "fi" #{:latin} "fr" #{:latin} "ga" #{:latin} "gl" #{:latin}
   "hr" #{:latin} "hu" #{:latin} "id" #{:latin} "is" #{:latin} "it" #{:latin} "lt" #{:latin} "lv" #{:latin}
   "ms" #{:latin} "mt" #{:latin} "nl" #{:latin} "nn" #{:latin} "no" #{:latin} "pl" #{:latin} "pt" #{:latin}
   "ro" #{:latin} "sk" #{:latin} "sl" #{:latin} "sq" #{:latin} "sv" #{:latin} "sw" #{:latin} "tl" #{:latin}
   "tr" #{:latin} "vi" #{:latin} "xh" #{:latin} "zu" #{:latin}})

(defn expected-scripts
  "Set of expected script keywords for `lang`, or nil when unknown."
  [lang]
  (get lang-scripts (normalize-lang lang)))

(defn detected-scripts
  "Set of script keywords with at least one character in `text`."
  [text]
  (if-not (and (string? text) (seq text))
    #{}
    (reduce-kv (fn [acc k pat]
                 (if (re-find pat text) (conj acc k) acc))
               #{}
               script-patterns)))

(defn mismatch?
  "True when `lang` has known expected script(s) and `text` has none of them while containing letters of a different
  non-Latin script (for instance Persian/Arabic script on a line tagged `hy`, or Cyrillic on a line tagged `it`).
  Never triggers on unknown languages, empty text, numbers, or Latin loanwords inside a non-Latin sentence."
  [lang text]
  (if-let [expected (expected-scripts lang)]
    (let [found (detected-scripts text)]
      (boolean (and (seq found)
                    (not-any? expected found)
                    (some #(and (contains? non-latin-scripts %) (not (contains? expected %))) found))))
    false))
