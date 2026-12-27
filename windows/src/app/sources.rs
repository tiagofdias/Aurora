//! Playlists and their backup servers.

use super::*;

impl App {
    // ------------------------------------------------------------------
    // Playlists
    // ------------------------------------------------------------------

    pub(super) fn refresh_sources(&self) {
        let c = self.config.borrow();
        let rows: Vec<SourceRow> = c
            .sources
            .iter()
            .map(|s| SourceRow {
                id: s.id as i32,
                name: s.name.as_str().into(),
                detail: s.detail().into(),
                active: Some(s.id) == c.active_source,
                has_servers: s.origin().is_some(),
            })
            .collect();
        self.sources.set_vec(rows);
        if let Some(ui) = self.ui() {
            ui.set_has_sources(!c.sources.is_empty());
            ui.set_source_name(c.active().map(|s| s.name.clone()).unwrap_or_default().into());
        }
    }

    pub(super) fn set_loading(&self, text: Option<String>) {
        if let Some(ui) = self.ui() {
            ui.set_loading(text.is_some());
            ui.set_loading_text(text.unwrap_or_default().into());
        }
    }

    /// Shows the active playlist: from the cache at once if there is one,
    /// refreshing in the background when it is old.
    pub(super) fn open_active_source(&self) {
        let Some(source) = self.config.borrow().active().cloned() else {
            self.set_library(Library::default());
            return;
        };
        let gen = self.load_gen.get() + 1;
        self.load_gen.set(gen);
        self.set_loading(Some(format!("Loading {}", source.name)));
        let stale = config::now_unix() - source.updated_unix > REFRESH_AFTER_SECS;
        std::thread::spawn(move || {
            config::forget_channel_tests(source.id);
            let cached = config::load_channels(source.id);
            let have_cache = cached.is_some();
            if let Some(channels) = cached {
                let lib = Library::new(channels);
                post(move |app| {
                    if app.load_gen.get() == gen {
                        app.set_loading(None);
                        app.set_library(lib);
                    }
                });
            }
            if !have_cache || stale {
                post(move |app| {
                    if app.load_gen.get() == gen {
                        app.refresh_source(source.id, !have_cache);
                    }
                });
            }
        });
    }


    pub(super) fn refresh_source(&self, id: u64, loud: bool) {
        let Some(source) = self.config.borrow().sources.iter().find(|s| s.id == id).cloned() else { return };
        if loud {
            self.set_loading(Some(format!("Updating {}", source.name)));
        }
        std::thread::spawn(move || {
            let result = playlist::load(&source);
            if let Ok(ch) = &result {
                config::save_channels(source.id, ch);
            }
            post(move |app| {
                app.set_loading(None);
                match result {
                    Ok(channels) => {
                        let n = channels.len();
                        let is_active = {
                            let mut c = app.config.borrow_mut();
                            if let Some(s) = c.sources.iter_mut().find(|s| s.id == id) {
                                s.channel_count = n;
                                s.updated_unix = config::now_unix();
                            }
                            c.active_source == Some(id)
                        };
                        app.save();
                        app.refresh_sources();
                        if is_active {
                            app.set_library(Library::new(channels));
                        }
                        app.vod_source_updated(id);
                        if loud {
                            app.toast(format!("{} is up to date: {} channels", source.name, playlist::group_thousands(n)));
                        }
                    }
                    Err(e) => {
                        if loud {
                            app.toast(format!("Couldn't update {}. {e}", source.name));
                        } else {
                            log::warn!("background refresh failed: {e}");
                        }
                        app.vod_refresh_failed(id, &e);
                        app.check_servers(Some(id), 60);
                    }
                }
            });
        });
    }

