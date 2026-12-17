package com.wilson.presspopkeyboard

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.min

/**
 * Built-in English dictionary (17,398 words, code 27 2nd commit — cleaned from 20,143, see WordChunks.kt; code 39 added swipes/swiped/swiping). It powers:
 * 1. Swipe typing - which word a glide path most likely spells.
 * 2. Autocorrect + suggestions - completions and near-miss corrections,
 *    ranked by context (the words before the cursor) when available.
 * 3. Real-word typo hints - a valid word that the context says is
 *    probably another word (form/from, their/there), suggest-only.
 * 4. Next-word prediction (code 20) - BIGRAMS below, plus pairs
 *    the user actually types, learned on-device in PersonalDictionary.
 * Everything runs on-device, with no network and no data leaving
 * the phone. Personal words are merged in front of this list, so
 * the user's own words win.
 */
object Dictionary {

    /** Active language: "en" (default), "tl" (Tagalog), "es" (Spanish),
     *  or "custom" for an imported/downloaded word-list pack.
     *  Set by PressPopIME when the user taps the language button, and by
     *  MainActivity when a pack is installed. All prediction, swipe,
     *  suggestion and autocorrect functions use activeWords, so
     *  switching language switches everything at once. */
    var languageCode: String = "en"

    /** Words for an imported/downloaded custom pack, if any. */
    var customWords: List<String> = emptyList()
    var customLanguageName: String = ""

    val activeWords: List<String>
        get() = when (languageCode) {
            "tl" -> TAGALOG_WORDS
            "es" -> SPANISH_WORDS
            "custom" -> customWords
            else -> WORDS
        }

    fun setLanguage(tagalog: Boolean) {
        languageCode = if (tagalog) "tl" else "en"
    }

    // NOTE: there is deliberately NO setLanguageCode() function here.
    // `var languageCode` already generates a JVM setter named
    // setLanguageCode(String), so adding one clashes at compile time
    // ("Platform declaration clash"). Callers assign directly:
    // Dictionary.languageCode = code
    fun isTagalog(): Boolean = languageCode == "tl"

    /** Common Spanish words, for the built-in Spanish pack. Same
     *  starter-list idea as Tagalog: personal words fill the gaps. */
    val SPANISH_WORDS = listOf(
        "el", "la", "los", "las", "un", "una", "unos", "unas", "de", "en",
        "y", "a", "que", "es", "no", "si", "con", "por", "para", "como",
        "yo", "tu", "el", "ella", "nosotros", "vosotros", "ustedes",
        "ellos", "ellas", "esto", "eso", "aquello", "aqui", "ahi", "alli",
        "donde", "cuando", "porque", "como", "que", "quien", "cual",
        "gracias", "hola", "adios", "buenos", "dias", "noches", "tardes",
        "bien", "mal", "bueno", "buena", "grande", "pequeno", "nuevo",
        "viejo", "feliz", "triste", "cansado", "hambre", "sed", "caliente",
        "frio", "casa", "agua", "comida", "arroz", "pan", "dia", "noche",
        "manana", "ayer", "hoy", "ahora", "luego", "siempre", "nunca",
        "mucho", "poco", "mas", "menos", "muy", "tambien", "tampoco",
        "comer", "beber", "dormir", "despertar", "ir", "venir", "volver",
        "trabajar", "estudiar", "jugar", "correr", "caminar", "hablar",
        "escuchar", "mirar", "leer", "escribir", "comprar", "vender",
        "pagar", "ayuda", "dinero", "tiempo", "semana", "mes", "ano",
        "nino", "nina", "hombre", "mujer", "madre", "padre", "hermano",
        "hermana", "amigo", "familia", "maestro", "estudiante", "amor",
        "vida", "corazon", "dios", "iglesia", "fe", "paz", "alegria"
    ).distinct()

    /** Common Tagalog words (Wilson speaks Filipino). Single words
     *  only, for prediction / swipe / autocorrect in Tagalog mode.
     *  This is a starter list, not a full Tagalog dictionary — the
     *  personal dictionary fills the gaps with the user's own words. */
    val TAGALOG_WORDS = listOf(
        "ako", "ikaw", "ka", "siya", "kami", "tayo", "kayo", "sila",
        "ito", "iyan", "iyon", "dito", "diyan", "doon", "saan", "kailan",
        "bakit", "paano", "ano", "sino", "hindi", "oo", "opo", "po",
        "salamat", "paki", "mahal", "kaibigan", "pamilya", "bahay",
        "tubig", "pagkain", "kanin", "ulam", "araw", "gabi", "umaga",
        "hapon", "bukas", "kahapon", "ngayon", "mamaya", "mabuti",
        "maganda", "malaki", "maliit", "masaya", "malungkot", "pagod",
        "gutom", "uhaw", "mainit", "malamig", "kumain", "uminom",
        "matulog", "gumising", "pumunta", "umuwi", "magtrabaho",
        "mag-aral", "maglaro", "tumakbo", "lumakad", "umupo", "tumayo",
        "magsalita", "makinig", "tumingin", "magbasa", "magsulat",
        "bumili", "magbenta", "magbayad", "tulong", "pera", "oras",
        "linggo", "buwan", "taon", "bata", "matanda", "lalaki", "babae",
        "nanay", "tatay", "kuya", "ate", "bunso", "asawa", "anak",
        "kapatid", "guro", "estudyante", "sundalo", "aralin", "paaralan",
        "trabaho", "laro", "musika", "pelikula", "telepono", "kotse",
        "daan", "lungsod", "probinsya", "dagat", "bundok", "ilog",
        "langit", "lupa", "puso", "isip", "buhay", "pag-ibig", "diyos",
        "simbahan", "dasal", "biyaya", "kapayapaan", "kaligayahan"
    ).distinct()

    val WORDS = (WordChunk0.LIST + WordChunk1.LIST + WordChunk2.LIST + WordChunk3.LIST + WordChunk4.LIST + WordChunk5.LIST + WordChunk6.LIST + WordChunk7.LIST + WordChunk8.LIST + WordChunk9.LIST + WordChunk10.LIST).distinct()


    /**
     * Next-word prediction, code 20 (Wilson: predictive text must
     * learn proper sentence building, not just complete the word
     * being typed). Common English word pairs, previous word ->
     * most likely next words, in order. This is grammar in
     * practice, not a language model: after "thank" comes "you",
     * after "how" comes "are", after "going" comes "to", and so
     * on. Learned pairs from the user's own typing (see
     * PersonalDictionary.notePair) are offered BEFORE these, so
     * the keyboard learns his sentences, not just these generic
     * ones. Honest limit: this is a bigram table, not a full
     * grammar engine — it knows the next word from the previous
     * word only, not from the whole sentence. A word with no
     * entry here simply gets no next-word suggestion.
     */
    /**
     * Contraction expansion, code 21 (Wilson: add words with
     * apostrophes like dont, im, and such, and dont put caps).
     * Typed without an apostrophe, these are real shorthand
     * forms, but they are also dictionary words in the 20k
     * list (dont, cant, im, etc.), so Space used to leave
     * them alone and they never became don't, can't, i'm.
     * This map is checked BEFORE the isWord check in
     * handleSpace / swipe / suggestion taps: a mapped word
     * is always replaced with its apostrophe form, always
     * lowercase, never capitalized — even at a sentence
     * start, per Wilson's "dont put caps". Ambiguous forms
     * are deliberately NOT here: lets (verb vs let's),
     * its (possessive vs it's), ill (sick vs I'll),
     * id (identification vs I'd) would be wrong too often.
     */
    val CONTRACTIONS: Map<String, String> = mapOf(
        "dont" to "don't",
        "cant" to "can't",
        "wont" to "won't",
        "isnt" to "isn't",
        "didnt" to "didn't",
        "doesnt" to "doesn't",
        "couldnt" to "couldn't",
        "shouldnt" to "shouldn't",
        "wouldnt" to "wouldn't",
        "havent" to "haven't",
        "hasnt" to "hasn't",
        "wasnt" to "wasn't",
        "werent" to "weren't",
        // Code 26, 2nd commit: "I" is always capitalized in
        // English, so these two are the exception to the
        // code 21 "contractions always lowercase" rule.
        // "im" -> "I'm", "ive" -> "I've", everywhere, not
        // just at a sentence start.
        "im" to "I'm",
        "ive" to "I've",
        "theyre" to "they're",
        "youre" to "you're",
        "weve" to "we've",
        "hes" to "he's",
        "shes" to "she's",
        "whats" to "what's",
        "thats" to "that's",
        "theres" to "there's",
        "heres" to "here's"
    )

