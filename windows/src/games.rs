//! Games on Portuguese TV, from the MATCH-FINDER feed: who plays, when the
//! broadcast starts and on which channels.

use chrono::{DateTime, Duration, Local, NaiveDate};
use serde::Deserialize;

/// Published every few hours by github.com/tiagofdias/MATCH-FINDER.
pub const FEED_URL: &str = "https://tiagofdias.github.io/MATCH-FINDER/matches.json";
/// The country whose channels the feed names.
pub const COUNTRY: &str = "PT";
/// How far ahead games are worth listing.
const DAYS_AHEAD: i64 = 7;

#[derive(Clone, Debug, PartialEq)]
pub struct Game {
    pub home: String,
    pub away: String,
    pub competition: String,
    pub start: DateTime<Local>,
    /// `start` is when the broadcast begins, not a confirmed kick-off.
    pub broadcast_time: bool,
    pub channels: Vec<String>,
    /// The feed gives no end, so this is how long the sport usually takes.
    length: Duration,
}

#[derive(Deserialize)]
struct Feed {
    groups: Vec<Day>,
}

#[derive(Deserialize)]
struct Day {
    /// Read one by one, so an odd entry doesn't cost the whole list.
    matches: Vec<serde_json::Value>,
}

#[derive(Deserialize)]
struct Entry {
    home_team: String,
    away_team: String,
    kickoff_time: String,
    channels: Vec<String>,
    #[serde(default)]
    time_basis: Option<String>,
    #[serde(default)]
    kickoff_verified: Option<bool>,
    #[serde(default)]
    classification_verified: Option<bool>,
    #[serde(default)]
    competition: Option<String>,
    #[serde(default)]
    sport: Option<String>,
    #[serde(default)]
    gender: Option<String>,
    #[serde(default)]
    squad: Option<String>,
}

/// The feed's games that MATCH-FINDER itself would show, earliest first.
pub fn parse(json: &str) -> Result<Vec<Game>, String> {
    let feed: Feed = serde_json::from_str(json).map_err(|e| e.to_string())?;
    let mut games: Vec<Game> = feed
        .groups
        .into_iter()
        .flat_map(|d| d.matches)
        .filter_map(|m| serde_json::from_value::<Entry>(m).ok())
        .filter_map(game)
        .collect();
    games.sort_by_key(|g| g.start);
    Ok(games)
}

fn game(e: Entry) -> Option<Game> {
    let broadcast_time = e.time_basis.as_deref() == Some("broadcast");
    let trusted = e.classification_verified == Some(true) && (broadcast_time || e.kickoff_verified == Some(true));
    if !trusted || e.channels.is_empty() || e.home_team.trim().is_empty() || e.away_team.trim().is_empty() {
        return None;
    }
    let start = DateTime::parse_from_rfc3339(&e.kickoff_time).ok()?.with_timezone(&Local);
    let sport = e.sport.unwrap_or_default();
    // "Basquetebol - NBA" is just "NBA" on a card.
    let competition = e.competition.unwrap_or_default();
    let mut competition = competition.split_once(" - ").map_or(competition.as_str(), |(_, name)| name).trim().to_string();
    if competition.is_empty() {
        competition = sport.clone();
    }
    if e.gender.as_deref() == Some("Feminino") && !competition.to_lowercase().contains("femin") {
        competition.push_str(" · Women");
    }
    if let Some(squad) = e.squad.filter(|s| !s.trim().is_empty()) {
        competition.push_str(" · ");
        competition.push_str(squad.trim());
    }
    let minutes = match sport.as_str() {
        "Futebol" | "Andebol" | "Futsal" | "Rugby" => 130,
        "Futebol Americano" => 210,
        _ => 165,
    };
    Some(Game {
        home: e.home_team.trim().to_string(),
        away: e.away_team.trim().to_string(),
        competition,
        start,
        broadcast_time,
        channels: e.channels,
        length: Duration::minutes(minutes),
    })
}

impl Game {
    pub fn on_now(&self, now: DateTime<Local>) -> bool {
        self.start <= now && now < self.start + self.length
    }

    /// Still on, or coming up in the next days.
    pub fn relevant(&self, now: DateTime<Local>) -> bool {
        now < self.start + self.length && self.start < now + Duration::days(DAYS_AHEAD)
    }
}

/// "Today", "Tomorrow", else "Fri 25 Dec".
pub fn day_label(day: NaiveDate, today: NaiveDate) -> String {
    match (day - today).num_days() {
        0 => "Today".into(),
        1 => "Tomorrow".into(),
        _ => day.format("%a %-d %b").to_string(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const FEED: &str = r#"{"groups":[{"date":"2026-12-22","matches":[
        {"home_team":"Sporting","away_team":"Estoril Praia","kickoff_time":"2026-12-22T20:33:00+00:00","time_basis":"broadcast",
         "kickoff_verified":false,"classification_verified":true,"channels":["SPORT TV 1"],"competition":"Liga Portugal","sport":"Futebol","gender":"Masculino","squad":null},
        {"home_team":"Gil Vicente","away_team":"Benfica","kickoff_time":"2026-12-22T14:57:00+00:00","time_basis":"broadcast",
         "classification_verified":true,"channels":["Benfica TV"],"competition":"Liga Next Gen","sport":"Futebol","squad":"Sub-23"},
        {"home_team":"Thunder","away_team":"Pistons","kickoff_time":"2026-12-23T01:00:00+00:00","kickoff_verified":true,
         "classification_verified":true,"channels":["SPORT TV 1"],"competition":"Basquetebol - NBA","sport":"Basquetebol"},
        {"home_team":"A","away_team":"B","kickoff_time":"2026-12-22T20:00:00+00:00","kickoff_verified":false,"classification_verified":true,"channels":["X"]},
        {"home_team":5}
    ]}]}"#;

    #[test]
    fn reads_the_feed() {
        let games = parse(FEED).unwrap();
        // The unverified and the malformed ones are left out; the rest sorted.
        let names: Vec<_> = games.iter().map(|g| (g.home.as_str(), g.competition.as_str(), g.broadcast_time)).collect();
        assert_eq!(names, [("Gil Vicente", "Liga Next Gen · Sub-23", true), ("Sporting", "Liga Portugal", true), ("Thunder", "NBA", false)]);
        assert!(parse("<html>").is_err());
    }

    #[test]
    fn on_now_and_relevant() {
        let g = &parse(FEED).unwrap()[1];
        let at = |min: i64| g.start + Duration::minutes(min);
        assert!(!g.on_now(at(-1)) && g.on_now(at(0)) && g.on_now(at(120)) && !g.on_now(at(130)));
        assert!(g.relevant(at(-60)) && g.relevant(at(100)) && !g.relevant(at(131)));
        assert!(!g.relevant(at(-60 * 24 * 8)));
    }

    #[test]
    fn days() {
        let d = |n| NaiveDate::from_ymd_opt(2026, 12, n).unwrap();
        assert_eq!(day_label(d(22), d(22)), "Today");
        assert_eq!(day_label(d(23), d(22)), "Tomorrow");
        assert_eq!(day_label(d(25), d(22)), "Fri 25 Dec");
    }
}