    pub(super) fn add_source(&self, name: String, kind: SourceKind, backups: &str) {
        let Some(ui) = self.ui() else { return };
        if let SourceKind::Xtream { server, username, .. } = &kind {
            if server.len() < 10 || username.is_empty() {
                ui.set_add_error("Enter the server address and username from your provider.".into());
                return;
            }
        }
        ui.set_add_error(SharedString::new());
        ui.set_add_busy(true);
        let name = if name.trim().is_empty() {
            match &kind {
                SourceKind::M3u { location } => default_name(location),
                SourceKind::Xtream { server, .. } => playlist::host_of(server),
            }
        } else {
            name.trim().to_string()
        };
        let id = self.config.borrow_mut().allocate_id();
        let mut source = Source { id, name, kind, channel_count: 0, updated_unix: 0, backups: Vec::new(), health: Default::default() };
        let primary = source.origin();
        for b in parse_addresses(backups) {
            if Some(&b) != primary.as_ref() && !source.backups.contains(&b) {
                source.backups.push(b);
            }
        }
        std::thread::spawn(move || {
            let mut source = source;
            let mut result = playlist::load(&source);
            // The main address may be the one that's down: try the backups.
            if result.is_err() {
                for b in source.backups.clone() {
                    let mut other = source.clone();
                    other.switch_origin(&b);
                    if let Ok(ch) = playlist::load(&other) {
                        log::info!("{} didn't answer, added with {b}", source.origin().unwrap_or_default());
                        source = other;
                        result = Ok(ch);
                        break;
                    }
                }
            }
            if let Ok(ch) = &result {
                config::save_channels(source.id, ch);
            }
            post(move |app| {
                let Some(ui) = app.ui() else { return };
                ui.set_add_busy(false);
                match result {
                    Ok(channels) => {
                        source.channel_count = channels.len();
                        source.updated_unix = config::now_unix();
                        let msg = format!("Added {}: {} channels", source.name, playlist::group_thousands(channels.len()));
                        {
                            let mut c = app.config.borrow_mut();
                            c.active_source = Some(source.id);
                            c.sources.push(source);
                        }
                        app.save();
                        app.refresh_sources();
                        app.stop_playback();
                        ui.set_search(SharedString::new());
                        ui.set_selected_group(library::ALL);
                        app.set_library(Library::new(channels));
                        app.vod_source_changed();
                        ui.set_show_add(false);
                        ui.set_m3u_location(SharedString::new());
                        app.toast(msg);
                    }
                    Err(e) => ui.set_add_error(e.into()),
                }
            });
        });
    }

    // ------------------------------------------------------------------
    // Backup servers
    // ------------------------------------------------------------------

    /// Checks the addresses of one playlist (or all) in the background, at
    /// most once per `min_gap` seconds. 0 forces a check, even of a playlist
    /// with a single address (the Servers screen shows its state).
    pub(super) fn check_servers(&self, only: Option<u64>, min_gap: u64) {
        let sources: Vec<Source> = self
            .config
            .borrow()
            .sources
            .iter()
            .filter(|s| only.is_none_or(|id| s.id == id) && (s.origins().len() > 1 || min_gap == 0 && s.origin().is_some()))
            .cloned()
            .collect();
        for source in sources {
            {
                let mut checked = self.server_checked.borrow_mut();
                if let Some(t) = checked.get(&source.id) {
                    if t.elapsed() < Duration::from_secs(min_gap) {
                        continue;
                    }
                }
                checked.insert(source.id, std::time::Instant::now());
            }
            let id = source.id;
            if self.servers_source() == Some(id) {
                if let Some(ui) = self.ui() {
                    ui.set_servers_checking(true);
                }
            }
            std::thread::spawn(move || {
                let results = failover::check_all(&source);
                post(move |app| app.apply_server_checks(id, results));
            });
        }
    }

    pub(super) fn apply_server_checks(&self, id: u64, results: HashMap<String, Result<u32, String>>) {
        {
            let mut errors = self.server_errors.borrow_mut();
            for (o, r) in &results {
                match r {
                    Ok(ms) => {
                        log::info!("server {o}: ok in {ms} ms");
                        errors.remove(o);
                    }
                    Err(e) => {
                        log::info!("server {o}: {e}");
                        errors.insert(o.clone(), e.clone());
                    }
                }
            }
        }
        if self.servers_source() == Some(id) {
            if let Some(ui) = self.ui() {
                ui.set_servers_checking(false);
            }
        }
        let (outcome, from, name, is_active) = {
            let mut c = self.config.borrow_mut();
            let active = c.active_source;
            let Some(s) = c.sources.iter_mut().find(|s| s.id == id) else { return };
            let from = s.origin();
            let outcome = failover::apply(s, &results, config::now_unix());
            (outcome, from, s.name.clone(), active == Some(id))
        };
        if let (Some(to), Some(from)) = (outcome.switch_to.as_deref(), from.as_deref()) {
            log::info!("{name}: switching from {from} to {to}");
            self.rewrite_urls(id, from, to, is_active);
            self.toast(format!("{name}: {} stopped answering, now using {}", playlist::host_of(from), playlist::host_of(to)));
        }
        for d in &outcome.dropped {
            log::info!("{name}: removed {d}, which failed every check for 3 days");
        }
        self.save();
        self.refresh_sources();
        self.refresh_server_rows();
    }