    // Code 37 (Wilson, Oct 30, 2026): a swiped
    // "well" cannot be told apart from "we'll" by
    // shape alone — the apostrophe has no key on
    // the letters layout, so both traces are
    // w-e-l-l. This finds the apostrophe twin of
    // a plain word, if one is in the dictionary
    // ("well" -> "we'll", "hell" -> "he'll"),
    // so the keyboard can offer it as a one-tap
    // alternative after the swipe, instead of
    // guessing and getting it wrong half the time.
    fun apostropheTwin(word: String): String? {
        val w = word.lowercase()
        if (w.contains('\'')) return null
        return wordPool().firstOrNull {
            it.contains('\'') && it.replace("'", "") == w
        }
    }

    // Military rank casing, code 25 (Wilson: Army ranks
    // should be capitalized all letters, follow guidance
    // for different branches). Keys are lowercase typed
    // forms, values are the official abbreviation:
    // Army: ALL CAPS (AR 25-50) — PVT, SFC, 1SG, CPT, etc.
    // Marine Corps: mixed case — LCpl, GySgt, SgtMaj,
    // 1stSgt, MGySgt, 2ndLt, LtCol, BGen, MajGen, LtGen.
    // Air Force / Space Force: mixed case — Amn, A1C,
    // SrA, SSgt, TSgt, MSgt, SMSgt, CMSgt.
    // Navy / Coast Guard: ALL CAPS — ENS, LTJG, LCDR,
    // CPO, SCPO, MCPO, PO1, RADM, VADM, ADM.
    // Ambiguous forms default to Wilson's branch, Army
    // (SGT, MAJ, COL, GEN are Army all-caps here, even
    // though other branches write Sgt, Maj, Col, Gen),
    // and forms that are not an Army abbreviation at
    // all (capt, ssgt, msgt) are left to their own
    // branch's casing. Full rank titles (sergeant,
    // captain) are ordinary words, not abbreviations,
    // so they are NOT forced to all caps.
    val RANK_CASING: Map<String, String> = mapOf(
        // Army, all caps
        "pvt" to "PVT", "pv2" to "PV2", "pfc" to "PFC",
        "spc" to "SPC", "cpl" to "CPL", "sgt" to "SGT",
        "ssg" to "SSG", "sfc" to "SFC", "msg" to "MSG",
        "1sg" to "1SG", "sgm" to "SGM", "csm" to "CSM",
        "wo1" to "WO1", "cw2" to "CW2", "cw3" to "CW3",
        "cw4" to "CW4", "cw5" to "CW5",
        "2lt" to "2LT", "1lt" to "1LT", "cpt" to "CPT",
        "maj" to "MAJ", "ltc" to "LTC", "col" to "COL",
        "bg" to "BG", "mg" to "MG", "ltg" to "LTG",
        "gen" to "GEN",
        // Marine Corps, mixed case
        "lcpl" to "LCpl", "gysgt" to "GySgt",
        "sgtmaj" to "SgtMaj", "1stsgt" to "1stSgt",
        "mgysgt" to "MGySgt", "2ndlt" to "2ndLt",
        "1stlt" to "1stLt", "ltcol" to "LtCol",
        "bgen" to "BGen", "majgen" to "MajGen",
        "ltgen" to "LtGen",
        // Air Force / Space Force, mixed case
        "amn" to "Amn", "a1c" to "A1C", "sra" to "SrA",
        "ssgt" to "SSgt", "tsgt" to "TSgt",
        "msgt" to "MSgt", "smsgt" to "SMSgt",
        "cmsgt" to "CMSgt",
        // Navy / Coast Guard, all caps
        "ens" to "ENS", "ltjg" to "LTJG", "lcdr" to "LCDR",
        "cpo" to "CPO", "scpo" to "SCPO", "mcpo" to "MCPO",
        "po1" to "PO1", "po2" to "PO2", "po3" to "PO3",
        "radm" to "RADM", "vadm" to "VADM", "adm" to "ADM",
        "cwo2" to "CWO2", "cwo3" to "CWO3",
        "cwo4" to "CWO4", "cwo5" to "CWO5"
    )

