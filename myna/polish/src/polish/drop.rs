//! Leaving out false starts: "take the character sheets and, take the character sheets and location
//! references" -> "take the character sheets and location references".
//!
//! A polish model with 12 outputs also gives, for every word, the chance that the speaker abandoned it.
//! A run of such words is left out only when its shape proves a restart: lined up by up to 3 words on
//! either side, the words right after it start the same way as the run (two words, or one longer than
//! three letters) or at least half its words (a rephrase), and it holds no negation the restart does
//! not repeat ("can you repeat this, like, not repeat this, but use" is meant). Runs that only carry a cue such as "sorry" stay: without the restart shape, where the slip
//! starts is a guess. The same check as OwnVoice's scripts/v5_dropguard.py (keep the two in step).
//! Never left out: an intensifier said twice or anything said three times ("really, really", "no, no, no"),
//! a name only the dropped words carry, unless a cue such as "sorry" makes it a correction.
//! Measured 2026-12-12 (polish-4, drop_at 0.95, short_drop_at 0.5): 17 of 61 held-out restarts and 25 of 51
//! held-out doubled-word stumbles left out, 0 of 2,966 words of 67 ordinary dictations dropped, 0 of 300
//! planted emphasis repeats lost.

const NEGATIONS: [&str; 12] = [
    "not", "no", "never", "don't", "dont", "doesn't", "didn't", "isn't", "can't", "won't", "nothing", "without",
];

/// Said twice on purpose ("really, really", "very, very precise", "no, no, keep it"): never left out.
const INTENSIFIERS: [&str; 19] = [
    "very", "really", "so", "much", "too", "way", "far", "more", "again", "no", "yes", "okay", "ok", "bye", "ha", "hey",
    "please", "super", "nah",
];

/// A short exact repeat that is emphasis: an intensifier said twice, or anything said three times or more.
fn emphasis(w: &[String], s: usize, e: usize) -> bool {
    let x = &w[s];
    // "much, much, much": a run of copies of one word that the next word says again.
    if w[s..e].iter().all(|y| y == x) && e < w.len() && w[e] == *x {
        let copies = e - s + 1 + usize::from(s > 0 && w[s - 1] == *x) + usize::from(e + 1 < w.len() && w[e + 1] == *x);
        return INTENSIFIERS.contains(&x.as_str()) || copies >= 3;
    }
    let n = e - s;
    let same = |a: usize| a + n <= w.len() && w[a..a + n] == w[s..e];
    if n > 2 || !same(e) {
        return false;
    }
    INTENSIFIERS.contains(&w[s].as_str()) || same(e + n) || (s >= n && same(s - n))
}

/// A run of one or two words that the very next words say again exactly ("to to", "in the in the").
fn short_repeat(w: &[String], s: usize, e: usize) -> bool {
    let n = e - s;
    n <= 2 && e + n <= w.len() && w[s..e] == w[e..e + n]
}

fn bare(word: &str) -> String {
    word.chars()
        .filter(|c| c.is_ascii_alphanumeric() || *c == '\'')
        .flat_map(char::to_lowercase)
        .collect()
}

/// Do the words from `e` on restart `s..e`: the same first two words (or one longer than three letters),
/// or a rephrase: the same first word and at least half the run's words in what follows ("if it doesn't
/// work for you, if that one doesn't work for you").
fn restart_at(w: &[String], s: usize, e: usize) -> bool {
    let mut k = 0;
    while k < e - s && e + k < w.len() && w[s + k] == w[e + k] {
        k += 1;
    }
    // One short word said again at once ("to to connect", "it it can") counts too.
    if k >= 2 || (k == 1 && (w[s].len() > 3 || e - s == 1)) {
        return true;
    }
    if k == 1 && e - s >= 3 {
        let after = &w[e..w.len().min(e + (e - s) + 3)];
        let mut run: Vec<&String> = w[s..e].iter().collect();
        run.sort();
        run.dedup();
        let shared = run.iter().filter(|x| after.contains(x)).count();
        return 2 * shared >= run.len();
    }
    false
}

/// Correction cues: with one in the run, a name in it was the slip ("full English sorry full Hindi").
const CUES: [&str; 14] = [
    "sorry", "i mean", "i meant", "no wait", "wait no", "scratch that", "actually", "not that", "no sorry", "no no",
    "sorry i meant", "or rather", "no actually", "actually no",
];

