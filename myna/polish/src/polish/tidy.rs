//! Tidy: two plain clean-up rules on the polished text, after the model has set the punctuation
//! (2026-12-18, from the measurements in C:/Claude/voice-bubble/design/dictation-diagnosis).
//!
//! 1. **Doubled words** ("should should lead" -> "should lead", "Claude Claude Code" -> "Claude Code"):
//!    the same word twice in a row with nothing between them (no comma, no full stop) is a stumble.
//!    Always on. Never for a double said on purpose: "had had", "that that", "is is", an intensifier
//!    ("very very", "no no", "bye bye", "so so"), a number, two words with different capitals ("Will
//!    will"), or a Hinglish reduplication ("theek theek", "jaldi jaldi", "alag alag": the words of
//!    `HINGLISH`, taken from the keyboard's Hinglish dictionary where it lists the word after itself).
//!    The polish model's drop head already leaves out some of these; this catches the rest.
//! 2. **Filler "like"** (off unless the app turns it on: `set_leave_out_like`): only where the data showed
//!    it is a filler, never "like" as a verb or a comparison:
//!    - "Like, ..." opening a sentence, and ", like, ..." set off by commas;
//!    - "and like" / "but like" / "so like" / "or like" ("and like the local repositories"), unless an
//!      object or a person follows ("and like it", "and like to", "and like I");
//!    - ", like I ..." / ", like we ..." starting a clause after a comma (not "like I said");
//!    - ", like not / even / very / when / what / how / who / whatever ..." after a comma.
//!    Never "I like", "looks like", "like this", "like a", "something like": those patterns are not in
//!    the list above. Measured on his recordings (FIXES.md in the folder above).
//!
//! The same rules as `scripts/tidy_proto.py` in that folder (keep the two in step).

use std::sync::atomic::{AtomicBool, Ordering};

static LEAVE_OUT_LIKE: AtomicBool = AtomicBool::new(false);

/// Turns the filler-"like" rule on or off for every later `tidy` call (the app's setting).
pub fn set_leave_out_like(on: bool) {
    LEAVE_OUT_LIKE.store(on, Ordering::Relaxed);
}

/// Whether the filler-"like" rule is on.
pub fn leave_out_like() -> bool {
    LEAVE_OUT_LIKE.load(Ordering::Relaxed)
}

/// Said twice on purpose, so never one of a pair to leave out.
const KEEP_DOUBLE: &str = "had that is do does her very really so much too way far more again no yes yeah okay ok \
bye ha haha hey please super nah well now there never bla blah tick tock chop knock night wait go come bad baby";

const NUMBERS: &str = "zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen \
fifteen sixteen seventeen eighteen nineteen twenty thirty forty fifty sixty seventy eighty ninety hundred thousand \
million billion";

/// Hinglish words said twice as one word ("theek theek", "jaldi jaldi"): the Myna keyboard's Hinglish dictionary
/// (dictionaries/wordlists/main_hi_Latn.combined.gz) lists each of these with itself as the next word, and none is
/// a common English word; plus the everyday ones named by hand (numbers, question words, size and place words).
const HINGLISH: &str = "aache aage aahista aaja aate abhi accha acha achha aeyy alag andar apna apne apni arre baar \
bada bade badi bahar bahut baithe baithi baithte balle banate bante bhaag bhaage bhadak bhag bhago bhai bhigo bhinn \
bhinna bhoot boond bora chaar chabad chadhte chaiyya chal chalte cheekh chhota chhote chhoti chhup chhupi chhuta \
chori chota chote choti chuk chup chupi chupke daane daud daudte dekhte dhak dhan dheere dhir dhire dhoom dhoondh \
dhundte dikha din door dur ek gaate gali garam ghanta ghar ghata ghoomte ghumte ginte girte goo gore haa haah haan \
haath halka han har hasa hasta haste jaate jab jagah jaldi kaale kaali kab kabhee kabhi kahaan kahan kahin kaise \
karte kaun khaali khaate khali khana khar khate khel khelte khil khila khilte kho khojte khoya khu khula khuli kis \
kitna kitne kitni koi kon kone kood kuch kya ladte lagate lol mar masaba mast mauka mazak naya naye nayi neeche om \
paanch paani paas padho padhte padte pahunchte paisa pani peeche peete pls plzz purana purane puri pwd pyaar pyaari \
raat rakhte rehte roz saari saath sab sach saf sahi samay sambhalte sath seedha seedhe soya subah sunate sunte tab \
teen thake thanda thandi theek thik thoda thodi thora ud unchi upar vaise waah";

/// "and like", "but like", "so like", "or like".
const CONJUNCTIONS: [&str; 4] = ["and", "but", "so", "or"];
/// After "and like": a verb's object or a person follows ("and like it", "and like to", "and like I"), so it may
/// be the verb. Kept.
const NOT_AFTER_CONJUNCTION: [&str; 15] =
    ["to", "it", "them", "him", "her", "me", "us", "this", "that", "these", "those", "i", "you", "we", "they"];