    // Brand names, code 46 (Wilson, Nov 9, 2026): "add
    // all of the famous brand names to the dictionary
    // so I don't have to add it manually." Keys are the
    // lowercase typed form, values are the brand's own
    // spelling (iPhone, eBay, McDonald's, Coca-Cola).
    // A brand with a hyphen or apostrophe gets both keys
    // ("cocacola" and "coca-cola") — the plain key is the
    // one typing reaches, the punctuated key is what the
    // strip offers once enough letters are typed.
    // Two-word brands (Burger King, Best Buy, Home Depot)
    // are NOT here: each word is already ordinary English,
    // and a value with a space in it cannot be committed
    // as one word. Brands that are also ordinary words
    // (apple, target, ford, delta) ARE listed — they are
    // recognised and offered as suggestions — but see
    // brandCasing below: they are never re-cased on their
    // own, or the fruit would become the company.
    val BRAND_CASING: Map<String, String> = mapOf(
        // Tech and internet
        "apple" to "Apple", "samsung" to "Samsung",
        "google" to "Google", "microsoft" to "Microsoft",
        "amazon" to "Amazon", "iphone" to "iPhone",
        "ipad" to "iPad", "ipod" to "iPod",
        "imac" to "iMac", "macbook" to "MacBook",
        "ios" to "iOS", "macos" to "macOS",
        "ipados" to "iPadOS", "android" to "Android",
        "windows" to "Windows", "sony" to "Sony",
        "lg" to "LG", "huawei" to "Huawei",
        "xiaomi" to "Xiaomi", "oppo" to "OPPO",
        "vivo" to "Vivo", "oneplus" to "OnePlus",
        "nokia" to "Nokia", "motorola" to "Motorola",
        "dell" to "Dell", "hp" to "HP",
        "lenovo" to "Lenovo", "asus" to "ASUS",
        "acer" to "Acer", "msi" to "MSI",
        "intel" to "Intel", "amd" to "AMD",
        "nvidia" to "NVIDIA", "meta" to "Meta",
        "facebook" to "Facebook", "instagram" to "Instagram",
        "whatsapp" to "WhatsApp", "youtube" to "YouTube",
        "netflix" to "Netflix", "spotify" to "Spotify",
        "tesla" to "Tesla", "spacex" to "SpaceX",
        "openai" to "OpenAI", "chatgpt" to "ChatGPT",
        "grok" to "Grok", "twitter" to "Twitter",
        "tiktok" to "TikTok", "snapchat" to "Snapchat",
        "pinterest" to "Pinterest", "linkedin" to "LinkedIn",
        "reddit" to "Reddit", "twitch" to "Twitch",
        "discord" to "Discord", "zoom" to "Zoom",
        "slack" to "Slack", "dropbox" to "Dropbox",
        "adobe" to "Adobe", "photoshop" to "Photoshop",
        "canon" to "Canon", "nikon" to "Nikon",
        "gopro" to "GoPro", "fitbit" to "Fitbit",
        "garmin" to "Garmin", "roku" to "Roku",
        "hulu" to "Hulu", "disney" to "Disney",
        "pixar" to "Pixar", "marvel" to "Marvel",
        "nintendo" to "Nintendo", "playstation" to "PlayStation",
        "xbox" to "Xbox", "sega" to "Sega",
        "atari" to "Atari", "steam" to "Steam",
        "roblox" to "Roblox", "minecraft" to "Minecraft",
        "fortnite" to "Fortnite", "ebay" to "eBay",
        "etsy" to "Etsy", "paypal" to "PayPal",
        "venmo" to "Venmo", "zelle" to "Zelle",
        "visa" to "Visa", "mastercard" to "Mastercard",
        "airbnb" to "Airbnb", "uber" to "Uber",
        "lyft" to "Lyft", "doordash" to "DoorDash",
        "grubhub" to "Grubhub", "yelp" to "Yelp",
        "expedia" to "Expedia", "kayak" to "Kayak",
        "priceline" to "Priceline", "orbitz" to "Orbitz",
        "travelocity" to "Travelocity",
        "hilton" to "Hilton", "marriott" to "Marriott",
        "hyatt" to "Hyatt", "wyndham" to "Wyndham",
        "ihg" to "IHG", "verizon" to "Verizon",
        "att" to "AT&T", "tmobile" to "T-Mobile",
        "t-mobile" to "T-Mobile", "sprint" to "Sprint",
        "comcast" to "Comcast", "xfinity" to "Xfinity",
        "cox" to "Cox", "spectrum" to "Spectrum",
        "directv" to "DIRECTV", "hbo" to "HBO",
        "showtime" to "Showtime", "cinemax" to "Cinemax",
        "paramount" to "Paramount", "peacock" to "Peacock",
        // Cars
        "toyota" to "Toyota", "honda" to "Honda",
        "ford" to "Ford", "chevrolet" to "Chevrolet",
        "chevy" to "Chevy", "bmw" to "BMW",
        "mercedes" to "Mercedes", "audi" to "Audi",
        "volkswagen" to "Volkswagen",
        "hyundai" to "Hyundai", "kia" to "Kia",
        "nissan" to "Nissan", "subaru" to "Subaru",
        "mazda" to "Mazda", "lexus" to "Lexus",
        "jeep" to "Jeep", "dodge" to "Dodge",
        "ram" to "Ram", "gmc" to "GMC",
        "porsche" to "Porsche", "ferrari" to "Ferrari",
        "lamborghini" to "Lamborghini",
        "bentley" to "Bentley", "maserati" to "Maserati",
        "volvo" to "Volvo", "rivian" to "Rivian",
        "lucid" to "Lucid", "jaguar" to "Jaguar",
        "mini" to "Mini", "fiat" to "Fiat",
        "peugeot" to "Peugeot", "renault" to "Renault",
        "mitsubishi" to "Mitsubishi", "suzuki" to "Suzuki",
        "infiniti" to "Infiniti", "acura" to "Acura",
        "genesis" to "Genesis", "cadillac" to "Cadillac",
        "lincoln" to "Lincoln", "buick" to "Buick",
        "chrysler" to "Chrysler",
        "rollsroyce" to "Rolls-Royce",
        "rolls-royce" to "Rolls-Royce",
        // Food and drink
        "cocacola" to "Coca-Cola",
        "coca-cola" to "Coca-Cola", "pepsi" to "Pepsi",
        "mcdonalds" to "McDonald's",
        "mcdonald's" to "McDonald's",
        "starbucks" to "Starbucks",
        "wendys" to "Wendy's", "wendy's" to "Wendy's",
        "kfc" to "KFC", "dominos" to "Domino's",
        "domino's" to "Domino's", "subway" to "Subway",
        "nestle" to "Nestle", "kelloggs" to "Kellogg's",
        "kellogg's" to "Kellogg's", "heinz" to "Heinz",
        "budweiser" to "Budweiser", "corona" to "Corona",
        "heineken" to "Heineken", "fanta" to "Fanta",
        "sprite" to "Sprite", "oreo" to "Oreo",
        "doritos" to "Doritos", "cheetos" to "Cheetos",
        "lays" to "Lay's", "lay's" to "Lay's",
        "pringles" to "Pringles",
        "snickers" to "Snickers", "twix" to "Twix",
        "kitkat" to "KitKat", "hershey" to "Hershey",
        "dunkin" to "Dunkin",
        "chickfila" to "Chick-fil-A",
        "chick-fil-a" to "Chick-fil-A",
        "popeyes" to "Popeyes", "arbys" to "Arby's",
        "arby's" to "Arby's", "sonic" to "Sonic",
        "chipotle" to "Chipotle", "panera" to "Panera",
        "applebees" to "Applebee's",
        "applebee's" to "Applebee's",
        "chilis" to "Chili's", "chili's" to "Chili's",
        "gatorade" to "Gatorade", "powerade" to "Powerade",
        "monster" to "Monster",
        // Retail and apparel
        "walmart" to "Walmart", "costco" to "Costco",
        "target" to "Target", "lowes" to "Lowe's",
        "lowe's" to "Lowe's", "ikea" to "IKEA",
        "nike" to "Nike", "adidas" to "Adidas",
        "puma" to "Puma", "reebok" to "Reebok",
        "levis" to "Levi's", "levi's" to "Levi's",
        "gucci" to "Gucci", "prada" to "Prada",
        "chanel" to "Chanel", "versace" to "Versace",
        "rayban" to "Ray-Ban", "ray-ban" to "Ray-Ban",
        "oakley" to "Oakley", "sephora" to "Sephora",
        "ulta" to "Ulta", "macys" to "Macy's",
        "macy's" to "Macy's", "kohls" to "Kohl's",
        "kohl's" to "Kohl's", "jcpenney" to "JCPenney",
        "nordstrom" to "Nordstrom", "saks" to "Saks",
        "walgreens" to "Walgreens", "cvs" to "CVS",
        "gap" to "Gap", "abercrombie" to "Abercrombie",
        "hollister" to "Hollister",
        "aeropostale" to "Aeropostale", "zara" to "Zara",
        "uniqlo" to "Uniqlo", "vans" to "Vans",
        "converse" to "Converse",
        "skechers" to "Skechers",
        "timberland" to "Timberland",
        "patagonia" to "Patagonia",
        "columbia" to "Columbia",
        // Household
        "tide" to "Tide", "dove" to "Dove",
        "colgate" to "Colgate", "crest" to "Crest",
        "oralb" to "Oral-B", "oral-b" to "Oral-B",
        "gillette" to "Gillette", "olay" to "Olay",
        "neutrogena" to "Neutrogena",
        "loreal" to "L'Oreal", "maybelline" to "Maybelline",
        "revlon" to "Revlon", "covergirl" to "CoverGirl",
        "duracell" to "Duracell",
        "energizer" to "Energizer", "kleenex" to "Kleenex",
        "scott" to "Scott", "charmin" to "Charmin",
        "bounty" to "Bounty", "dawn" to "Dawn",
        "ajax" to "Ajax", "clorox" to "Clorox",
        "lysol" to "Lysol", "febreze" to "Febreze",
        "swiffer" to "Swiffer", "pledge" to "Pledge",
        "windex" to "Windex", "gain" to "Gain",
        "cheer" to "Cheer", "downy" to "Downy",
        "bounce" to "Bounce", "snuggle" to "Snuggle",
        // Airlines
        "delta" to "Delta", "united" to "United",
        "southwest" to "Southwest", "jetblue" to "JetBlue",
        "spirit" to "Spirit", "frontier" to "Frontier",
        "alaska" to "Alaska", "hawaiian" to "Hawaiian",
        "lufthansa" to "Lufthansa",
        "emirates" to "Emirates", "qatar" to "Qatar",
        "klm" to "KLM", "virgin" to "Virgin",
        // Media, sports, toys
        "nfl" to "NFL", "nba" to "NBA", "mlb" to "MLB",
        "nhl" to "NHL", "fifa" to "FIFA", "uefa" to "UEFA",
        "espn" to "ESPN", "fox" to "Fox", "cnn" to "CNN",
        "bbc" to "BBC", "nbc" to "NBC", "abc" to "ABC",
        "cbs" to "CBS", "pbs" to "PBS", "mtv" to "MTV",
        "vh1" to "VH1", "nickelodeon" to "Nickelodeon",
        "lego" to "Lego", "mattel" to "Mattel",
        "hasbro" to "Hasbro",
        "fisherprice" to "Fisher-Price",
        "fisher-price" to "Fisher-Price",
        "barbie" to "Barbie", "nerf" to "Nerf",
        "playdoh" to "Play-Doh", "play-doh" to "Play-Doh"
    )

