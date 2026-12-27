//! Home's Games on TV: the MATCH-FINDER feed joined to the playlist's
//! channels, so a game is one click from playing.

use super::*;
use crate::games::{self, Game};
use crate::{GameCard, GameChannel};
use chrono::{Local, Timelike};
use std::time::Instant;

/// The feed is published every 4 hours.
const REFRESH: Duration = Duration::from_secs(2 * 3600);
/// After a failed download.
const RETRY: Duration = Duration::from_secs(10 * 60);

#[derive(Default)]
pub(super) struct Games {
    list: Vec<Game>,
    next_fetch: Option<Instant>,
    /// The minute the cards were last drawn for.
    shown_minute: Option<u32>,
}

impl App {
    /// Shows the games saved last time, then downloads fresh ones.
    pub(super) fn start_games(&self) {
        if let Some(list) = config::load_games().and_then(|json| games::parse(&json).ok()) {
            self.games.borrow_mut().list = list;
        }
        self.show_games();
        self.fetch_games();
    }

    /// Now and then: ended games leave Home, and the feed is read again.
    pub(super) fn tick_games(&self) {
        let (due, stale) = {
            let g = self.games.borrow();
            (g.next_fetch.is_none_or(|t| Instant::now() >= t), g.shown_minute != Some(Local::now().minute()))
        };
        if due {
            self.fetch_games();
        }
        if stale && self.ui().is_some_and(|ui| ui.get_page() == Page::Home) {
            self.show_games();
        }
    }

    fn fetch_games(&self) {
        self.games.borrow_mut().next_fetch = Some(Instant::now() + REFRESH);
        std::thread::spawn(|| {
            let result = crate::net::read_text(games::FEED_URL).and_then(|json| {
                let list = games::parse(&json)?;
                config::save_games(&json);
                Ok(list)
            });
            post(move |app| match result {
                Ok(list) => {
                    log::info!("{} games in the TV feed", list.len());
                    app.games.borrow_mut().list = list;
                    app.show_games();
                }
                Err(e) => {
                    // The games already on Home stay.
                    log::warn!("could not read the games feed: {e}");
                    app.games.borrow_mut().next_fetch = Some(Instant::now() + RETRY);
                }
            });
        });
    }

    /// Rebuilds the cards for the current time and playlist.
    pub(super) fn show_games(&self) {
        let Some(ui) = self.ui() else { return };
        let now = Local::now();
        let lib = self.library.borrow().clone();
        let mut found: HashMap<String, i32> = HashMap::new();
        let mut state = self.games.borrow_mut();
        state.shown_minute = Some(now.minute());
        let relevant: Vec<&Game> = state.list.iter().filter(|g| g.relevant(now)).collect();
        let cards: Vec<GameCard> = relevant
            .iter()
            .map(|g| {
                let channels: Vec<GameChannel> = g
                    .channels
                    .iter()
                    .map(|name| {
                        let id = *found.entry(name.clone()).or_insert_with(|| lib.channel_named(name, games::COUNTRY).map_or(-1, |i| i as i32));
                        GameChannel { name: name.as_str().into(), id }
                    })
                    .collect();
                GameCard {
                    home: g.home.as_str().into(),
                    away: g.away.as_str().into(),
                    competition: g.competition.as_str().into(),
                    day: games::day_label(g.start.date_naive(), now.date_naive()).into(),
                    time: g.start.format("%H:%M").to_string().into(),
                    on_now: g.on_now(now),
                    watch_id: channels.iter().map(|c| c.id).find(|&id| id >= 0).unwrap_or(-1),
                    channels: ModelRc::new(VecModel::from(channels)),
                }
            })
            .collect();
        ui.set_home_games_broadcast(relevant.iter().any(|g| g.broadcast_time));
        self.home_games.set_vec(cards);
    }
}