/// ", like I ..." starts a clause.
const SUBJECTS: [&str; 6] = ["i", "we", "you", "they", "he", "she"];
/// ... but ", like I said" means "as I said".
const SAID: [&str; 7] = ["said", "say", "mentioned", "told", "asked", "meant", "mean"];
/// ", like not even a little", ", like when ...", ", like whatever ...": a filler in front of these.
const LEADS: [&str; 27] = [
    "not", "even", "very", "really", "basically", "literally", "maybe", "probably", "actually", "just", "also",
    "every", "both", "all", "whatever", "when", "what", "who", "how", "where", "why", "if", "because", "yeah",
    "okay", "ok", "honestly",
];
const LEADS_MORE: [&str; 2] = ["obviously", "definitely"];

fn listed(list: &str, word: &str) -> bool {
    list.split_whitespace().any(|w| w == word)
}

/// The word in lower case with only letters, digits, `_` and `'` ("Like," -> "like").
fn core(token: &str) -> String {
    token
        .chars()
        .filter(|c| c.is_alphanumeric() || *c == '_' || *c == '\'')
        .flat_map(char::to_lowercase)
        .collect()
}

/// The token without opening quotes or brackets and without the punctuation after it.
fn bare(token: &str) -> &str {
    token
        .trim_start_matches(['"', '\'', '(', '['])
        .trim_end_matches([',', '.', '?', '!', ':', ';', '"', '\'', ')', ']'])
}

/// A plain word of letters (an apostrophe inside is fine): "Claude", "don't", not "3D" or "x.com".
fn is_word(token: &str) -> bool {
    let b = bare(token);
    let mut chars = b.chars();
    chars.next().is_some_and(|c| c.is_ascii_alphabetic()) && chars.all(|c| c.is_ascii_alphabetic() || c == '\'')
}

fn ends_sentence(token: &str) -> bool {
    token == "//" || token == "*" || token.ends_with(['.', '?', '!'])
}

fn ends_with_mark(token: &str) -> bool {
    token.ends_with([',', '.', '?', '!', ':', ';'])
}

fn starts_upper(token: &str) -> bool {
    bare(token).chars().next().is_some_and(char::is_uppercase)
}

fn capitalised(token: &str) -> String {
    let mut chars = token.chars();
    match chars.next() {
        Some(first) => first.to_uppercase().collect::<String>() + chars.as_str(),
        None => String::new(),
    }
}

/// Rule 1: of two copies of a word in a row, the second goes; the first takes any punctuation after it.
fn doubled(tokens: Vec<String>) -> Vec<String> {
    let mut out: Vec<String> = Vec::with_capacity(tokens.len());
    for token in tokens {
        if let Some(last) = out.last() {
            let starts_letter = token.chars().next().is_some_and(|c| c.is_ascii_alphabetic());
            if starts_letter && is_word(&token) && is_word(last) && !ends_with_mark(last) {
                let (a, b) = (core(last), core(&token));
                let start = out.len() == 1 || ends_sentence(&out[out.len() - 2]);
                let same_case =
                    starts_upper(last) == starts_upper(&token) || (start && !starts_upper(&token));
                if a == b
                    && same_case
                    && !listed(KEEP_DOUBLE, &a)
                    && !listed(NUMBERS, &a)
                    && !listed(HINGLISH, &a)
                {
                    let tail = token.trim_start_matches(|c: char| c.is_ascii_alphabetic() || c == '\'');
                    let tail = tail.to_string();
                    if let Some(last) = out.last_mut() {
                        last.push_str(&tail);
                    }
                    continue;
                }
            }
        }
        out.push(token);
    }
    out
}

/// Rule 2: filler "like" (see the module notes for the patterns).
fn like(mut tokens: Vec<String>) -> Vec<String> {
    let mut out: Vec<String> = Vec::with_capacity(tokens.len());
    let mut i = 0;
    while i < tokens.len() {
        let token = &tokens[i];
        if core(token) == "like" && bare(token).eq_ignore_ascii_case("like") {
            let prev = out.last().map(String::as_str).unwrap_or("");
            let next = tokens.get(i + 1).map(String::as_str).unwrap_or("");
            let after = tokens.get(i + 2).map(String::as_str).unwrap_or("");
            let start = out.is_empty() || ends_sentence(prev);
            let comma_after = token.ends_with(',');
            let comma_before = prev.ends_with(',');
            let (n, prev_core) = (core(next), core(prev));
            let filler = if next.is_empty() || ends_sentence(token) || !is_word(next) {
                false
            } else if start && comma_after {
                true // "Like, ..."
            } else if comma_before && comma_after {
                true // ", like, ..."
            } else if CONJUNCTIONS.contains(&prev_core.as_str())
                && !comma_before
                && !comma_after
                && !NOT_AFTER_CONJUNCTION.contains(&n.as_str())
                && !prev.ends_with(['.', '?', '!'])
            {
                true // "and like the local repositories"
            } else if comma_before && !comma_after && SUBJECTS.contains(&n.as_str()) {
                !SAID.contains(&core(after).as_str()) // ", like I use ...", not ", like I said"
            } else {
                comma_before
                    && !comma_after
                    && (LEADS.contains(&n.as_str()) || LEADS_MORE.contains(&n.as_str()))
            };
            if filler {
                if start && next.chars().next().is_some_and(char::is_lowercase) {
                    tokens[i + 1] = capitalised(next);
                }
                i += 1;
                continue;
            }
        }
        out.push(tokens[i].clone());
        i += 1;
    }
    out
}

