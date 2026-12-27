//! Home's movie and series shelves: the newest titles of the playlist,
//! picked from its cached catalogues in the background. Only the few
//! titles shown stay in memory, never the catalogues.

use super::*;
use crate::vod::{Catalogue, Kind};
use super::vod::rating_label;
use crate::Poster;

/// Posters on each shelf; the row shows as many as fit.
const SHELF_TITLES: usize = 12;

struct ShelfItem {
    id: u64,
    name: String,
    poster: String,
    year: u16,
    rating: f32,
}

struct Shelf {
    items: Vec<ShelfItem>,
    /// The provider dates its titles, so these are the newest.
    dated: bool,
}

#[derive(Default)]
pub(super) struct Shelves {
    /// The playlist the shelves were picked from.
    source: Option<u64>,
    gen: u64,
    movies: Vec<u64>,
    series: Vec<u64>,
    /// A title picked on a shelf, opened once its catalogue is in memory.
    pub(super) pending: Option<(Kind, u64)>,
}

fn pick(cat: &Catalogue) -> Shelf {
    let dated = cat.titles.iter().any(|t| t.added > 0);
    let rows = cat.filter(None, "", dated);
    let items = rows
        .iter()
        .take(SHELF_TITLES)
        .map(|&i| {
            let t = &cat.titles[i as usize];
            ShelfItem { id: t.id, name: t.name.clone(), poster: t.poster.clone(), year: t.year, rating: t.rating }
        })
        .collect();
    Shelf { items, dated }
}

impl App {
    /// Picks the shelves again when the playlist is another one, or when
    /// `force` says its catalogues changed.
    pub(super) fn refresh_shelves(&self, force: bool) {
        let source = self.active_source_id();
        let gen = {
            let mut s = self.shelves.borrow_mut();
            if !force && s.source == source {
                return;
            }
            s.source = source;
            s.gen += 1;
            s.gen
        };
        let Some(source) = source else {
            self.show_shelf(Kind::Movies, Shelf { items: Vec::new(), dated: false });
            self.show_shelf(Kind::Series, Shelf { items: Vec::new(), dated: false });
            return;
        };
        let account = self.xtream_account(source);
        std::thread::spawn(move || {
            for kind in [Kind::Movies, Kind::Series] {
                // An Xtream playlist with nothing cached yet is fetched once,
                // as opening Movies would.
                let cat = match (config::load_catalogue(source, kind), &account) {
                    (Some((c, _)), _) => Some(c),
                    (None, Some(acc)) => acc.catalogue(kind).inspect(|c| config::save_catalogue(source, kind, c)).ok(),
                    (None, None) => None,
                };
                let shelf = cat.map(|c| pick(&c)).unwrap_or(Shelf { items: Vec::new(), dated: false });
                post(move |app| {
                    if app.shelves.borrow().gen == gen {
                        app.show_shelf(kind, shelf);
                    }
                });
            }
            post(|_| trim_memory());
        });
    }

    fn show_shelf(&self, kind: Kind, shelf: Shelf) {
        let Some(ui) = self.ui() else { return };
        let progress = match self.active_source_id() {
            Some(source) => self.watched_fractions(source, kind),
            None => HashMap::new(),
        };
        let posters: Vec<Poster> = shelf
            .items
            .iter()
            .enumerate()
            .map(|(i, t)| {
                let image = if t.poster.is_empty() { None } else { self.posters.get(&t.poster) };
                Poster {
                    id: i as i32,
                    title: t.name.as_str().into(),
                    year: if t.year > 0 { t.year.to_string().into() } else { SharedString::new() },
                    rating: rating_label(t.rating).into(),
                    has_image: image.is_some(),
                    image: image.unwrap_or_default(),
                    progress: progress.get(&t.id).copied().unwrap_or(-1.0),
                }
            })
            .collect();
        let ids: Vec<u64> = shelf.items.iter().map(|t| t.id).collect();
        let urls: Vec<String> = shelf.items.into_iter().map(|t| t.poster).collect();
        let model = match kind {
            Kind::Movies => {
                ui.set_home_movies_dated(shelf.dated);
                self.shelves.borrow_mut().movies = ids;
                &self.home_movies
            }
            Kind::Series => {
                ui.set_home_series_dated(shelf.dated);
                self.shelves.borrow_mut().series = ids;
                &self.home_series
            }
        };
        model.set_vec(posters);
        self.shelf_urls.borrow_mut()[kind as usize] = urls;
    }

    /// A poster on a shelf finished loading.
    pub(super) fn shelf_poster_loaded(&self, url: &str) {
        let urls = self.shelf_urls.borrow();
        for (kind, model) in [(0, &self.home_movies), (1, &self.home_series)] {
            for (row, u) in urls[kind].iter().enumerate() {
                if u == url {
                    if let (Some(mut p), Some(img)) = (model.row_data(row), self.posters.get(url)) {
                        p.image = img;
                        p.has_image = true;
                        model.set_row_data(row, p);
                    }
                }
            }
        }
    }

    /// A shelf poster was clicked; its page has just been switched to.
    pub(super) fn shelf_open(&self, series: bool, index: i32) {
        let kind = if series { Kind::Series } else { Kind::Movies };
        let id = {
            let s = self.shelves.borrow();
            let ids = if series { &s.series } else { &s.movies };
            match ids.get(index.max(0) as usize) {
                Some(id) => *id,
                None => return,
            }
        };
        self.shelves.borrow_mut().pending = Some((kind, id));
        self.open_pending_title();
    }

    /// Opens the title picked on a shelf, if its catalogue is in memory now.
    pub(super) fn open_pending_title(&self) {
        let Some((kind, id)) = self.shelves.borrow().pending else { return };
        let Some((_, k, cat)) = self.current_catalogue() else { return };
        if k != kind {
            return;
        }
        self.shelves.borrow_mut().pending = None;
        if let Some(index) = cat.titles.iter().position(|t| t.id == id) {
            self.open_title(index as i32);
        }
    }
}