/// Which words to keep, given each word's chance of being abandoned. `short_at`: the lower chance that is
/// enough for one or two words said again at once ("I I want", "in the in the image"), whose shape proves
/// itself; `emphasis` still keeps the meant ones.
pub fn keep(words: &[&str], drop: &[f32], at: f32, short_at: Option<f32>) -> Vec<bool> {
    let n = words.len();
    let w: Vec<String> = words.iter().map(|x| bare(x)).collect();
    let mut keep = vec![true; n];
    let mut drop: Vec<f32> = (0..n).map(|i| drop.get(i).copied().unwrap_or(0.)).collect();
    if let Some(short_at) = short_at {
        for i in 0..n {
            for len in [2, 1] {
                if i + 2 * len <= n
                    && w[i..i + len].iter().all(|x| !x.is_empty())
                    && w[i..i + len] == w[i + len..i + 2 * len]
                    && drop[i..i + len].iter().cloned().fold(0., f32::max) >= short_at
                {
                    drop[i..i + len].fill(1.0);
                    break;
                }
            }
        }
    }
    let mut shifts: Vec<(isize, isize)> = (-3..=3).flat_map(|a| (-1..=3).map(move |b| (a, b))).collect();
    shifts.sort_by_key(|(a, b)| a.abs() + b.abs());
    let mut i = 0;
    while i < n {
        if drop[i] < at {
            i += 1;
            continue;
        }
        let mut j = i;
        while j < n && drop[j] >= at {
            j += 1;
        }
        let pick = shifts.iter().find_map(|&(da, db)| {
            let s = i as isize + da;
            let e = j as isize + db;
            if s < 0 || s >= e || e as usize >= n {
                return None;
            }
            let (s, e) = (s as usize, e as usize);
            // A short exact repeat is taken only where the model marked it: shifting onto one pulls in meant words.
            let shifted = (da, db) != (0, 0);
            // At least a third of what goes must be what the model marked: a far shift lands on a different,
            // meant phrase ("my image playbook now, the updated image playbook" lost "updated").
            let overlap = j.min(e) as isize - i.max(s) as isize;
            let marked = 3 * overlap >= (e - s) as isize;
            (marked && !(shifted && short_repeat(&w, s, e)) && restart_at(&w, s, e)).then_some((s, e))
        });
        if let Some((s, e)) = pick.filter(|&(s, e)| !emphasis(&w, s, e)) {
            let after = &w[e..n.min(e + (e - s) + 3)];
            // A negation the restart does not say again would change the meaning.
            let negation = w[s..e].iter().any(|x| NEGATIONS.contains(&x.as_str()) && !after.contains(x));
            // A name only the dropped words carry is a second item, not a slip ("Acme's revenue and customers,
            // and also Globex's revenue and customers" keeps Globex), unless a cue makes it a correction.
            let said = w[s..e].join(" ");
            let cue = CUES.iter().any(|c| {
                if c.contains(' ') { said.contains(c) } else { w[s..e].iter().any(|x| x == c) }
            });
            let name = (s..e).any(|k| {
                k > 0
                    && words[k].chars().next().is_some_and(char::is_uppercase)
                    && !words[k - 1].ends_with(['.', '?', '!'])
                    && !after.contains(&w[k])
            });
            if !negation && (cue || !name) {
                for k in &mut keep[s..e] {
                    *k = false;
                }
            }
        }
        i = j;
    }
    keep
}

#[cfg(test)]
mod tests {
    use super::*;

    fn run(text: &str, marked: &[usize]) -> String {
        let words: Vec<&str> = text.split_whitespace().collect();
        let drop: Vec<f32> = (0..words.len()).map(|i| if marked.contains(&i) { 0.99 } else { 0.01 }).collect();
        let keep = keep(&words, &drop, 0.95, Some(0.5));
        words.iter().zip(keep).filter(|(_, k)| *k).map(|(w, _)| *w).collect::<Vec<_>>().join(" ")
    }

    #[test]
    fn a_restart_goes() {
        assert_eq!(
            run("Take the character sheets and take the character sheets and location references", &[0, 1, 2, 3]),
            "take the character sheets and location references"
        );
        assert_eq!(
            run("If it doesn't work for you, if that one doesn't work for you, you can use this one.", &[0, 1, 2, 3, 4]),
            "if that one doesn't work for you, you can use this one."
        );
        // Marked one word off: lined up on the repeat.
        assert_eq!(
            run("Get me all of the storyboard all of the final storyboard sheets", &[3, 4, 5]),
            "Get me all of the final storyboard sheets"
        );
    }

    #[test]
    fn what_is_not_a_restart_stays() {
        let text = "fallback to the other Claude Code sorry Codex account and if";
        assert_eq!(run(text, &[5, 6]), text);
        let text = "can you repeat this, like, not repeat this, but can you use";
        assert_eq!(run(text, &[3, 4, 5, 6]), text);
        let text = "keep the logo and keep the title";
        assert_eq!(run(text, &[]), text);
    }

    #[test]
    fn a_short_stumble_goes() {
        assert_eq!(run("and I want to to connect with my account", &[3]), "and I want to connect with my account");
        assert_eq!(run("we sat in the in the car", &[2, 3]), "we sat in the car");
    }

    #[test]
    fn emphasis_stays() {
        let text = "it needs to be very, very precise";
        assert_eq!(run(text, &[4]), text);
        let text = "the haptics are really, really bad";
        assert_eq!(run(text, &[3]), text);
        let text = "no, no, no, keep it";
        assert_eq!(run(text, &[0, 1]), text);
        let text = "I want this, this, this one";
        assert_eq!(run(text, &[3]), text);
        let text = "and much, much, much also you would need it";
        assert_eq!(run(text, &[1, 2]), text);
    }

    #[test]
    fn a_second_name_stays() {
        let text = "details about Acme's revenue and customers, and also Globex's revenue and customers also how much";
        assert_eq!(run(text, &[3, 4, 5]), text);
        assert_eq!(run("use full English sorry full Hindi for it", &[1, 2, 3]), "use full Hindi for it");
    }
}