    /** Every word the keyboard knows: the language
     * wordlist plus the brand names. Used wherever a
     * candidate is looked up — suggestions, corrections,
     * swipe matches — so a brand is never "corrected"
     * away and can be swiped like any other word.
     * Cached per active list: `base + keys` builds a
     * NEW list on every call, so the cached copy is
     * what ensureIndex checks with === — without it
     * the index would rebuild on every keystroke. */
    private var pooledFor: List<String>? = null
    private var pooledWords: List<String> = emptyList()
    fun wordPool(): List<String> {
        val base = activeWords
        if (pooledFor === base) return pooledWords
        pooledWords = base + BRAND_CASING.keys
        pooledFor = base
        return pooledWords
    }

    /** The brand spelling for a typed word, or null.
     * Only for brands that are NOT also ordinary words:
     * "iphone" becomes "iPhone" on its own, but "apple"
     * stays "apple" unless the user taps the "Apple"
     * suggestion — the fruit, the verb, the river
     * crossing, and the company share one spelling, and
     * the keyboard must not pick the company for him. */
    fun brandCasing(word: String): String? {
        val w = word.lowercase()
        val cased = BRAND_CASING[w] ?: return null
        return if (activeWords.contains(w)) null else cased
    }

    /** Special casing for a typed word: a rank
     * abbreviation, a brand name, or null when the word
     * has neither. The one place Space, Enter, swipe,
     * and suggestion taps ask "does this word have an
     * official spelling?" instead of each asking the
     * rank map and forgetting the brands. */
    fun specialCasing(word: String): String? =
        RANK_CASING[word.lowercase()] ?: brandCasing(word)

    val BIGRAMS: Map<String, List<String>> = mapOf(
        "i" to listOf("am", "have", "think"),
        "you" to listOf("are", "have", "can"),
        "he" to listOf("is", "was", "has"),
        "she" to listOf("is", "was", "has"),
        "we" to listOf("are", "have", "will"),
        "they" to listOf("are", "have", "will"),
        "it" to listOf("is", "was", "will"),
        "thank" to listOf("you", "god", "so"),
        "thanks" to listOf("for", "so", "a"),
        "how" to listOf("are", "do", "is"),
        "what" to listOf("is", "are", "do"),
        "when" to listOf("you", "i", "it"),
        "where" to listOf("is", "are", "you"),
        "why" to listOf("is", "are", "did"),
        "who" to listOf("is", "are", "was"),
        "good" to listOf("morning", "afternoon", "night"),
        "happy" to listOf("birthday", "new", "to"),
        "going" to listOf("to", "home", "back"),
        "want" to listOf("to", "a", "you"),
        "need" to listOf("to", "a", "help"),
        "can" to listOf("you", "i", "be"),
        "will" to listOf("be", "have", "go"),
        "would" to listOf("like", "be", "love"),
        "should" to listOf("be", "you", "we"),
        "let" to listOf("me", "us", "go"),
        "do" to listOf("you", "i", "not"),
        "did" to listOf("you", "he", "she"),
        "is" to listOf("a", "the", "not"),
        "are" to listOf("you", "we", "they"),
        "was" to listOf("a", "the", "not"),
        "were" to listOf("you", "we", "they"),
        "have" to listOf("a", "been", "to"),
        "has" to listOf("been", "a", "the"),
        "had" to listOf("a", "been", "the"),
        "this" to listOf("is", "morning", "one"),
        "that" to listOf("is", "was", "the"),
        "there" to listOf("is", "are", "was"),
        "here" to listOf("is", "are", "you"),
        "my" to listOf("name", "wife", "family"),
        "your" to listOf("name", "family", "time"),
        "his" to listOf("name", "family", "car"),
        "her" to listOf("name", "family", "car"),
        "their" to listOf("name", "family", "car"),
        "our" to listOf("family", "house", "time"),
        "very" to listOf("good", "much", "happy"),
        "really" to listOf("good", "want", "like"),
        "not" to listOf("only", "sure", "going"),
        "just" to listOf("want", "got", "a"),
        "get" to listOf("up", "back", "the"),
        "go" to listOf("to", "home", "back"),
        "come" to listOf("back", "home", "on"),
        "look" to listOf("at", "for", "like"),
        "take" to listOf("a", "care", "the"),
        "make" to listOf("sure", "a", "it"),
        "see" to listOf("you", "the", "a"),
        "know" to listOf("how", "what", "if"),
        "think" to listOf("about", "it", "so"),
        "feel" to listOf("like", "good", "better"),
        "love" to listOf("you", "it", "this"),
        "like" to listOf("to", "a", "this"),
        "one" to listOf("of", "more", "day"),
        "two" to listOf("of", "more", "days"),
        "first" to listOf("time", "of", "one"),
        "last" to listOf("night", "week", "year"),
        "next" to listOf("week", "time", "day"),
        "new" to listOf("year", "day", "one"),
        "today" to listOf("is", "i", "we"),
        "tomorrow" to listOf("morning", "i", "will"),
        "yesterday" to listOf("was", "morning", "i"),
        "morning" to listOf("good", "i", "at"),
        "night" to listOf("good", "last", "at"),
        "home" to listOf("from", "to", "at"),
        "work" to listOf("from", "at", "on"),
        "school" to listOf("at", "today", "after"),
        "church" to listOf("at", "today", "tomorrow"),
        "family" to listOf("is", "time", "today"),
        "time" to listOf("to", "for", "is"),
        "day" to listOf("is", "at", "today"),
        "people" to listOf("are", "who", "like"),
        "way" to listOf("to", "of", "back"),
        "back" to listOf("home", "to", "at"),
        "out" to listOf("of", "to", "the"),
        "up" to listOf("to", "the", "a"),
        "down" to listOf("to", "the", "a"),
        "over" to listOf("the", "to", "a"),
        "because" to listOf("i", "you", "it"),
        "if" to listOf("you", "i", "we"),
        "while" to listOf("i", "you", "we"),
        "after" to listOf("the", "a", "lunch"),
        "before" to listOf("the", "a", "bed"),
        "during" to listOf("the", "my", "this"),
        "through" to listOf("the", "a", "time"),
        "without" to listOf("a", "the", "my"),
        "with" to listOf("a", "the", "my"),
        "for" to listOf("the", "a", "my"),
        "from" to listOf("the", "a", "my"),
        "by" to listOf("the", "a", "now"),
        "at" to listOf("the", "home", "work"),
        "in" to listOf("the", "a", "my"),
        "on" to listOf("the", "a", "my"),
        "to" to listOf("be", "go", "the"),
        "of" to listOf("the", "course", "my"),
        "and" to listOf("then", "the", "i"),
        "but" to listOf("i", "it", "the"),
        "so" to listOf("i", "you", "much"),
        "please" to listOf("let", "call", "send"),
        "sorry" to listOf("about", "for", "that"),
        "a" to listOf("lot", "few", "good"),
        "an" to listOf("hour", "idea", "old"),
        "no" to listOf("problem", "worries", "idea"),
        "yes" to listOf("please", "sir", "maam"),
        "the" to listOf("first", "best", "only"),
        "am" to listOf("going", "not", "so"),
        // Plural / singular agreement, code 21 (Wilson: add
        // plural context to sentences). After a plural word,
        // the next word must agree in number: these/those/
        // they/we/you take are/have/were, not is/has/was;
        // after two/many/few/several, the next word is a
        // plural noun (days, years, things, people). After a
        // singular word (this/that/he/she/it, a/an/one/each/
        // every), the next word is singular: is/was/has, or
        // a singular noun. Learned pairs still win over
        // these generic entries, so his own sentences teach
        // the keyboard his plurals first.
        "these" to listOf("are", "were", "days"),
        "those" to listOf("are", "were", "days"),
        "two" to listOf("days", "years", "things"),
        "three" to listOf("days", "years", "things"),
        "many" to listOf("people", "things", "days"),
        "few" to listOf("days", "things", "people"),
        "several" to listOf("days", "years", "things"),
        "all" to listOf("the", "people", "things"),
        "some" to listOf("people", "things", "days"),
        "both" to listOf("of", "are", "the"),
        "other" to listOf("people", "things", "days"),
        "each" to listOf("day", "time", "one"),
        "every" to listOf("day", "time", "morning"),
        "another" to listOf("day", "time", "one"),
        "does" to listOf("it", "he", "she"),
        "goes" to listOf("to", "home", "back"),
        "wants" to listOf("to", "a", "me"),
        "needs" to listOf("to", "a", "help"),
        "likes" to listOf("to", "a", "this"),
        "kids" to listOf("are", "have", "love"),
        "friends" to listOf("are", "have", "and"),
        "days" to listOf("ago", "later", "are"),
        "years" to listOf("ago", "later", "old"),
        "things" to listOf("are", "like", "to"),
        "people" to listOf("are", "who", "say")
    )

