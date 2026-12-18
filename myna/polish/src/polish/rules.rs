//! From the polish model's chances to text with layout markers. Plain rules,
//! the same as OwnVoice's scripts/polish_rules.py (keep the two in step).
//!
//! The rules lean careful: a missed paragraph or full stop costs nothing next
//! to unpolished text, a wrong one has to be fixed by hand.

use once_cell::sync::Lazy;
use regex::Regex;
use serde::Deserialize;

pub const BREAK_NONE: usize = 0;
pub const BREAK_PARAGRAPH: usize = 1;
pub const BREAK_ITEM: usize = 2;
/// What can follow a word. Index 0 is nothing.
const PUNCT: [&str; 5] = ["", ",", ".", "?", ":"];
const COMMA: usize = 1;
const FULL_STOP: usize = 2;
const QUESTION: usize = 3;
const COLON: usize = 4;

/// A word whose first letter may change case: not MCP, GitHub or 3D.
static PLAIN: Lazy<Regex> = Lazy::new(|| Regex::new(r"^[A-Za-z][a-z']*$").unwrap());
/// p.m, e.g, U.S.A: single letters with dots between.
static ABBREVIATION: Lazy<Regex> = Lazy::new(|| Regex::new(r"^[A-Za-z](\.[A-Za-z])+$").unwrap());

/// The model's answer for one word: the chance of each choice.
#[derive(Clone, Debug, PartialEq)]
pub struct Chance {
    /// Nothing, a paragraph, or a list item starts at this word.
    pub brk: [f32; 3],
    /// Nothing, a comma, a full stop, a question mark or a colon follows it.
    pub punct: [f32; 5],
    /// Lower case, upper case, for a word inside a sentence (a name keeps its
    /// capital). The capital that starts a sentence is a rule in `mark`.
    pub case: [f32; 2],
}

/// The numbers the rules turn on, read from the model's `polish.json`.
#[derive(Clone, Debug, Deserialize)]
pub struct Rules {
    /// How sure the model must be to start a paragraph.
    pub threshold: f32,
    /// How sure it must be to call it a list item instead (a wrong list looks
    /// worse than a wrong paragraph).
    pub item_threshold: f32,
    /// The fewest words between two breaks.
    pub apart: usize,
    /// A list needs this many items, else its items start paragraphs.
    pub min_items: usize,
    /// A paragraph shorter than this many words joins its neighbour.
    pub min_paragraph: usize,
    /// How sure it must be that a sentence ends, to write a full stop or a
    /// question mark.
    pub stop_at: f32,
    /// The same, when the speech model itself started the next word with a
    /// capital: it heard a sentence start there.
    pub heard_stop_at: f32,
    /// How sure it must be that the sentence is a question; else a full stop.
    pub question_at: f32,
    /// How sure it must be to write a colon (a stray one stands out).
    pub colon_at: f32,
    /// How sure it must be to take a capital away (a wrong one ruins a name).
    pub lower_at: f32,
    /// How sure a 12-output model must be that a word was abandoned before `drop` may leave it out.
    /// Absent: nothing is ever left out.
    #[serde(default)]
    pub drop_at: Option<f32>,
    /// The lower chance enough for one or two words said again at once ("I I want"). Absent: `drop_at`.
    #[serde(default)]
    pub short_drop_at: Option<f32>,
}

/// "video." is the bare word "video" followed by a full stop. The model reads
/// bare words, and whatever the speech model put after a word is replaced. An
/// abbreviation keeps its own last full stop ("p.m." is bare "p.m."); other
/// dotted words do not ("rules.rs." is bare "rules.rs" and a full stop).
pub fn split_word(word: &str) -> (&str, usize) {
    let mut body = word.trim_end_matches([',', '.', '?', '!', ':', ';']);
    if body.is_empty() {
        return (word, 0);
    }
    let mut tail = &word[body.len()..];
    if tail.starts_with('.') && ABBREVIATION.is_match(body) {
        body = &word[..body.len() + 1];
        tail = &tail[1..];
    }
    let punct = match tail.chars().last() {
        Some(',') | Some(';') => COMMA,
        Some('.') | Some('!') => FULL_STOP,
        Some('?') => QUESTION,
        Some(':') => COLON,
        _ => 0,
    };
    (body, punct)
}