/// `text` (polished, with any `//` and `*` layout markers) with doubled words left out, and filler "like" too
/// when `leave_out_like`.
pub fn tidy(text: &str, leave_out_like: bool) -> String {
    let tokens: Vec<String> = text.split_whitespace().map(str::to_string).collect();
    if tokens.is_empty() {
        return text.to_string();
    }
    let mut tokens = doubled(tokens);
    if leave_out_like {
        tokens = like(tokens);
    }
    tokens.join(" ")
}

#[cfg(test)]
mod tests {
    use super::*;

    fn d(text: &str) -> String {
        tidy(text, false)
    }

    fn l(text: &str) -> String {
        tidy(text, true)
    }

    #[test]
    fn a_doubled_word_goes() {
        assert_eq!(d("Everything should should lead the story."), "Everything should lead the story.");
        assert_eq!(d("It should be hosted by Claude Claude Code."), "It should be hosted by Claude Code.");
        assert_eq!(d("The the cat sat."), "The cat sat.");
        assert_eq!(d("properly test test."), "properly test.");
        assert_eq!(d("in in that video, if if you would"), "in that video, if you would");
        assert_eq!(d("I'll I'll probably give it"), "I'll probably give it");
    }

    #[test]
    fn a_double_said_on_purpose_stays() {
        for text in [
            "What he had had was enough.",
            "I think that that is fine.",
            "What it is is a keyboard.",
            "It is very very good.",
            "No no, keep it.",
            "Bye bye.",
            "It was so so.",
            "Room two two four.",
            "I think Will will come.",
            "Theek theek, jaldi jaldi karo, dheere dheere, alag alag, chhota chhota.",
            "Haan haan, kya kya hua?",
            "a much much better tool",
        ] {
            assert_eq!(d(text), text);
        }
    }

    #[test]
    fn a_double_across_a_comma_or_a_sentence_end_stays() {
        for text in ["Hello, hello, hello.", "this, this, this one", "for you, you can", "Do it. It works.", "go to // to"] {
            assert_eq!(d(text), text);
        }
        assert_eq!(d("It works. works fine"), "It works. works fine");
    }

    #[test]
    fn numbers_and_odd_tokens_stay() {
        for text in ["1 1 2", "3D 3D", "x.com x.com", "one one page"] {
            assert_eq!(d(text), text);
        }
    }

    #[test]
    fn filler_like_goes_only_when_asked() {
        let text = "And like the local repositories, like not even a little.";
        assert_eq!(d(text), text);
        assert_eq!(l(text), "And the local repositories, not even a little.");
    }

    #[test]
    fn filler_like_patterns() {
        assert_eq!(l("Like, I don't know."), "I don't know.");
        assert_eq!(l("It was, like, really good."), "It was, really good.");
        assert_eq!(l("a post or a quote or like opinion."), "a post or a quote or opinion.");
        assert_eq!(l("more information, like I use multiple accounts"), "more information, I use multiple accounts");
        assert_eq!(l("the transcript, like not even a little"), "the transcript, not even a little");
        assert_eq!(l("and like like how many of them"), "and how many of them");
        assert_eq!(l("Story is weak. Like, there is nothing."), "Story is weak. There is nothing.");
    }

    #[test]
    fn like_as_a_verb_or_a_comparison_stays() {
        for text in [
            "I like the post.",
            "It looks like a dream.",
            "Do it like this.",
            "something like that, okay",
            "It is like a keyboard.",
            "I would like to know.",
            "and like it a lot",
            "and like to dance",
            "Keep it, like I said, short.",
            "the thing I never like is this",
            "sit like this, like this",
            "tools, like the Unreal Engine?",
            "it takes, like 5 minutes",
            "I feel like we should go.",
        ] {
            assert_eq!(l(text), text, "{text}");
        }
    }

    #[test]
    fn layout_markers_are_left_alone() {
        assert_eq!(d("Do this: * Red red apples * Oat milk"), "Do this: * Red apples * Oat milk");
        assert_eq!(l("// Like, start here."), "// Start here.");
    }
}