    // ---------- Word index (typing-quality patch) ----------
    // Built once per pooled word list (active words +
    // brand names), rebuilt only when the language or
    // custom pack changes. Replaces linear scans of
    // the 17k-word list on every keystroke / Space / swipe.
    private var indexedFor: List<String>? = null
    private var wordSet: HashSet<String> = HashSet()
    private var wordRank: HashMap<String, Int> = HashMap() // lowercase word -> rank (0 = most common)
    private var sortedWords: List<String> = emptyList()    // lowercase, alphabetical
    private var wordsOrig: List<String> = emptyList()       // swipe candidates, original casing
    private var wordsLower: List<String> = emptyList()      // same order, lowercase
    private var swipeRankArr: IntArray = IntArray(0)         // same order, rank for swipe scoring

    @Synchronized
    private fun ensureIndex() {
        val list = wordPool() // active words + brand names
        if (indexedFor === list) return
        val set = HashSet<String>(list.size * 2)
        val rank = HashMap<String, Int>(list.size * 2)
        val orig = ArrayList<String>(list.size)
        val lower = ArrayList<String>(list.size)
        for (i in list.indices) {
            val lw = list[i].lowercase()
            if (!rank.containsKey(lw)) {
                rank[lw] = i
                orig.add(list[i])
                lower.add(lw)
            }
            set.add(lw)
        }
        wordSet = set
        wordRank = rank
        sortedWords = set.sorted()
        wordsOrig = orig
        wordsLower = lower
        swipeRankArr = swipeRanksFor(lower)
        indexedFor = list
    }

    // Dec 2026 (Wilson swiped "swipe" and got "store"): the English list
    // is the 20k web-frequency list followed by hand-added everyday words
    // (android, can't, don't, i'm, swipe, they're, ...) and military
    // ranks. The hand-added words sit at ranks 17,000+ only because they
    // were appended, so swipe scoring treated "swipe" and "don't" as
    // rarer than almost anything. For swipe they count as ordinary
    // mid-frequency words instead; rank abbreviations keep their tail
    // rank so "ssg" or "maj" never steal a swipe.
    private const val HAND_ADDED_RANK = 1500
    private fun swipeRanksFor(lower: List<String>): IntArray {
        val ranks = IntArray(lower.size) { it }
        var from = -1
        for (i in 1 until lower.size) {
            if (lower[i] == "android" && lower[i - 1] == "amaze") { from = i; break }
        }
        if (from < 0) return ranks
        for (i in from until lower.size) {
            if (lower[i] !in RANK_CASING && lower[i] !in BRAND_CASING) ranks[i] = minOf(ranks[i], HAND_ADDED_RANK)
        }
        return ranks
    }

    /** Ranks for swipe scoring, same order as [swipeCandidates]. */
    fun swipeRanks(): IntArray {
        ensureIndex()
        return swipeRankArr
    }

    /** Frequency rank of a LOWERCASE word (0 = most common), or null. */
    fun rankOf(lowerWord: String): Int? {
        ensureIndex()
        return wordRank[lowerWord]
    }

    /** Swipe candidates: (original-case words, lowercase words), same order
     *  as the active list, de-duplicated by lowercase. Built once per language. */
    fun swipeCandidates(): Pair<List<String>, List<String>> {
        ensureIndex()
        return wordsOrig to wordsLower
    }

    // ---------- Keyboard-aware edit cost ----------
    private val QWERTY_ROWS = arrayOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
    private val QWERTY_ROW_OFFSET = floatArrayOf(0f, 0.25f, 0.75f)
    private val KEY_POS: Map<Char, Pair<Float, Float>> = buildMap {
        for ((r, row) in QWERTY_ROWS.withIndex()) {
            for ((c, ch) in row.withIndex()) {
                put(ch, (c + QWERTY_ROW_OFFSET[r]) to r.toFloat())
            }
        }
    }

    /** 0 for the same key, 0.6 for physically adjacent keys, 1.0 otherwise. */
    private fun subCost(a: Char, b: Char): Float {
        if (a == b) return 0f
        val pa = KEY_POS[a] ?: return 1f
        val pb = KEY_POS[b] ?: return 1f
        val dx = pa.first - pb.first
        val dy = pa.second - pb.second
        return if (dx * dx + dy * dy <= 2.0f) 0.6f else 1f
    }

    /**
     * Keyboard-aware Damerau/OSA distance with early exit: returns
     * Float.MAX_VALUE once two consecutive rows have every cell above [limit].
     * Three rolling rows (caller-provided scratch, each at least
     * b.length + 1 long) instead of a full table per candidate.
     */
    // Correction tuning, measured on TypingQualityTest's typo list
    // (Dec 14, 2026): a missed or extra doubled letter costs 0.4
    // instead of 1, which took the list from 89% to 95%.
    private const val DOUBLED_LETTER_COST = 0.4f
    private const val FREQUENCY_WEIGHT = 0.5f
    // Space applies a fix by itself only when it is at most one slip
    // (or two neighbouring-key slips, "tgjs" -> "this") away, is a
    // common word (top 6,000), and beats the next candidate by 0.2,
    // or by 0.1 when that candidate is a far rarer word.
    private const val CONFIDENT_MAX_DISTANCE = 1.2f
    private const val CONFIDENT_MAX_RANK = 6000
    private const val CONFIDENT_MARGIN = 0.2f
    private const val CONFIDENT_RARE_MARGIN = 0.1f
    // Everyday words the list lacks. They are never replaced, only
    // ever offered a suggestion.
    private val NEVER_AUTOCORRECT = setOf(
        "wifi", "irl", "thx", "vlog", "pwned", "lol", "lmao", "omg", "btw", "idk",
        "tbh", "imo", "imho", "fyi", "asap", "brb", "ttyl", "lmk", "nvm", "ikr",
        "smh", "rn", "tmrw", "tmr", "bday", "convo", "hmm", "hmmm", "woah", "whoa", "async",
        "npm", "plz", "pls", "gonna", "wanna", "gotta", "kinda", "sorta", "dunno",
        "lemme", "gimme", "yall", "ya", "yep", "nope", "nah", "yay", "ugh", "uhh",
        "haha", "hahaha", "lolol", "xd", "jk", "np", "ty", "tysm", "ok", "okk", "kk",
        "wyd", "hbu", "wbu", "bff", "tmi", "ily", "ngl", "istg", "ofc", "obv", "afaik", "fwiw"
    )