/// Does the bare word start with a capital (after any opening quote or bracket)?
pub fn has_capital(bare: &str) -> bool {
    bare.trim_start_matches(['"', '\'', '(', '['])
        .chars()
        .next()
        .is_some_and(char::is_uppercase)
}

fn may_change_case(bare: &str) -> bool {
    PLAIN.is_match(bare) && bare != "I" && !bare.starts_with("I'")
}

fn starts_upper(bare: &str) -> bool {
    bare.chars().next().is_some_and(char::is_uppercase)
}

/// Did the speech model hear a sentence start at word `i`? It wrote a capital
/// on a word that is no name (the model would lowercase it). The speech model
/// rarely does that by mistake.
fn heard_start(bare: &[&str], chances: &[Chance], i: usize) -> bool {
    if i >= bare.len() || !starts_upper(bare[i]) || !may_change_case(bare[i]) {
        return false;
    }
    never_a_name(bare, i) || (chances[i].case[0] >= 0.5 && !in_a_name(bare, i))
}

/// Words that are never a name. A capital the speech model wrote on one of
/// them can only mean it heard a sentence start, so the word either gets a
/// full stop before it or loses the capital: never neither.
const NEVER_A_NAME: &str = "a about add after again all also am an and another any are as at be because been before being but by call can \
change check could create did do does doing done don't each even every find first fix for from generate get give go \
going had has have he her here his how if in into is it its it's just keep know let let's like look make maybe me \
more most my need next no not now of on one only open or other our out over please put really remove right run \
said say second see send set she should show so some start still take tell than that that's the their them then \
there these they think this those to too try up update us use very want was we well were what when where which \
while who why with would yeah yes you your";

static NEVER_A_NAME_SET: Lazy<std::collections::HashSet<&'static str>> =
    Lazy::new(|| NEVER_A_NAME.split_whitespace().collect());

/// Word `i` is one of the words that are never a name, and it does not follow
/// a name (inside a title such a word keeps its capital: "Lord Of The
/// Rings"). A capital on another such word before it is no name: "And After
/// that" is two stray capitals, not a title.
fn never_a_name(bare: &[&str], i: usize) -> bool {
    let listed = |word: &str| NEVER_A_NAME_SET.contains(word.to_ascii_lowercase().as_str());
    let after_name = i > 0 && {
        let before = bare[i - 1];
        starts_upper(before) && before != "I" && !before.starts_with("I'") && !listed(before)
    };
    listed(bare[i]) && !after_name
}

/// Is word `i` a capital next to another capital the speech model wrote
/// ("VS Code", "Film Tool")? Then it is part of a name and keeps its capital.
fn in_a_name(bare: &[&str], i: usize) -> bool {
    let capital = |j: usize| {
        bare.get(j).is_some_and(|w| starts_upper(w) && *w != "I" && !w.starts_with("I'"))
    };
    capital(i) && ((i > 0 && capital(i - 1)) || capital(i + 1))
}

/// The likeliest mark after each word, but a sentence end only when the model
/// is sure of it (or half sure, and the speech model heard a new sentence
/// start right after), and a colon only when it is very sure.
fn decide_punct(chances: &[Chance], bare: &[&str], rules: &Rules) -> Vec<usize> {
    // The first of equal chances wins, as in Python's max().
    fn best_of(p: &[f32; 5], classes: &[usize]) -> usize {
        let mut best = classes[0];
        for &class in &classes[1..] {
            if p[class] > p[best] {
                best = class;
            }
        }
        best
    }
    chances
        .iter()
        .enumerate()
        .map(|(i, c)| {
            let p = &c.punct;
            let best = best_of(p, &[0, COMMA, FULL_STOP, QUESTION, COLON]);
            let ends = best == FULL_STOP || best == QUESTION;
            let end = p[FULL_STOP] + p[QUESTION];
            let sure_colon = best == COLON && p[COLON] >= rules.colon_at;
            let heard =
                heard_start(bare, chances, i + 1) && end >= rules.heard_stop_at && !sure_colon;
            if heard || (ends && end >= rules.stop_at) {
                if p[QUESTION] >= rules.question_at {
                    QUESTION
                } else {
                    FULL_STOP
                }
            } else if ends || (best == COLON && p[COLON] < rules.colon_at) {
                best_of(p, &[0, COMMA])
            } else {
                best
            }
        })
        .collect()
}