    /// Moves everything that points at `from` over to `to`: channel links,
    /// the cache, favorites, recents and the resume point.
    pub(super) fn rewrite_urls(&self, id: u64, from: &str, to: &str, is_active: bool) {
        let swap = |u: &str| playlist::swap_origin(u, from, to).unwrap_or_else(|| u.to_string());
        {
            let mut c = self.config.borrow_mut();
            c.favorites = c.favorites.iter().map(|u| swap(u)).collect();
            c.recent = c.recent.iter().map(|u| swap(u)).collect();
            c.last_url = c.last_url.as_deref().map(swap);
            c.engine_for = c.engine_for.iter().map(|(u, k)| (swap(u), *k)).collect();
            *self.favorites.borrow_mut() = c.favorites.iter().cloned().collect();
        }
        let rewrite = {
            let (from, to) = (from.to_string(), to.to_string());
            move |mut channels: Vec<Channel>| {
                for ch in &mut channels {
                    if let Some(u) = playlist::swap_origin(&ch.url, &from, &to) {
                        ch.url = u;
                    }
                    if let Some(u) = playlist::swap_origin(&ch.logo, &from, &to) {
                        ch.logo = u;
                    }
                }
                channels
            }
        };
        if is_active {
            let channels = rewrite(self.library.borrow().channels.clone());
            config::save_channels(id, &channels);
            // The channel on air streams from the old address: reopen it on
            // the new one before that connection gives out.
            let moved = self
                .playing
                .get()
                .and_then(|i| self.library.borrow().channels.get(i as usize).map(|c| playlist::origin_of(&c.url).as_deref() == Some(from)))
                .unwrap_or(false);
            self.set_library(Library::new(channels));
            if let (true, Some(idx)) = (moved, self.playing.get()) {
                self.play(idx);
            }
        } else {
            std::thread::spawn(move || {
                if let Some(ch) = config::load_channels(id) {
                    config::save_channels(id, &rewrite(ch));
                }
            });
        }
    }

    pub(super) fn servers_source(&self) -> Option<u64> {
        self.ui().map(|ui| ui.get_servers_source()).filter(|id| *id >= 0).map(|id| id as u64)
    }

    pub(super) fn open_servers(&self, id: u64) {
        let Some(ui) = self.ui() else { return };
        let name = self.config.borrow().sources.iter().find(|s| s.id == id).map(|s| s.name.clone());
        let Some(name) = name else { return };
        ui.set_servers_playlist(name.into());
        ui.set_servers_error(SharedString::new());
        ui.set_servers_checking(false);
        ui.set_servers_source(id as i32);
        self.refresh_server_rows();
        self.check_servers(Some(id), 0);
    }

    /// Rebuilds the rows of the Servers screen, if it is open.
    pub(super) fn refresh_server_rows(&self) {
        let Some(id) = self.servers_source() else { return };
        let c = self.config.borrow();
        let Some(s) = c.sources.iter().find(|s| s.id == id) else { return };
        let now = config::now_unix();
        let errors = self.server_errors.borrow();
        let current = s.origin();
        let rows: Vec<ServerRow> = s
            .origins()
            .into_iter()
            .map(|o| {
                let h = s.health.get(&o);
                let (status, detail) = match h {
                    None => (0, "Not checked yet".to_string()),
                    Some(h) if h.ok => (1, format!("Answered in {} ms, {}", h.ms, ago(now - h.checked))),
                    Some(h) => {
                        let why = errors.get(&o).map(|e| format!(" ({})", short_error(e))).unwrap_or_default();
                        let since = if h.failing_since > 0 { now - h.failing_since } else { 0 };
                        let text = if since < 60 { "Not answering".to_string() } else { format!("Not answering for {}", span(since)) };
                        (2, format!("{text}{why}"))
                    }
                };
                ServerRow { in_use: Some(&o) == current.as_ref(), address: o.into(), status, detail: detail.into() }
            })
            .collect();
        self.servers.set_vec(rows);
    }

