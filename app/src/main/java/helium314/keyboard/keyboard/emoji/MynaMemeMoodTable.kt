// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import helium314.keyboard.keyboard.emoji.MynaMemeMoods.Category
import helium314.keyboard.keyboard.emoji.MynaMemeMoods.Sub
import helium314.keyboard.latin.suggestions.MynaTone.Tone

/**
 * Myna (2.6.1): THE mood table of the Meme Finder, data only (the owner's corrections are a change to this one file;
 * the logic is in [MynaMemeMoods]). Design `design/gboard-parity/meme-finder/v3/` (`taxonomy.png`): 12 main moods, 48
 * subcategories, each under exactly one main mood. Favourites & recent and Trending are added by the drop-down itself.
 *
 * SEARCH TERMS ONLY: the phrases below are the words sent to the GIF service; no image is bundled with the app.
 * KLIPY matches words in its items' titles (no semantic search; `research/gif-providers-2.md`), so the phrases are real
 * meme titles, quoted lines and named characters people search, romanised (Devanagari scored lower), never translated
 * into generic English: "rasode mein kaun tha" found 8 of 8 right items, "who was in the kitchen" none.
 *
 * A subcategory: its id, its name (the lane's melon label), [d] its desi phrases and [g] its global ones (each lane
 * searches one phrase; a subcategory with both shows both, desi first for a Hinglish message, global first for an
 * English one), the classifier classes it is nearest to (the mood model's ten classes, weights 0..1), its lexicon
 * (English and Hinglish words and phrases looked for in the message, NEVER sent; the phrases count too) and its weak
 * hints (everyday words that only lean towards it).
 *
 * Rules the tests check (MynaMemeMoodsTest): every subcategory has one parent; no phrase or lexicon entry is in two
 * subcategories unless listed in [MynaMemeMoods.SHARED]; no phrase is in Devanagari; every phrase is table words.
 */
internal object MynaMemeMoodTable {
    private fun d(vararg p: String) = p.toList()
    private fun g(vararg p: String) = p.toList()
    private fun s(id: String, label: String, desi: List<String>, global: List<String>, links: Map<Tone, Float>, words: List<String>,
                  weak: List<String> = emptyList()) = Sub(id, label, desi, global, links, words, weak)