/// The surest breaks first, and none within `apart` words of one already
/// taken: the model is often sure a break is "about here" on two or three
/// words in a row. A break it is sure of, but not sure enough to call a list
/// item, starts a paragraph.
fn decide_breaks(chances: &[Chance], rules: &Rules) -> Vec<usize> {
    let n = chances.len();
    let apart = rules.apart.max(1);
    let mut breaks = vec![BREAK_NONE; n];
    let mut order: Vec<usize> = (1..n).collect();
    order.sort_by(|&a, &b| chances[a].brk[0].total_cmp(&chances[b].brk[0]));
    for i in order {
        let [none, paragraph, item] = chances[i].brk;
        if 1.0 - none < rules.threshold {
            break;
        }
        let from = (i + 1).saturating_sub(apart);
        let to = (i + apart).min(n);
        if breaks[from..to].iter().any(|&b| b != BREAK_NONE) {
            continue;
        }
        breaks[i] = if item > paragraph && item >= rules.item_threshold {
            BREAK_ITEM
        } else {
            BREAK_PARAGRAPH
        };
    }
    breaks
}

/// Takes back the breaks that read badly: a "list" of one or two items, a
/// paragraph break right after a colon, and paragraphs of a few words.
fn tidy_breaks(mut breaks: Vec<usize>, punct: &[usize], rules: &Rules) -> Vec<usize> {
    let n = breaks.len();
    let marks: Vec<usize> = (0..n).filter(|&i| breaks[i] != BREAK_NONE).collect();
    // The item breaks of the list being read.
    let mut run: Vec<usize> = Vec::new();
    for mark in marks.iter().map(|&i| Some(i)).chain(std::iter::once(None)) {
        if let Some(i) = mark {
            if breaks[i] == BREAK_ITEM {
                run.push(i);
                continue;
            }
        }
        if run.len() < rules.min_items {
            for &j in &run {
                breaks[j] = BREAK_PARAGRAPH;
            }
        }
        run.clear();
    }
    for &i in &marks {
        // "do this:" belongs with what follows.
        if breaks[i] == BREAK_PARAGRAPH && punct[i - 1] == COLON {
            breaks[i] = BREAK_NONE;
        }
    }
    // Join the shortest short paragraph to a neighbour, until none is short.
    loop {
        let mut edges: Vec<usize> = vec![0];
        edges.extend((0..n).filter(|&i| breaks[i] != BREAK_NONE));
        edges.push(n);
        let mut order: Vec<usize> = (0..edges.len() - 1).collect();
        order.sort_by_key(|&k| edges[k + 1] - edges[k]);
        let mut drop = None;
        for k in order {
            let (start, end) = (edges[k], edges[k + 1]);
            if end - start >= rules.min_paragraph {
                break;
            }
            if k > 0 && breaks[start] == BREAK_ITEM {
                // A list item may be short.
                continue;
            }
            if end < n && breaks[end] == BREAK_PARAGRAPH {
                // Join the paragraph after it.
                drop = Some(end);
            } else if k > 0
                && breaks[start] == BREAK_PARAGRAPH
                && (k == 1 || breaks[edges[k - 1]] != BREAK_ITEM)
            {
                // Or the one before, unless that break closes a list.
                drop = Some(start);
            }
            if drop.is_some() {
                break;
            }
        }
        match drop {
            Some(i) => breaks[i] = BREAK_NONE,
            None => return breaks,
        }
    }
}

fn with_first(bare: &str, upper: bool) -> String {
    let mut chars = bare.chars();
    match chars.next() {
        Some(first) if upper => first.to_ascii_uppercase().to_string() + chars.as_str(),
        Some(first) => first.to_ascii_lowercase().to_string() + chars.as_str(),
        None => String::new(),
    }
}

