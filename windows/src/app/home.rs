//! The Home screen: a greeting, the channels watched lately and favorites.

use super::*;
use chrono::{Local, Timelike};

/// Tiles in the "Watch again" row; the grid shows as many as fit.
const HOME_RECENT: usize = 12;
/// Favorites on Home before "See all".
const HOME_FAVORITES: usize = 24;

impl App {
    pub(super) fn refresh_home(&self) {
        let Some(ui) = self.ui() else { return };
        let lib = self.library.borrow().clone();
        let (recent, favorites) = {
            let favs = self.favorites.borrow();
            let c = self.config.borrow();
            let mut recent = lib.filter(library::RECENT, "", &favs, &c.recent);
            recent.truncate(HOME_RECENT);
            let mut favorites = lib.filter(library::FAVORITES, "", &favs, &c.recent);
            favorites.truncate(HOME_FAVORITES);
            (recent, favorites)
        };
        self.home_recent.set(lib.clone(), recent);
        self.home_favorites.set(lib, favorites);
        self.update_greeting(&ui);
        self.show_games();
        self.refresh_shelves(false);
    }

    /// Marks the playing channel in the list and on Home's tiles.
    pub(super) fn mark_playing(&self, channel: i32) {
        for m in [&self.model, &self.home_recent, &self.home_favorites] {
            m.set_playing(channel);
        }
    }

    pub(super) fn update_greeting(&self, ui: &AppWindow) {
        let now = Local::now();
        ui.set_greeting(greeting(now.hour()).into());
        ui.set_today(now.format("%A, %-d %B").to_string().into());
    }

    pub(super) fn page_changed(&self, page: Page) {
        match page {
            Page::Home => {
                self.shelves.borrow_mut().pending = None;
                self.refresh_home();
                self.refresh_resume();
            }
            Page::Movies => self.show_catalogue(crate::vod::Kind::Movies),
            Page::Series => self.show_catalogue(crate::vod::Kind::Series),
            Page::Live | Page::Player => {}
        }
    }
}

fn greeting(hour: u32) -> &'static str {
    match hour {
        5..=11 => "Good morning",
        12..=17 => "Good afternoon",
        _ => "Good evening",
    }
}

#[cfg(test)]
mod tests {
    #[test]
    fn greeting_by_hour() {
        assert_eq!(super::greeting(4), "Good evening");
        assert_eq!(super::greeting(9), "Good morning");
        assert_eq!(super::greeting(14), "Good afternoon");
        assert_eq!(super::greeting(21), "Good evening");
    }
}