    /// Switches a playlist to one of its addresses by hand.
    pub(super) fn use_server(&self, to: &str) {
        let Some(id) = self.servers_source() else { return };
        let (from, is_active) = {
            let mut c = self.config.borrow_mut();
            let active = c.active_source == Some(id);
            let Some(s) = c.sources.iter_mut().find(|s| s.id == id) else { return };
            let from = s.origin();
            s.switch_origin(to);
            (from, active)
        };
        if let Some(from) = from {
            self.rewrite_urls(id, &from, to, is_active);
            self.toast(format!("Now using {}", playlist::host_of(to)));
        }
        self.save();
        self.refresh_sources();
        self.refresh_server_rows();
    }

    pub(super) fn remove_server(&self, address: &str) {
        let Some(id) = self.servers_source() else { return };
        {
            let mut c = self.config.borrow_mut();
            let Some(s) = c.sources.iter_mut().find(|s| s.id == id) else { return };
            s.backups.retain(|b| b != address);
            s.health.remove(address);
        }
        self.save();
        self.refresh_sources();
        self.refresh_server_rows();
    }

    pub(super) fn add_server(&self, text: &str) {
        let Some(id) = self.servers_source() else { return };
        let Some(ui) = self.ui() else { return };
        let added = parse_addresses(text);
        if added.is_empty() {
            ui.set_servers_error("Enter an address like http://backup.example:8080".into());
            return;
        }
        ui.set_servers_error(SharedString::new());
        {
            let mut c = self.config.borrow_mut();
            let Some(s) = c.sources.iter_mut().find(|s| s.id == id) else { return };
            let current = s.origin();
            for a in added {
                if Some(&a) != current.as_ref() && !s.backups.contains(&a) {
                    s.backups.push(a);
                }
            }
        }
        self.save();
        self.refresh_sources();
        self.refresh_server_rows();
        self.check_servers(Some(id), 0);
    }

    pub(super) fn select_source(&self, id: u64) {
        if self.config.borrow().active_source == Some(id) {
            return;
        }
        self.config.borrow_mut().active_source = Some(id);
        self.save();
        self.stop_playback();
        if let Some(ui) = self.ui() {
            ui.set_search(SharedString::new());
            ui.set_selected_group(library::ALL);
        }
        self.refresh_sources();
        self.set_library(Library::default());
        self.open_active_source();
        self.vod_source_changed();
    }

    pub(super) fn remove_source(&self, id: u64) {
        let (name, was_active) = {
            let mut c = self.config.borrow_mut();
            let name = c.sources.iter().find(|s| s.id == id).map(|s| s.name.clone()).unwrap_or_default();
            c.sources.retain(|s| s.id != id);
            let was_active = c.active_source == Some(id);
            if was_active {
                c.active_source = c.sources.first().map(|s| s.id);
            }
            (name, was_active)
        };
        config::delete_channels(id);
        self.config.borrow_mut().group_layout.remove(&id);
        self.save();
        self.refresh_sources();
        if was_active {
            self.stop_playback();
            self.set_library(Library::default());
            self.open_active_source();
            self.vod_source_changed();
        }
        self.toast(format!("Removed {name}"));
    }

    pub(super) fn browse(&self) {
        #[cfg(any(windows, target_os = "macos"))]
        {
            let file = rfd::FileDialog::new().set_title("Open a playlist").add_filter("Playlists", &["m3u", "m3u8", "txt"]).pick_file();
            if let (Some(path), Some(ui)) = (file, self.ui()) {
                ui.set_m3u_location(path.display().to_string().into());
            }
        }
    }
}