/// `words` as the speech model wrote them, one `Chance` each. Returns the text
/// with `//` and `*` markers, for `apply_layout_markers` to lay out.
pub fn mark(words: &[&str], chances: &[Chance], rules: &Rules) -> String {
    let n = words.len();
    if n == 0 || chances.len() != n {
        return words.join(" ");
    }
    let bare: Vec<&str> = words.iter().map(|w| split_word(w).0).collect();
    let mut punct = decide_punct(chances, &bare, rules);
    let breaks = tidy_breaks(decide_breaks(chances, rules), &punct, rules);
    // What the word sits in: a paragraph or an item.
    let mut block = BREAK_PARAGRAPH;
    for i in 0..n {
        if breaks[i] != BREAK_NONE {
            block = breaks[i];
        }
        // The end of the text ends a paragraph too.
        let next = if i + 1 < n { breaks[i + 1] } else { BREAK_PARAGRAPH };
        let weak = punct[i] == 0 || punct[i] == COMMA;
        if next == BREAK_PARAGRAPH && weak && (i + 1 < n || n >= 3) {
            punct[i] = FULL_STOP;
        } else if next == BREAK_ITEM && weak && block != BREAK_ITEM && i >= 1 {
            // "My list:" before the first item.
            punct[i] = COLON;
        }
    }
    let mut out: Vec<String> = Vec::with_capacity(n + 8);
    for i in 0..n {
        let mut word = bare[i].to_string();
        if may_change_case(bare[i]) {
            let starts = i == 0
                || breaks[i] != BREAK_NONE
                || punct[i - 1] == FULL_STOP
                || punct[i - 1] == QUESTION;
            let [lower, upper] = chances[i].case;
            if starts {
                word = with_first(bare[i], true);
            } else if never_a_name(&bare, i) {
                word = with_first(bare[i], false);
            } else if upper >= 0.5 {
                word = with_first(bare[i], true);
            } else if lower >= rules.lower_at && !in_a_name(&bare, i) {
                word = with_first(bare[i], false);
            }
        }
        match breaks[i] {
            BREAK_PARAGRAPH => out.push("//".to_string()),
            BREAK_ITEM => out.push("*".to_string()),
            _ => {}
        }
        // "p.m." already carries its full stop.
        if !(punct[i] == FULL_STOP && word.ends_with('.')) {
            word.push_str(PUNCT[punct[i]]);
        }
        out.push(word);
    }
    out.join(" ")
}

#[cfg(test)]
mod tests {
    use super::*;

    fn chance(brk: usize, punct: usize, upper: bool) -> Chance {
        let mut c = Chance { brk: [0.0; 3], punct: [0.0; 5], case: [0.0; 2] };
        c.brk[brk] = 1.0;
        c.punct[punct] = 1.0;
        c.case[usize::from(upper)] = 1.0;
        c
    }

    fn plain(count: usize) -> Vec<Chance> {
        vec![chance(0, 0, false); count]
    }

    const RULES: Rules = Rules {
        threshold: 0.5,
        item_threshold: 0.5,
        apart: 2,
        min_items: 3,
        min_paragraph: 3,
        stop_at: 0.6,
        heard_stop_at: 0.2,
        question_at: 0.7,
        colon_at: 0.9,
        lower_at: 0.8,
        drop_at: None,
        short_drop_at: None,
    };

    #[test]
    fn splits_trailing_punctuation_only() {
        assert_eq!(split_word("video."), ("video", FULL_STOP));
        assert_eq!(split_word("cloud.md"), ("cloud.md", 0));
        assert_eq!(split_word("why?!"), ("why", FULL_STOP));
        assert_eq!(split_word("..."), ("...", 0));
        assert_eq!(split_word("p.m."), ("p.m.", 0));
        assert_eq!(split_word("p.m.,"), ("p.m.", COMMA));
        assert_eq!(split_word("wait..."), ("wait", FULL_STOP));
        assert_eq!(split_word("rules.rs."), ("rules.rs", FULL_STOP));
        assert_eq!(split_word("U.S.A."), ("U.S.A.", 0));
    }

    #[test]
    fn two_short_paragraphs_join_each_other() {
        // Breaks at 10 and 13 of 16 words, paragraphs of 6 at least: the two
        // short ones join into one, and the break at 10 stays.
        let rules = Rules { min_paragraph: 6, ..RULES };
        let words = ["w"; 16];
        let mut chances = plain(16);
        chances[10] = chance(BREAK_PARAGRAPH, 0, false);
        chances[13] = chance(BREAK_PARAGRAPH, 0, false);
        let marked = mark(&words, &chances, &rules);
        assert_eq!(marked.matches("//").count(), 1);
        assert_eq!(marked.split(" // ").next().unwrap().split(' ').count(), 10);
    }