    val CATEGORIES: List<Category> = listOf(
        Category("respect", "Respect & praise", "Respect", listOf(
            s("respect", "Respect", d("bhai ko salaam"), g("respect bro", "salute"),
                mapOf(Tone.GRATEFUL to 0.35f, Tone.CELEBRATING to 0.3f, Tone.AFFECTIONATE to 0.3f),
                listOf("sahi banda", "sahi bande", "sahi aadmi", "mast banda", "respect", "solid", "sher", "dil jeet liya", "izzat",
                    "salaam", "naman", "hats off", "bow down"),
                weak = listOf("sahi", "tu toh", "boss")),
            s("bro_love", "Bro love", d("bhai bhai", "yaari hai"), g("bro hug", "best friends"),
                mapOf(Tone.AFFECTIONATE to 0.55f, Tone.GRATEFUL to 0.2f),
                listOf("dosti", "dost", "yaari", "jigri", "bestie", "best friend", "bff", "brother", "bhai log", "mera bhai", "apna bhai",
                    "brotherhood"),
                weak = listOf("bhai", "bro", "yaar", "bhaiya", "dude")),
            s("legend", "Legend", d("bhai legend hai", "bhai kamal hai"), g("absolute legend"),
                mapOf(Tone.CELEBRATING to 0.3f, Tone.GRATEFUL to 0.2f),
                listOf("legend", "legendary", "bhai legend", "goat", "op", "genius", "baap"), weak = listOf("best")),
            s("well_played", "Well played", d("kya khel gaya", "wah bhai wah"), g("well played", "nailed it"),
                mapOf(Tone.CELEBRATING to 0.3f, Tone.GRATEFUL to 0.2f),
                listOf("kya khela", "jugaad", "kaam bachaya", "great job", "badhiya kaam", "gajab", "ghazab", "zabardast", "jhakaas",
                    "bawaal", "kamaal", "kamal", "nice work", "nice one", "kya baat", "kya baat hai", "kar dikhaya")),
            s("proud", "Proud", d("shabash"), g("proud of you", "so proud"),
                mapOf(Tone.AFFECTIONATE to 0.3f, Tone.CELEBRATING to 0.3f),
                listOf("proud", "garv", "naaz", "shabaash")),
        )),
        Category("love", "Love & care", "Love", listOf(
            s("romantic", "Romantic", d("tum hi ho", "pyaar hai"), g("i love you", "love you"),
                mapOf(Tone.AFFECTIONATE to 0.9f),
                listOf("love u", "luv u", "pyar", "jaan", "jaanu", "baby", "sweetheart", "kiss", "ishq", "mohabbat", "darling",
                    "my love", "cute couple"), weak = listOf("love")),
            s("miss_you", "Miss you", d("yaad aa rahi hai"), g("miss you", "missing you"),
                mapOf(Tone.AFFECTIONATE to 0.4f, Tone.SAD to 0.4f),
                listOf("miss u", "yaad", "yaad aa rahi", "yaad aa raha", "yaad aata")),
            s("hug", "Hug", d("jaadu ki jhappi"), g("virtual hug", "bear hug"),
                mapOf(Tone.AFFECTIONATE to 0.5f, Tone.SAD to 0.2f),
                listOf("hug", "hugs", "jhappi", "gale lag", "sending hugs", "group hug")),
            s("wholesome", "Wholesome", d("kitna cute hai"), g("wholesome", "aww cute"),
                mapOf(Tone.AFFECTIONATE to 0.4f),
                listOf("cute", "cutie", "aww", "awww", "pyaara", "pyari", "adorable")),
            s("comfort", "Get well / comfort", d("sab theek ho jayega", "all is well"), g("get well soon", "you got this"),
                mapOf(Tone.SAD to 0.4f, Tone.AFFECTIONATE to 0.4f),
                listOf("get well", "take care", "sab theek", "theek ho jayega", "khayal rakhna", "dhyan rakhna", "feel better",
                    "don t worry", "fikar mat")),
        )),
        Category("funny", "Funny", "Funny", listOf(
            s("laugh", "Laugh", d("hasi nahi ruk rahi"), g("laughing hard", "crying laughing"),
                mapOf(Tone.JOKING to 0.9f),
                listOf("lol", "lmao", "lmfao", "rofl", "haha", "hahaha", "hahahaha", "hehe", "xd", "hasi", "has has ke", "pet dard",
                    "hasa hasa", "funny", "silly", "goofy", "masti", "mazak", "mazaak", "just kidding", "jk"), weak = listOf("ha")),
            s("teasing", "Teasing / roast", d("le li iski"), g("roasted", "oh really"),
                mapOf(Tone.JOKING to 0.5f, Tone.SARCASTIC to 0.15f),
                listOf("abey", "abe", "oye", "nautanki", "drama", "tease", "chal hatt", "hatt", "pagal", "chup kar", "kuch bhi",
                    "le li", "roast"), weak = listOf("chup")),
            s("savage", "Savage", d("ab aaya na line pe"), g("savage reply", "mic drop"),
                mapOf(Tone.SARCASTIC to 0.3f, Tone.JOKING to 0.3f),
                listOf("savage", "burn", "owned", "gaya tu", "insult", "boom")),
        )),
        Category("sarcasm", "Sarcasm", "Sarcasm", listOf(
            s("slow_clap", "Slow clap", d("wah wah"), g("sarcastic clap", "slow clap"),
                mapOf(Tone.SARCASTIC to 0.6f),
                listOf("clap", "taali", "bravo")),
            s("eye_roll", "Eye-roll", d("haan haan bilkul"), g("side eye chloe", "eye roll"),
                mapOf(Tone.SARCASTIC to 0.6f, Tone.ANNOYED to 0.25f),
                listOf("whatever", "haan haan", "rolling eyes", "jo bhi")),
            s("sure", "\"Sure\"", d("jhooth mat bol"), g("sure jan", "ok boomer"),
                mapOf(Tone.SARCASTIC to 0.5f),
                listOf("yeah right", "sure sure", "haan bilkul", "obviously", "of course")),
            s("wow_great", "Wow great", d("kya baat hai"), g("this is fine", "oh great"),
                mapOf(Tone.SARCASTIC to 0.8f, Tone.ANNOYED to 0.15f),
                listOf("very funny", "how nice", "wah kya baat", "bahut badhiya", "kitna accha", "great great", "wow great"),
                weak = listOf("great", "nice")),
            s("thanks_a_lot", "Thanks a lot", d("bahut shukriya"), g("thanks a lot sarcastic", "thanks for nothing"),
                mapOf(Tone.SARCASTIC to 0.5f),
                listOf("thanks a lot", "ehsaan")),
        )),
        Category("angry", "Angry", "Angry", listOf(
            s("annoyed", "Annoyed", d("dimag mat kha"), g("annoyed", "ugh"),
                mapOf(Tone.ANNOYED to 0.55f),
                listOf("irritate", "irritating", "chidh", "uff", "uffo", "kya yaar", "kitni baar", "pareshan", "kyun", "why")),
            s("rage", "Rage", d("khopdi tod"), g("angry rage", "so angry"),
                mapOf(Tone.ANNOYED to 0.7f),
                listOf("angry", "gussa", "ghussa", "dimag kharab", "dimaag kharab", "pagal kar", "rage", "furious")),
            s("fed_up", "Fed up", d("bas kar bhai"), g("fed up", "i am done"),
                mapOf(Tone.ANNOYED to 0.5f, Tone.SAD to 0.1f),
                listOf("so done", "done with", "bas kar", "enough", "tang aa gaya", "pak gaya")),
        )),
        Category("sad", "Sad", "Sad", listOf(
            s("crying", "Crying", d("rona aa gaya"), g("crying", "sad crying"),
                mapOf(Tone.SAD to 0.9f),
                listOf("sad", "dukh", "rona", "ro raha", "ro rahi", "upset", "cry", "udaas", "udas", "bura lag", "disappointed")),
            s("heartbreak", "Heartbreak", d("dil toot gaya"), g("heartbroken"),
                mapOf(Tone.SAD to 0.6f),
                listOf("breakup", "break up", "dil toot", "dil tut", "dil toota", "broke up", "dhoka", "cheated")),
            s("lonely", "Lonely", d("tanhai"), g("lonely", "forever alone"),
                mapOf(Tone.SAD to 0.5f),
                listOf("alone", "akela", "akeli", "tanha", "koi nahi")),
        )),
        Category("shock", "Shock & confusion", "Shock", listOf(
            s("mind_blown", "Mind blown", d("dimag hil gaya"), g("mind blown", "omg"),
                mapOf(Tone.SHOCKED to 0.9f, Tone.CELEBRATING to 0.1f),
                listOf("oh my god", "shocked", "shock", "whoa", "hai ram", "baap re", "bapre", "wow", "waah", "amazing", "awesome",
                    "superb", "wonderful"), weak = listOf("wah")),
            s("confused", "Confused", d("kuch samajh nahi aaya"), g("confused math lady", "confused"),
                mapOf(Tone.SHOCKED to 0.35f, Tone.NEUTRAL to 0.1f),
                listOf("huh", "samjha nahi", "samajh nahi", "samjhi nahi", "matlab", "kya matlab", "kaise", "hmm", "hmmm", "soch",
                    "sochta", "sochti", "thinking"), weak = listOf("kya")),
            s("wait_what", "Wait what", d("kya bol raha hai", "ye kya ho raha hai"), g("wait what", "no way"),
                mapOf(Tone.SHOCKED to 0.5f),
                listOf("what", "seriously", "sach me", "sach mein", "sachi", "really", "jhooth", "jhoot", "impossible",
                    "ho hi nahi sakta", "kya bol raha", "kya bol rahi", "kya baat kar raha", "for real")),
            s("scared", "Scared", d("darr gaya"), g("scared", "nervous"),
                mapOf(Tone.SHOCKED to 0.3f, Tone.SAD to 0.15f, Tone.AWKWARD to 0.1f),
                listOf("dar", "darr", "dar lag", "ghabra", "bhoot", "horror", "tension", "ghabrahat")),
        )),
        Category("celebrate", "Celebrate", "Celebrate", listOf(
            s("party", "Party / dance", d("pawri ho rahi hai"), g("party dance", "celebration dance"),
                mapOf(Tone.CELEBRATING to 0.6f),
                listOf("party", "parteh", "pawri", "celebrate", "celebration", "dj", "dance", "naach", "nachenge", "nacho", "thumka")),
            s("congrats", "Congrats", d("badhai ho"), g("congratulations", "well done"),
                mapOf(Tone.CELEBRATING to 0.6f, Tone.GRATEFUL to 0.1f),
                listOf("congrats", "badhai", "badhaai", "mubarak", "mubarakan", "selection", "selected", "placement", "promotion",
                    "pass ho")),
            s("birthday", "Birthday", d("happy birthday bhai"), g("happy birthday", "birthday cake"),
                mapOf(Tone.CELEBRATING to 0.5f),
                listOf("birthday", "bday", "hbd", "janamdin", "janmdin")),
            s("lets_go", "Let's go / win", d("jeet gaye", "chak de india"), g("let's go", "victory"),
                mapOf(Tone.CELEBRATING to 0.55f),
                listOf("let s go", "lets go", "letsgo", "lessgo", "lesgo", "lfg", "chalo", "aaja", "aaja bhai", "hype", "josh", "lit",
                    "fire", "on fire", "jalwa", "jeet", "jeet gya", "won", "win", "winner", "jeeta", "excited", "cant wait",
                    "can t wait", "yay", "finally", "phew", "bach gaya", "bach gaye", "relief")),
        )),
        Category("replies", "Replies", "Replies", listOf(
            s("yes_ok", "Yes / OK", d("haan bhai", "thik hai"), g("thumbs up", "yes ok"),
                mapOf(Tone.NEUTRAL to 0.6f),
                listOf("haan", "haanji", "bilkul", "done", "yes", "yup", "yep", "pakka", "agreed", "agree", "ok", "okay", "okk",
                    "theek hai", "accha", "achha", "acha", "chalo theek"), weak = listOf("han")),
            s("no", "No", d("nahi", "bilkul nahi"), g("michael scott no", "nope"),
                mapOf(Tone.NEUTRAL to 0.2f, Tone.ANNOYED to 0.1f),
                listOf("mat kar", "no thanks", "rehne de"), weak = listOf("no", "nahi", "na", "nah", "nahin")),
            s("thanks", "Thanks", d("shukriya", "dhanyavaad"), g("thank you", "thanks bro"),
                mapOf(Tone.GRATEFUL to 0.9f),
                listOf("thanks", "thank", "thanku", "thnx", "thx", "dhanyawad", "thanks bhai")),
            s("sorry", "Sorry", d("maaf kar do"), g("sorry", "my bad"),
                mapOf(Tone.AWKWARD to 0.4f, Tone.SAD to 0.2f),
                listOf("sorry yaar", "maaf", "maafi", "mafi", "galti")),
        )),
        Category("daily", "Daily life", "Daily life", listOf(
            s("hungry", "Hungry / food", d("bhook lagi"), g("hungry", "food"),
                mapOf(Tone.NEUTRAL to 0.2f, Tone.JOKING to 0.1f),
                listOf("bhook", "bhukh", "bhooka", "bhookh", "khana", "khaana", "biryani", "pizza", "maggi", "chai", "samosa",
                    "momos", "dinner", "lunch", "breakfast", "nashta")),
            s("tired", "Tired / sleepy", d("neend aa rahi"), g("sleepy", "tired"),
                mapOf(Tone.SAD to 0.3f, Tone.ANNOYED to 0.2f),
                listOf("thak", "thak gaya", "thak gayi", "thaka", "thaki", "thakaan", "exhausted", "neend", "nind", "raat bhar",
                    "bored", "boring", "bore", "good night", "gn", "so ja", "so jao")),
            s("exam_work", "Exam / work", d("padhai"), g("exam stress", "mr bean exam"),
                mapOf(Tone.SAD to 0.2f, Tone.ANNOYED to 0.2f),
                listOf("exam", "exams", "padh", "padhna", "study", "studying", "test", "viva", "syllabus", "backlog", "assignment",
                    "homework", "result", "marks", "paper", "office", "meeting", "meetings", "manager", "deadline", "client",
                    "overtime", "wfh", "appraisal", "kaam", "monday", "mondays"), weak = listOf("work")),
            s("broke", "Broke / money", d("paise nahi hai", "paisa hi paisa hoga"), g("broke", "no money"),
                mapOf(Tone.JOKING to 0.2f, Tone.SAD to 0.1f),
                listOf("paisa", "paise", "udhaar", "udhar", "salary", "kharcha", "money", "rent", "emi", "treat de")),
            s("late", "Late / waiting", d("late ho gaya"), g("waiting skeleton", "waiting"),
                mapOf(Tone.ANNOYED to 0.35f, Tone.SARCASTIC to 0.2f),
                listOf("late", "der", "delay", "delayed", "wait", "intezaar", "kab aayega", "kab aaoge", "kab aayegi", "kahan ho",
                    "kidhar ho", "kaha ho", "jaldi aa")),
        )),
        Category("awkward", "Awkward", "Awkward", listOf(
            s("oops", "Oops / facepalm", d("galti se mistake"), g("facepalm", "oops"),
                mapOf(Tone.AWKWARD to 0.5f, Tone.ANNOYED to 0.2f),
                listOf("smh", "oopsie", "bewakoof", "bhagwan bachaye", "galti se")),
            s("shrug", "Shrug", d("pata nahi"), g("shrug", "i dont know"),
                mapOf(Tone.NEUTRAL to 0.3f, Tone.AWKWARD to 0.1f),
                listOf("pta nhi", "pata nhi", "idk", "dunno", "kya pata", "who knows")),
            s("cringe", "Cringe", d("kitne cringe log hai"), g("cringe", "awkward"),
                mapOf(Tone.AWKWARD to 0.8f),
                listOf("yikes", "ew", "eww", "chhi", "chee", "chi chi", "akward", "ajeeb", "weird", "embarrassing", "embarrassed",
                    "sharam", "sharmindgi")),
        )),
        Category("desi", "Desi & Bollywood", "Desi", listOf(
            s("bollywood", "Bollywood reaction", d("srk reaction", "filmy dialogue"), g(),
                mapOf(Tone.JOKING to 0.3f),
                listOf("bollywood", "filmy", "picture dekhne", "movie", "srk", "salman", "picture abhi baaki hai")),
            s("hera_pheri", "Hera Pheri & Welcome", d("babu rao", "utha le re baba", "majnu bhai painting", "control uday control"), g(),
                mapOf(Tone.JOKING to 0.4f),
                listOf("hera pheri", "utha le", "majnu", "uday shetty", "control uday", "welcome")),
            s("tv_drama", "TV serial drama", d("rasode mein kaun tha", "jethalal"), g(),
                mapOf(Tone.JOKING to 0.3f, Tone.SHOCKED to 0.1f),
                listOf("rasode", "kokilaben", "gopi bahu", "serial", "saas bahu", "drama queen", "tmkoc", "sharma ji ka beta",
                    "sharmaji ka beta", "sharma ji", "mummy", "chappal", "rishtedaar", "relatives", "log kya kahenge")),
            s("cricket", "Cricket", d("dhoni finishes", "kohli celebration"), g("cricket celebration"),
                mapOf(Tone.CELEBRATING to 0.4f),
                listOf("cricket", "match", "sixer", "century", "wicket", "ipl", "kohli", "virat", "dhoni", "world cup", "haar",
                    "haar gaye", "haar gye", "har gaye", "hara diya")),
        )),
    )