    private fun weightedDistance(
        a: String, b: String, limit: Float,
        s0: FloatArray, s1: FloatArray, s2: FloatArray,
        doubledLetterCost: Float = 1f
    ): Float {
        val n = a.length
        val m = b.length
        var prev2 = s0
        var prev = s1
        var cur = s2
        for (j in 0..m) prev[j] = j.toFloat()
        var prevMin = 0f // smallest value in the previous row (row 0 holds 0)
        for (i in 1..n) {
            cur[0] = i.toFloat()
            var rowMin = cur[0]
            for (j in 1..m) {
                // A doubled letter typed once ("realy" for "really") or
                // a single letter typed twice ("untill" for "until") is
                // the most common slip there is, so it costs less than
                // an ordinary missing or extra letter.
                val extra = if (i > 1 && a[i - 1] == a[i - 2]) doubledLetterCost else 1f
                val missing = if (j > 1 && b[j - 1] == b[j - 2]) doubledLetterCost else 1f
                var v = minOf(
                    prev[j] + extra,
                    cur[j - 1] + missing,
                    prev[j - 1] + subCost(a[i - 1], b[j - 1])
                )
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    v = minOf(v, prev2[j - 2] + 0.6f)
                }
                cur[j] = v
                if (v < rowMin) rowMin = v
            }
            // A transposition reads two rows back, so a row can look
            // too expensive while the row before it is still in range:
            // only give up when BOTH exceed the limit.
            if (rowMin > limit && prevMin > limit) return Float.MAX_VALUE
            prevMin = rowMin
            val t = prev2; prev2 = prev; prev = cur; cur = t
        }
        return prev[m]
    }

    fun isWord(word: String): Boolean {
        ensureIndex()
        return word.lowercase() in wordSet
    }

    /**
     * Words starting with [prefix]: personal first, then words the
     * CONTEXT predicts (the [boost] list, e.g. next-word predictions for
     * the words before the cursor — so "going to the be" offers "beach"
     * first), then apostrophe forms, then everything else by frequency.
     * A boost word must be a real dictionary word (or personal word).
     */
    fun completions(
        prefix: String,
        extra: Collection<String> = emptyList(),
        boost: Collection<String> = emptyList()
    ): List<String> {
        if (prefix.length < 2) return emptyList()
        ensureIndex()
        val p = prefix.lowercase()
        // Code 37: personal words keep their casing
        // ("Angel"), so compare lowercased, but
        // return the stored form, not a lowered copy.
        val personalLower = HashSet<String>()
        val personal = ArrayList<String>()
        for (e in extra) {
            val l = e.lowercase()
            personalLower.add(l)
            if (l.startsWith(p)) personal.add(e)
        }
        // Context-predicted words that continue the typed prefix, in
        // the order the predictor ranked them.
        val boosted = ArrayList<String>()
        for (b in boost) {
            val bl = b.lowercase()
            if (bl.startsWith(p) && bl !in personalLower && bl in wordSet && bl !in boosted) boosted.add(bl)
        }
        // Binary search: first index whose word is >= p.
        var lo = 0
        var hi = sortedWords.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (sortedWords[mid] < p) lo = mid + 1 else hi = mid
        }
        val hits = ArrayList<String>()
        var i = lo
        while (i < sortedWords.size && sortedWords[i].startsWith(p)) {
            val w = sortedWords[i]
            if (w !in personalLower && w !in boosted) hits.add(w)
            i++
        }
        hits.sortBy { wordRank[it] ?: Int.MAX_VALUE }
        val (apostrophe, common) = hits.partition { it.contains('\'') }
        // Code 25/46: rank and brand suggestions show
        // in their official casing in the strip (SFC,
        // GySgt, iPhone), not in dictionary lowercase.
        // A brand that is also an ordinary word (apple)
        // is offered as "Apple" here — a tap choice —
        // but Space never forces it (see brandCasing).
        // The casing map runs before the final distinct,
        // so a brand with two keys (cocacola, coca-cola)
        // shows once, not twice.
        return (personal + boosted + apostrophe + common)
            .map { RANK_CASING[it.lowercase()] ?: BRAND_CASING[it.lowercase()] ?: it }
            .distinct().take(5)
    }

    /**
     * Grammar context, code 21 (Wilson: "please add grammar
     * context"). Two-word context -> next word, for common
     * phrases where the previous word alone is not enough:
     * "thank you" -> for, "how are" -> you, "going to" ->
     * the, "there is" -> a, and so on. Offered after
     * learned pairs and before the one-word BIGRAMS table,
     * so a specific phrase wins over a generic next word.
     * Honest limit, as with bigrams: this is a phrase
     * table, not a full grammar engine — it knows the
     * next word from the last two words, not from the
     * whole sentence, and it has no part-of-speech
     * tagging beyond the pairs listed here.
     */
    /** Code 48: offered in the strip at the start of a field or
     *  sentence (English only), where no previous word exists. */
    val SENTENCE_STARTERS: List<String> = listOf("I", "The", "Thanks", "Hey", "Can", "What")

    val TRIGRAMS: Map<String, List<String>> = mapOf(
        "thank you" to listOf("for", "so", "much"),
        "how are" to listOf("you", "things", "we"),
        "i have" to listOf("to", "been", "a"),
        "i am" to listOf("going", "not", "so"),
        "going to" to listOf("the", "be", "get"),
        "want to" to listOf("go", "be", "get"),
        "need to" to listOf("go", "be", "get"),
        "have to" to listOf("go", "be", "get"),
        "let me" to listOf("know", "see", "help"),
        "look at" to listOf("the", "this", "that"),
        "in the" to listOf("morning", "evening", "middle"),
        "on the" to listOf("other", "same", "top"),
        "at the" to listOf("moment", "time", "top"),
        "for the" to listOf("first", "last", "next"),
        "to the" to listOf("store", "house", "top"),
        "with the" to listOf("help", "time", "kids"),
        "from the" to listOf("store", "house", "top"),
        "one of" to listOf("the", "my", "those"),
        "a lot" to listOf("of", "more", "better"),
        "by the" to listOf("way", "time", "end"),
        "out of" to listOf("the", "my", "time"),
        "up to" to listOf("you", "me", "the"),
        "back to" to listOf("the", "work", "school"),
        "next to" to listOf("the", "me", "my"),
        "in front" to listOf("of", "the", "me"),
        "as soon" to listOf("as", "possible", "i"),
        "i will" to listOf("be", "go", "get"),
        "you will" to listOf("be", "see", "get"),
        "we will" to listOf("be", "go", "see"),
        "they will" to listOf("be", "go", "have"),
        "he will" to listOf("be", "go", "have"),
        "she will" to listOf("be", "go", "have"),
        "it will" to listOf("be", "take", "rain"),
        "i was" to listOf("going", "not", "born"),
        "you were" to listOf("going", "not", "right"),
        "we were" to listOf("going", "not", "talking"),
        "they were" to listOf("going", "not", "talking"),
        "this is" to listOf("a", "the", "my"),
        "that is" to listOf("a", "the", "not"),
        "there is" to listOf("a", "no", "the"),
        "there are" to listOf("many", "some", "no"),
        "here is" to listOf("the", "my", "a"),
        "what is" to listOf("your", "the", "this"),
        "what are" to listOf("you", "we", "they"),
        "when are" to listOf("you", "we", "they"),
        "where is" to listOf("the", "my", "your"),
        "why is" to listOf("it", "this", "that"),
        "how is" to listOf("your", "the", "it")
    )

    // Edit distance, counting an adjacent transposition as ONE edit
    // (optimal string alignment / Damerau-Levenshtein). Plain
    // Levenshtein counts a transposition as two edits, which made
    // the classic typo "teh" -> "the" look too far away to correct
    // (distance 2, limit 1 for short words). With transposition = 1,
    // "teh" is distance 1 from "the" and corrects correctly.
    fun levenshtein(a: String, b: String): Int {
        val dp = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) dp[i][0] = i
        for (j in 0..b.length) dp[0][j] = j
        for (i in 1..a.length) for (j in 1..b.length) {
            dp[i][j] = min(
                min(dp[i - 1][j] + 1, dp[i][j - 1] + 1),
                dp[i - 1][j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1
            )
            if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                dp[i][j] = min(dp[i][j], dp[i - 2][j - 2] + 1)
            }
        }
        return dp[a.length][b.length]
    }

    /**
     * Best correction for [word], or null if it is already a word or
     * nothing is close. Candidates are ranked by keyboard-aware edit
     * cost (adjacent-key slips and transpositions 0.6, others 1.0)
     * plus a frequency penalty of at most 0.5, so frequency only
     * breaks ties inside one edit-cost step: a distance-2 word never
     * beats a distance-1 word. Personal words get a small bonus, and
     * so do words in [boost] (the context's predicted next words), so
     * "wihc" after "from" can prefer the contextually likely word.
     */
    fun bestCorrection(
        word: String,
        extra: Collection<String> = emptyList(),
        boost: Collection<String> = emptyList()
    ): String? = rankCorrection(word, extra, boost)?.word

    /**
     * The correction Space may apply by itself (Wilson, Dec 14, 2026:
     * "only confident fixes, one-tap undo"), or null when the keyboard
     * should only suggest. Confident means: the typo is at most one
     * slip away from the fix, and the fix clearly beats every other
     * candidate, so "teh" becomes "the" but "fo" (of? for? do?) or a
     * name the keyboard has not learned stays as typed.
     */
    fun confidentCorrection(
        word: String,
        extra: Collection<String> = emptyList(),
        boost: Collection<String> = emptyList()
    ): String? {
        if (word.lowercase() in NEVER_AUTOCORRECT) return null
        val r = rankCorrection(word, extra, boost) ?: return null
        if (looksLikeInflection(word.lowercase(), r.word.lowercase())) return null
        if (r.rank > CONFIDENT_MAX_RANK) return null
        if (r.distance > CONFIDENT_MAX_DISTANCE) return null
        val margin = r.runnerUpScore - r.score
        val rivalIsRare = r.runnerUpRank > 8 * r.rank + 5000
        if (margin < CONFIDENT_MARGIN && !(rivalIsRare && margin >= CONFIDENT_RARE_MARGIN)) return null
        return r.word
    }

    // A word the list lacks but that is a known word plus an ending
    // ("texting", "googled", "apps", "vibes") is probably real, not a
    // typo: suggest a fix for it, never apply one. A fix that keeps the
    // same stem and ending is still a spelling fix of that form
    // ("occured" -> "occurred", "realy" -> "really") and may apply.
    private val ENDINGS = listOf("ing", "ed", "d", "es", "s", "er", "ers", "y", "ly", "ies", "ied")

    /**
     * Dec 2026, for TapDecoder: true when Space must never replace
     * [typed] with [fix] by itself (text-speak and slang the list lacks,
     * or a known word plus an ending, like "texting"). The same guards
     * confidentCorrection uses.
     */
    fun neverAutoFix(typed: String, fix: String): Boolean {
        val w = typed.lowercase()
        if (w in NEVER_AUTOCORRECT) return true
        // Space never turns a word into a vulgar one by itself.
        if (isVulgar(fix) && !fix.equals(typed, ignoreCase = true)) return true
        ensureIndex()
        return looksLikeInflection(w, fix.lowercase())
    }
    // Dec 17, 2026 (Wilson's v54 test: "docked" swiped as "dicks", and
    // simulated swipes of "pretty" landing on a vulgar word): words a
    // swipe or an autocorrect must not pick on its own. They stay in the
    // dictionary, so typing one out letter by letter still works, and a
    // word the user has taught the keyboard is left alone.
    private val VULGAR = hashSetOf(
        "fuck", "fucking", "fucked", "shit", "bitch", "bitches", "cunt",
        "dick", "dicks", "cock", "cocks", "pussy", "pussies", "tits",
        "boob", "boobs", "porn", "porno", "slut", "sluts", "whore", "whores",
        "ass", "asses", "asshole", "bastard", "cum", "dildo", "horny",
        "blowjob", "anal", "hooker", "nude", "nudes"
    )

    /** True for a vulgar word a swipe or autocorrect must not pick by itself. */
    fun isVulgar(word: String): Boolean = word.lowercase() in VULGAR

    private fun looksLikeInflection(w: String, fix: String): Boolean {
        for (e in ENDINGS) {
            if (w.length - e.length < 3 || !w.endsWith(e)) continue
            val stem = w.dropLast(e.length)
            // A bare "d" ending is only an inflection after an "e"
            // ("vibed"); "sportd" is a slip of "sports", not a new word.
            if (e == "d" && !stem.endsWith("e")) continue
            val known = stem in wordSet ||
                // "zoomed" -> "zoom", "googled" -> "google"
                (e in setOf("ing", "ed", "er", "ers") && (stem + "e") in wordSet) ||
                ((e == "ies" || e == "ied") && (stem + "y") in wordSet)
            if (!known) continue
            val sameForm = fix.startsWith(stem.take(stem.length - 1)) && fix.endsWith(e)
            if (!sameForm) return true
        }
        return false
    }

    private class Ranked(
        val word: String, val score: Float, val distance: Float, val rank: Int,
        val runnerUpScore: Float, val runnerUpRank: Int
    )

    private fun rankCorrection(
        word: String,
        extra: Collection<String>,
        boost: Collection<String>
    ): Ranked? {
        val w = word.lowercase()
        if (w.length < 3) return null
        if (w.any { it.code > 127 }) return null // accented word: do not "correct" it away
        ensureIndex()
        if (w in wordSet) return null // already a real word: do not "correct" it
        if (extra.any { it.lowercase() == w }) return null // already a personal word

        // 1.2 for short words: two neighbouring-key slips ("tgjs" for
        // "this", Wilson, Dec 14, 2026) are still one word away.
        val limit = if (w.length <= 4) 1.2f else 2f
        val maxLenGap = limit.toInt()
        val rankScale = ln(1f + wordSet.size)
        val boostLower = HashSet<String>()
        for (b in boost) boostLower.add(b.lowercase())
        val cap = w.length + maxLenGap + 2
        val s0 = FloatArray(cap)
        val s1 = FloatArray(cap)
        val s2 = FloatArray(cap)

        var best: String? = null
        var bestScore = Float.MAX_VALUE
        var bestDistance = Float.MAX_VALUE
        var runnerUp = Float.MAX_VALUE
        var bestRank = 0
        var secondRank = Int.MAX_VALUE
        fun consider(cand: String, rank: Int?, isPersonal: Boolean) {
            val cl = cand.lowercase()
            if (abs(cl.length - w.length) > maxLenGap) return
            val dist = weightedDistance(w, cl, limit, s0, s1, s2, DOUBLED_LETTER_COST)
            if (dist > limit) return
            val freqPenalty = if (rank == null) FREQUENCY_WEIGHT else FREQUENCY_WEIGHT * ln(1f + rank) / rankScale
            var score = dist + freqPenalty - (if (isPersonal) 0.2f else 0f)
            if (cl in boostLower) score -= 0.35f
            if (best?.lowercase() == cl) {
                // The same word twice (personal and dictionary): keep
                // the better score, it is not a rival.
                if (score < bestScore) { bestScore = score; bestDistance = dist; best = cand; bestRank = rank ?: 0 }
                return
            }
            if (score < bestScore) {
                runnerUp = bestScore
                secondRank = if (best == null) Int.MAX_VALUE else bestRank
                bestScore = score
                bestDistance = dist
                best = cand
                bestRank = rank ?: 0
            } else if (score < runnerUp) {
                runnerUp = score
                secondRank = rank ?: 0
            }
        }
        for (e in extra) consider(e, null, true)
        for (i in wordsOrig.indices) {
            val lw = wordsLower[i]
            if (abs(lw.length - w.length) > maxLenGap) continue
            consider(wordsOrig[i], i, false)
        }
        val found = best ?: return null
        return Ranked(found, bestScore, bestDistance, bestRank, runnerUp, secondRank)
    }

    // ---------- Predictive touch (code 50) ----------
    private var priorPrefix: String? = null
    private var priorList: List<String>? = null
    private var priorResult: Map<Char, Float>? = null

    /**
     * Code 50 (Wilson, Nov 18, 2026): how likely each next key is,
     * given the letters already typed in this word. Keys are the
     * lowercase letters, plus ' ' for the space bar (the typed letters
     * already make a whole word). Each dictionary word that starts
     * with [prefix] votes for its next letter, weighted by how common
     * the word is (rank r votes 1 / (r + 20)). Null when nothing in
     * the dictionary starts with [prefix] — the word is already off
     * the dictionary, so there is nothing sensible to predict and the
     * keyboard falls back to plain nearest-key.
     */
    fun nextKeyPrior(prefix: String): Map<Char, Float>? {
        val p = prefix.lowercase()
        if (p.isEmpty()) return null
        ensureIndex()
        if (p == priorPrefix && priorList === indexedFor) return priorResult
        var lo = 0
        var hi = sortedWords.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (sortedWords[mid] < p) lo = mid + 1 else hi = mid
        }
        val votes = HashMap<Char, Float>()
        var total = 0f
        var i = lo
        while (i < sortedWords.size && sortedWords[i].startsWith(p)) {
            val w = sortedWords[i]
            val weight = 1f / ((wordRank[w] ?: 20_000) + 20f)
            val next = if (w.length == p.length) ' ' else w[p.length]
            if (next == ' ' || next in 'a'..'z') {
                votes[next] = (votes[next] ?: 0f) + weight
                total += weight
            }
            i++
        }
        val result = if (total <= 0f) null else votes.mapValues { it.value / total }
        priorPrefix = p
        priorList = indexedFor
        priorResult = result
        return result
    }

    // ---------- Space-bar slips (code 50) ----------
    // Keys that sit right above the space bar: hitting one of these
    // instead of Space glues two words together ("thebcat").
    private const val ABOVE_SPACE = "xcvbnm"

    /**
     * Code 50: [word] is NOT a word. If it is two common words glued
     * together, either by a key above the space bar hit instead of
     * Space ("thebcat" -> "the cat", "ifnyou" -> "if you") or by a
     * missed Space ("inthe" -> "in the"), return "left right", else
     * null. Both halves must be among the 8,000 most common words
     * ("a" and "i" are the only one-letter halves allowed). The most
     * common pair wins.
     */
    fun spaceSlipSplit(word: String): String? {
        val w = word.lowercase()
        if (w.length < 3 || !w.all { it in 'a'..'z' }) return null
        ensureIndex()
        if (w in wordSet) return null
        fun okPart(s: String): Int? {
            if (s.isEmpty()) return null
            if (s.length == 1 && s != "a" && s != "i") return null
            val r = wordRank[s] ?: return null
            return if (r < 8000) r else null
        }
        var best: String? = null
        var bestScore = Float.MAX_VALUE
        for (cut in 1 until w.length) {
            // Missed Space: split between cut-1 and cut.
            val l0 = w.substring(0, cut)
            val r0 = w.substring(cut)
            val a0 = okPart(l0)
            val b0 = okPart(r0)
            if (a0 != null && b0 != null) {
                val s = ln(1f + a0) + ln(1f + b0) + 0.5f
                if (s < bestScore) { bestScore = s; best = "$l0 $r0" }
            }
            // Slip: the letter at `cut` was meant to be Space.
            if (cut < w.length - 1 && w[cut] in ABOVE_SPACE) {
                val l1 = w.substring(0, cut)
                val r1 = w.substring(cut + 1)
                val a1 = okPart(l1)
                val b1 = okPart(r1)
                if (a1 != null && b1 != null) {
                    val s = ln(1f + a1) + ln(1f + b1)
                    if (s < bestScore) { bestScore = s; best = "$l1 $r1" }
                }
            }
        }
        return best
    }

    /** Code 50: true if both words of a split are in the top 2,000. */
    fun isCommonSplit(split: String): Boolean {
        ensureIndex()
        return split.split(' ').all { (wordRank[it] ?: Int.MAX_VALUE) < 2000 }
    }

    // ---------- Real-word typo hints (suggest-only) ----------
    private const val REAL_WORD_WINDOW = 8

    private val CONFUSABLE_GROUPS = listOf(
        listOf("their", "there", "they're"),
        listOf("your", "you're"),
        listOf("its", "it's"),
        listOf("to", "too", "two"),
        listOf("then", "than"),
        listOf("affect", "effect"),
        listOf("loose", "lose"),
        listOf("were", "where", "we're"),
        listOf("whether", "weather"),
        listOf("accept", "except"),
        listOf("quiet", "quite"),
        listOf("whose", "who's"),
        listOf("hear", "here"),
        listOf("write", "right"),
        listOf("weak", "week"),
        listOf("break", "brake"),
        listOf("piece", "peace"),
        listOf("through", "threw"),
        listOf("whole", "hole"),
        listOf("new", "knew"),
        listOf("know", "no")
    )
    private val CONFUSABLES: Map<String, Set<String>> = HashMap<String, Set<String>>().also { m ->
        for (g in CONFUSABLE_GROUPS) for (w in g) m[w] = g.filter { it != w }.toSet()
    }

    /**
     * [word] is a VALID word. If the context says another word is much
     * more likely there, return that word, else null. [predicted] is the
     * ordered list of likely next words for the words before it (learned
     * pairs, n-gram, trigram, bigram). A hint needs ALL of:
     *   - the typed word is not itself among the top predictions, and
     *   - a predicted word is either a known mix-up for it (their/there,
     *     your/you're, its/it's, then/than ...), or one adjacent-key slip
     *     or transposition away AND more common than the typed word
     *     (form -> from), and
     *   - the typed word is not one of the ~150 most common words
     *     (a known mix-up is exempt from that protection — their/there
     *     is the whole point of the feature).
     * Suggest-only: the caller only offers it in the strip.
     */
    fun contextualAlternative(word: String, predicted: List<String>): String? {
        val w = word.lowercase()
        if (w.length < 2 || predicted.isEmpty()) return null
        ensureIndex()
        if (w !in wordSet) return null
        val top = ArrayList<String>(REAL_WORD_WINDOW)
        for (p in predicted) {
            val pl = p.lowercase()
            if (pl !in top) top.add(pl)
            if (top.size >= REAL_WORD_WINDOW) break
        }
        if (w in top) return null
        val wRank = wordRank[w] ?: Int.MAX_VALUE
        val confusables = CONFUSABLES[w] ?: emptySet()
        val s0 = FloatArray(w.length + 3)
        val s1 = FloatArray(w.length + 3)
        val s2 = FloatArray(w.length + 3)
        for (c in top) {
            if (c == w) continue
            if (c in confusables) return c
            if (c !in wordSet) continue
            if (wRank < 150 || w.length < 3 || c.length < 3) continue
            if (abs(c.length - w.length) > 1) continue
            val cRank = wordRank[c] ?: continue
            if (cRank >= wRank) continue
            if (weightedDistance(w, c, 0.6f, s0, s1, s2) <= 0.6f) return c
        }
        return null
    }

    /** Best swipe match for a traced letter sequence. */
    fun bestSwipeMatch(traced: String, extra: Collection<String> = emptyList()): String? {
        val t = traced.lowercase()
        if (t.length < 3) return null
        if (t in wordPool()) return t
        val extraMatch = extra.firstOrNull { it.lowercase() == t }
        if (extraMatch != null) return extraMatch
        var best: String? = null
        var bestDist = Int.MAX_VALUE
        for (cand in extra + wordPool()) {
            val cl = cand.lowercase()
            if (cl.first() != t.first() || cl.last() != t.last()) continue
            val d = levenshtein(t, cl)
            if (d < bestDist) {
                bestDist = d
                best = cand
            }
        }
        if (bestDist <= 2) return best
        // Subsequence fallback, Oct 29, 2026: a swipe trace almost
        // always crosses extra keys on the way (a straight line from
        // S to W passes near other keys), so the trace is longer than
        // the word and edit distance alone misses it. If a dictionary
        // word appears in order inside the trace, starting on the
        // first traced letter and ending on the last, that word is
        // almost certainly the intended one — e.g. "swipe" inside a
        // noisy "swertyuipe" trace. Longest such word wins.
        // Subsequence fallback, revised Oct 29, 2026: the old
        // version required the candidate to end on the LAST traced
        // letter, so a swipe for "that" that ended on "y" could only
        // match "they" — even though "that" was also in the trace.
        // Now the last-letter gate is gone, and candidates are scored
        // by how compactly they appear in the trace: the smallest
        // span (last matched index minus first), then the longest
        // word. For "tyhgfdsaserty", "that" spans 0..10 and "they"
        // spans 0..12, so "that" wins. The first-letter gate stays:
        // where a swipe starts is the most reliable part of it.
        var subBest: String? = null
        var subBestSpan = Int.MAX_VALUE
        for (candOrig in extra + wordPool()) {
            val cand = candOrig.lowercase()
            if (cand.length < 3 || cand.first() != t.first()) continue
            var ti = 0
            var matched = true
            var firstIdx = -1
            var lastIdx = -1
            for (c in cand) {
                while (ti < t.length && t[ti] != c) ti++
                if (ti >= t.length) {
                    matched = false
                    break
                }
                if (firstIdx < 0) firstIdx = ti
                lastIdx = ti
                ti++
            }
            if (!matched) continue
            val span = lastIdx - firstIdx
            if (subBest == null || span < subBestSpan ||
                (span == subBestSpan && cand.length > subBest.length)
            ) {
                subBest = cand
                subBestSpan = span
            }
        }
        return subBest
    }
}