    #[test]
    fn a_heard_sentence_start_lowers_the_bar_but_not_inside_a_name() {
        // The speech model wrote "The" with a capital: a half-sure end is enough.
        let words = ["do", "it", "The", "rest", "is", "VS", "Code", "stuff"];
        let mut chances = plain(words.len());
        chances[1].punct = [0.7, 0.0, 0.3, 0.0, 0.0];
        chances[5].punct = [0.7, 0.0, 0.3, 0.0, 0.0]; // before "Code": part of a name, no full stop
        assert_eq!(mark(&words, &chances, &RULES), "Do it. The rest is VS Code stuff.");
    }

    #[test]
    fn a_stray_capital_on_a_common_word_goes_unless_it_is_inside_a_title() {
        // "Call" cannot be a name: no sentence end before it, so it loses the
        // capital. "Of" follows a capital, so the title keeps it.
        let words = ["then", "Call", "Codex", "about", "Lord", "Of", "Rings"];
        let mut chances = plain(words.len());
        for c in &mut chances {
            c.case = [0.0, 1.0]; // the model would keep every capital
        }
        assert_eq!(mark(&words, &chances, &RULES), "Then call Codex About Lord Of Rings.");
        // Two stray capitals in a row are no title.
        let words = ["nine", "And", "After", "that", "go"];
        let mut chances = plain(words.len());
        for c in &mut chances {
            c.case = [0.0, 1.0];
        }
        assert_eq!(mark(&words, &chances, &RULES), "Nine and after that go.");
    }

    #[test]
    fn writes_sentences_paragraphs_and_a_list() {
        let words = [
            "buy", "these", "red", "Bananas,", "oat", "milk", "dark", "chocolate", "then", "call",
            "GitHub", "ok",
        ];
        let mut chances = plain(words.len());
        chances[2] = chance(BREAK_ITEM, 0, false);
        chances[4] = chance(BREAK_ITEM, 0, false);
        chances[6] = chance(BREAK_ITEM, 0, false);
        chances[8] = chance(BREAK_PARAGRAPH, 0, false);
        chances[10] = chance(0, FULL_STOP, false);
        chances[11] = chance(0, 0, true);
        assert_eq!(
            mark(&words, &chances, &RULES),
            "Buy these: * Red bananas * Oat milk * Dark chocolate. // Then call GitHub. Ok."
        );
    }

    #[test]
    fn a_short_list_becomes_paragraphs_and_short_paragraphs_join() {
        // Two items are no list. The first follows a colon, so it joins the
        // lead-in; the second starts a paragraph of three words, which stays.
        let words = ["do", "this", "one", "two", "three", "four", "five", "six"];
        let mut chances = plain(words.len());
        chances[1] = chance(0, COLON, false);
        chances[2] = chance(BREAK_ITEM, 0, false);
        chances[5] = chance(BREAK_ITEM, 0, false);
        assert_eq!(mark(&words, &chances, &RULES), "Do this: one two three. // Four five six.");
        // A two-word paragraph joins the one before it.
        let mut chances = plain(words.len());
        chances[6] = chance(BREAK_PARAGRAPH, 0, false);
        assert_eq!(mark(&words, &chances, &RULES), "Do this one two three four five six.");
    }

    #[test]
    fn a_sentence_end_needs_a_sure_model() {
        let words = ["is", "it", "done", "yes", "p.m.", "ok"];
        let mut chances = plain(words.len());
        chances[2].punct = [0.1, 0.0, 0.1, 0.8, 0.0]; // a sure question
        chances[3].punct = [0.3, 0.2, 0.4, 0.1, 0.0]; // an unsure end: stays open
        chances[4].punct = [0.0, 0.0, 1.0, 0.0, 0.0]; // no second full stop
        assert_eq!(mark(&words, &chances, &RULES), "Is it done? Yes p.m. Ok.");
    }

    #[test]
    fn keeps_breaks_apart_and_names_capital() {
        let mut second = chance(BREAK_PARAGRAPH, 0, false);
        second.brk = [0.2, 0.8, 0.0];
        let mut third = chance(BREAK_PARAGRAPH, 0, false);
        third.brk = [0.1, 0.9, 0.0];
        let mut unsure = chance(0, 0, false);
        unsure.case = [0.6, 0.4];
        let words = ["one", "two", "three", "four", "five", "six", "Claude"];
        let mut chances = plain(words.len());
        chances[2] = second;
        chances[3] = third;
        chances[6] = unsure;
        assert_eq!(mark(&words, &chances, &RULES), "One two three. // Four five six Claude.");
    }
}