    /** The 2-3 nearest main moods, for "Similar moods" under a mood's lanes. */
    val NEAR: Map<String, List<String>> = mapOf(
        "respect" to listOf("love", "celebrate", "funny"),
        "love" to listOf("respect", "sad", "replies"),
        "funny" to listOf("sarcasm", "desi", "awkward"),
        "sarcasm" to listOf("angry", "funny", "desi"),
        "angry" to listOf("sarcasm", "sad", "daily"),
        "sad" to listOf("love", "angry", "awkward"),
        "shock" to listOf("funny", "awkward", "sarcasm"),
        "celebrate" to listOf("respect", "funny", "love"),
        "replies" to listOf("funny", "love", "celebrate"),
        "daily" to listOf("funny", "angry", "sarcasm"),
        "awkward" to listOf("funny", "shock", "replies"),
        "desi" to listOf("funny", "sarcasm", "celebrate"),
        MynaMemeMoods.SAVED to listOf("replies", "funny", "celebrate"),
        MynaMemeMoods.TRENDING to listOf("replies", "funny", "celebrate"),
    )

    /**
     * Entries allowed in two subcategories, each with its reason (tested): "kya baat hai" is a praise in the message
     * (Well played's lexicon) and the best-titled search for a sarcastic "wow, great" (Wow great's phrase).
     */
    val SHARED: Set<String> = setOf("kya baat hai")
}
