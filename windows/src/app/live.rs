//! Live TV: favorites, the programme guide, the lists and the sidebar.

use super::*;

impl App {
    pub(super) fn toggle_favorite(&self, id: i32) {
        if id < 0 {
            return;
        }
        let lib = self.library.borrow().clone();
        let Some(ch) = lib.channels.get(id as usize) else { return };
        let added = {
            let mut favs = self.favorites.borrow_mut();
            // The star belongs to the channel, whichever version has it.
            let add = !lib.is_favorite(id as u32, &favs);
            if add {
                favs.insert(ch.url.clone());
            } else {
                for i in lib.same_channel(id as u32) {
                    favs.remove(&lib.channels[i as usize].url);
                }
            }
            add
        };
        self.model.channel_changed(id as u32);
        self.refresh_home();
        if let Some(ui) = self.ui() {
            if self.playing.get() == Some(id as u32) {
                ui.global::<Now>().set_favorite(added);
            }
            if ui.get_selected_group() == library::FAVORITES {
                self.apply_filter(None);
            }
        }
        self.update_counts();
        self.save();
        self.toast(if added { format!("Added {} to favorites", ch.name) } else { format!("Removed {} from favorites", ch.name) });
    }

    // ------------------------------------------------------------------
    // Programme guide (Xtream accounts)
    // ------------------------------------------------------------------

    pub(super) fn fetch_epg(&self, ch: &Channel) {
        *self.epg.borrow_mut() = None;
        self.update_epg_display();
        let Some(stream_id) = ch.stream_id else { return };
        let Some(SourceKind::Xtream { server, username, password }) = self.config.borrow().active().map(|s| s.kind.clone()) else {
            return;
        };
        let gen = self.play_gen.get();
        std::thread::spawn(move || {
            let items = xtream::Account::new(&server, &username, &password).short_epg(stream_id).unwrap_or_default();
            post(move |app| {
                if app.play_gen.get() == gen {
                    *app.epg.borrow_mut() = Some(Epg { stream_id, items });
                    app.update_epg_display();
                }
            });
        });
    }

    pub(super) fn update_epg_display(&self) {
        let Some(ui) = self.ui() else { return };
        let now_g = ui.global::<Now>();
        let epg = self.epg.borrow();
        let t = config::now_unix();
        let items: &[xtream::Programme] = epg.as_ref().map(|e| e.items.as_slice()).unwrap_or(&[]);
        let _ = epg.as_ref().map(|e| e.stream_id);
        let current = items.iter().position(|p| p.start <= t && t < p.end);
        match current {
            Some(i) => {
                let p = &items[i];
                now_g.set_has_epg(true);
                now_g.set_now_title(p.title.as_str().into());
                now_g.set_now_time(time_range(p.start, p.end).into());
                now_g.set_now_progress(((t - p.start) as f32 / (p.end - p.start).max(1) as f32).clamp(0.0, 1.0));
                if let Some(n) = items.get(i + 1) {
                    now_g.set_next_title(n.title.as_str().into());
                    now_g.set_next_time(time_range(n.start, n.end).into());
                } else {
                    now_g.set_next_title(SharedString::new());
                    now_g.set_next_time(SharedString::new());
                }
            }
            None => {
                now_g.set_has_epg(false);
                now_g.set_now_title(SharedString::new());
                now_g.set_next_title(SharedString::new());
            }
        }
    }

    // ------------------------------------------------------------------
    // Library and filtering
    // ------------------------------------------------------------------

    pub(super) fn set_library(&self, lib: Library) {
        let lib = Rc::new(lib);
        *self.library.borrow_mut() = lib.clone();
        {
            let c = self.config.borrow();
            lib.set_merge(c.merge_duplicates);
        }
        if let Some(layout) = self.active_layout() {
            lib.arrange(&layout.order, &layout.hidden);
        }
        self.checked_groups.borrow_mut().clear();
        self.refresh_groups();
        let Some(ui) = self.ui() else { return };
        let sel = ui.get_selected_group();
        if sel >= lib.groups.len() as i32 || lib.is_hidden(sel) || (sel <= library::REGION_BASE && lib.region_of_row(sel).is_none()) || (sel >= 0 && lib.regions_on()) {
            ui.set_selected_group(library::ALL);
        }
        // Keep playing across a refresh if the channel still exists.
        let playing_url = self.playing.get().and_then(|_| self.config.borrow().last_url.clone());
        let new_playing = playing_url.as_deref().and_then(|u| lib.index_of(u));
        if self.playing.get().is_some() && new_playing.is_none() {
            self.stop_playback();
        }
        self.playing.set(new_playing);
        self.mark_playing(new_playing.map(|i| i as i32).unwrap_or(-1));
        ui.global::<Now>().set_playing_id(new_playing.map(|i| i as i32).unwrap_or(-1));
        self.apply_filter(None);
        self.update_counts();
        self.refresh_home();
    }

    // ------------------------------------------------------------------
    // Sidebar categories: order and hiding, saved per playlist
    // ------------------------------------------------------------------

    pub(super) fn active_layout(&self) -> Option<config::GroupLayout> {
        let c = self.config.borrow();
        c.active_source.and_then(|id| c.group_layout.get(&id).cloned())
    }

    /// Changes the active playlist's layout, saves it and redraws the sidebar.
    pub(super) fn edit_layout(&self, refilter: bool, f: impl FnOnce(&mut config::GroupLayout, &Library)) {
        let lib = self.library.borrow().clone();
        let layout = {
            let mut c = self.config.borrow_mut();
            let Some(id) = c.active_source else { return };
            let layout = c.group_layout.entry(id).or_default();
            f(layout, &lib);
            // Forget names this playlist no longer has.
            let known: HashSet<&str> = lib.groups.iter().map(|g| g.0.as_str()).collect();
            layout.order.retain(|n| known.contains(n.as_str()));
            layout.hidden.retain(|n| known.contains(n.as_str()));
            let layout = layout.clone();
            if layout.order.is_empty() && layout.hidden.is_empty() {
                c.group_layout.remove(&id);
            }
            layout
        };
        lib.arrange(&layout.order, &layout.hidden);
        self.save();
        self.refresh_groups();
        if !refilter {
            return;
        }
        if let Some(ui) = self.ui() {
            if lib.is_hidden(ui.get_selected_group()) {
                self.apply_filter(Some(library::ALL));
            } else {
                self.apply_filter(None);
            }
        }
    }

    /// The categories the sidebar shows: all visible ones, or those matching
    /// the edit mode's search.
    pub(super) fn shown_group_rows(&self) -> Vec<GroupRow> {
        let lib = self.library.borrow().clone();
        let filter = self.group_filter.borrow();
        let rows = lib.group_rows(&self.checked_groups.borrow());
        if filter.is_empty() {
            return rows;
        }
        let words: Vec<&str> = filter.split_whitespace().collect();
        let matches = |r: &GroupRow| {
            let name = r.name.to_lowercase();
            words.iter().all(|w| name.contains(w))
        };
        rows.into_iter().filter(matches).collect()
    }


    /// Sets the tick of every shown category from its current tick.
    pub(super) fn select_shown_groups(&self, f: impl Fn(bool) -> bool) {
        let rows = self.shown_group_rows();
        {
            let mut checked = self.checked_groups.borrow_mut();
            let lib = self.library.borrow().clone();
            for r in rows {
                for g in lib.row_groups(r.id) {
                    if f(r.checked) {
                        checked.insert(g);
                    } else {
                        checked.remove(&g);
                    }
                }
            }
        }
        self.refresh_groups();
    }

    /// Shift+click: ticks every shown category between the last one clicked
    /// and this one.
    pub(super) fn check_group_range(&self, id: i32) {
        let Some(last) = self.last_checked.get() else {
            self.toggle_group_check(id);
            return;
        };
        let rows = self.shown_group_rows();
        let a = rows.iter().position(|r| r.id == last);
        let b = rows.iter().position(|r| r.id == id);
        let (Some(a), Some(b)) = (a, b) else {
            self.toggle_group_check(id);
            return;
        };
        {
            let lib = self.library.borrow().clone();
            let mut checked = self.checked_groups.borrow_mut();
            for r in &rows[a.min(b)..=a.max(b)] {
                checked.extend(lib.row_groups(r.id));
            }
        }
        self.last_checked.set(Some(id));
        self.refresh_groups();
    }

    pub(super) fn refresh_groups(&self) {
        let lib = self.library.borrow().clone();
        self.groups.set_vec(self.shown_group_rows());
        self.hidden_groups.set_vec(lib.hidden_rows());
        // Outside Edit the sidebar lists countries; categories (PTI MEO,
        // PTI DESPORTO...) only order and hide what a country holds.
        let nav = if lib.regions_on() {
            lib.country_rows()
        } else {
            lib.group_rows(&HashSet::new()).into_iter().filter(|r| r.count > 0).collect()
        };
        self.nav_groups.set_vec(nav);
        if let Some(ui) = self.ui() {
            ui.set_by_country(lib.regions_on());
            ui.set_all_count(lib.visible_channels() as i32);
            ui.set_checked_group_count(self.checked_count(&lib) as i32);
        }
    }

    /// How many sidebar rows are ticked: countries, or categories.
    pub(super) fn checked_count(&self, lib: &Library) -> usize {
        if lib.regions_on() {
            lib.group_rows(&self.checked_groups.borrow()).iter().filter(|r| r.checked || r.partial).count()
        } else {
            self.checked_groups.borrow().len()
        }
    }

    pub(super) fn toggle_group_check(&self, id: i32) {
        if id <= library::REGION_BASE {
            // A region header ticks or unticks all its categories.
            let lib = self.library.borrow().clone();
            let Some(code) = lib.region_of_row(id) else { return };
            let cats = lib.region_groups(code);
            {
                let mut checked = self.checked_groups.borrow_mut();
                let all = cats.iter().all(|g| checked.contains(g));
                for g in cats {
                    if all {
                        checked.remove(&g);
                    } else {
                        checked.insert(g);
                    }
                }
            }
            self.last_checked.set(Some(id));
            self.refresh_groups();
            return;
        }
        {
            let mut checked = self.checked_groups.borrow_mut();
            if !checked.remove(&id) {
                checked.insert(id);
            }
        }
        self.last_checked.set(Some(id));
        if self.library.borrow().regions_on() {
            // The region header's tick depends on this row too.
            self.refresh_groups();
            return;
        }
        // Update just that row, so the list keeps its scroll position.
        let on = self.checked_groups.borrow().contains(&id);
        for i in 0..self.groups.row_count() {
            if let Some(mut row) = self.groups.row_data(i) {
                if row.id == id {
                    row.checked = on;
                    self.groups.set_row_data(i, row);
                    break;
                }
            }
        }
        if let Some(ui) = self.ui() {
            ui.set_checked_group_count(self.checked_groups.borrow().len() as i32);
        }
    }

    pub(super) fn hide_checked_groups(&self) {
        let (rows_n, countries) = {
            let lib = self.library.borrow().clone();
            (self.checked_count(&lib), lib.regions_on())
        };
        let mut ids: Vec<i32> = self.checked_groups.borrow_mut().drain().collect();
        // Hidden list in the order they had in the sidebar.
        let order: Vec<i32> = {
            let lib = self.library.borrow();
            lib.order_names().iter().filter_map(|n| lib.groups.iter().position(|g| &g.0 == n)).map(|g| g as i32).collect()
        };
        ids.sort_by_key(|id| order.iter().position(|o| o == id).unwrap_or(usize::MAX));
        if ids.is_empty() {
            return;
        }
        let n = ids.len();
        self.edit_layout(true, |layout, lib| {
            for id in ids {
                if let Some(g) = lib.groups.get(id as usize) {
                    if !layout.hidden.contains(&g.0) {
                        layout.hidden.push(g.0.clone());
                    }
                }
            }
        });
        self.toast(match (countries, rows_n) {
            (true, 1) => "Hid 1 country".to_string(),
            (true, k) => format!("Hid {k} countries"),
            (false, _) if n == 1 => "Hid 1 category".to_string(),
            _ => format!("Hid {n} categories"),
        });
    }

    pub(super) fn show_group(&self, id: i32) {
        self.edit_layout(true, |layout, lib| {
            if let Some(code) = lib.region_of_row(id).filter(|_| id <= library::REGION_BASE) {
                // A country: all its categories come back.
                let names: HashSet<&str> = lib.groups_in_region(code).into_iter().map(|g| lib.groups[g].0.as_str()).collect();
                layout.hidden.retain(|n| !names.contains(n.as_str()));
            } else if let Some(g) = lib.groups.get(id as usize) {
                layout.hidden.retain(|n| n != &g.0);
            }
        });
    }

    /// Moves a visible category from one sidebar position to another.
    /// `from` and `to` are row positions in the sidebar.
    pub(super) fn move_group(&self, from: i32, to: i32) {
        if from == to || from < 0 || to < 0 {
            return;
        }
        let rows = self.shown_group_rows();
        let (Some(src), Some(dst)) = (rows.get(from as usize), rows.get((to as usize).min(rows.len().saturating_sub(1)))) else { return };
        let lib = self.library.borrow().clone();
        if src.id <= library::REGION_BASE {
            // Countries move with all their categories.
            let (Some(a), Some(b)) = (lib.region_of_row(src.id), lib.region_of_row(dst.id)) else { return };
            let ours: HashSet<String> = lib.groups_in_region(a).into_iter().map(|g| lib.groups[g].0.clone()).collect();
            let theirs: HashSet<String> = lib.groups_in_region(b).into_iter().map(|g| lib.groups[g].0.clone()).collect();
            let down = to > from;
            self.edit_layout(false, |layout, lib| {
                let order = lib.order_names();
                let (moving, mut rest): (Vec<String>, Vec<String>) = order.into_iter().partition(|n| ours.contains(n));
                let at = if down {
                    rest.iter().rposition(|n| theirs.contains(n)).map(|j| j + 1)
                } else {
                    rest.iter().position(|n| theirs.contains(n))
                };
                let Some(at) = at else { return };
                rest.splice(at..at, moving);
                layout.order = rest;
            });
            return;
        }
        let target = dst.id;
        let (src_name, dst_name) = match (lib.groups.get(src.id as usize), lib.groups.get(target as usize)) {
            (Some(a), Some(b)) => (a.0.clone(), b.0.clone()),
            _ => return,
        };
        let down = to > from;
        self.edit_layout(false, |layout, lib| {
            let mut order = lib.order_names();
            let Some(i) = order.iter().position(|n| n == &src_name) else { return };
            let name = order.remove(i);
            let Some(j) = order.iter().position(|n| n == &dst_name) else { return };
            order.insert(if down { j + 1 } else { j }, name);
            layout.order = order;
        });
    }

    pub(super) fn apply_channel_options(&self) {
        let lib = self.library.borrow().clone();
        lib.set_merge(self.config.borrow().merge_duplicates);
        self.refresh_groups();
        self.refilter_keep_cursor();
    }

    /// Re-runs the current filter, keeping the highlighted channel.
    /// Where an arranged order of list `sel` is kept; None for lists that
    /// keep their own order (Recently watched).
    pub(super) fn order_slot(&self, lib: &Library, sel: i32, c: &config::Config) -> Option<String> {
        let id = c.active_source?;
        let list = match sel {
            library::ALL => "all".to_string(),
            library::FAVORITES => "fav".to_string(),
            library::RECENT => return None,
            r if r <= library::REGION_BASE => format!("c:{}", lib.region_of_row(r)?),
            g => format!("g:{}", lib.groups.get(g as usize)?.0),
        };
        Some(format!("{id}|{list}"))
    }

    pub(super) fn order_key_in(lib: &Library, sel: i32, i: u32) -> String {
        // Favorites are particular streams; elsewhere a channel is all its versions.
        if sel == library::FAVORITES { lib.channels[i as usize].url.clone() } else { lib.order_key(i) }
    }

    /// Puts a list in the order you arranged; channels new since then
    /// follow in their usual place at the end.
    pub(super) fn apply_custom_order(&self, lib: &Library, sel: i32, c: &config::Config, rows: &mut Vec<u32>) {
        let Some(slot) = self.order_slot(lib, sel, c) else { return };
        let Some(saved) = c.channel_order.get(&slot) else { return };
        let pos: HashMap<&str, usize> = saved.iter().enumerate().map(|(n, k)| (k.as_str(), n)).collect();
        let mut keyed: Vec<(usize, usize, u32)> =
            rows.iter().enumerate().map(|(n, &r)| (pos.get(Self::order_key_in(lib, sel, r).as_str()).copied().unwrap_or(usize::MAX), n, r)).collect();
        keyed.sort_unstable();
        *rows = keyed.into_iter().map(|(_, _, r)| r).collect();
    }

    /// Moves a channel within the list on screen and keeps that order.
    pub(super) fn move_channel(&self, from: i32, to: i32) {
        let Some(ui) = self.ui() else { return };
        if !ui.get_search().trim().is_empty() {
            return;
        }
        let lib = self.library.borrow().clone();
        let sel = ui.get_selected_group();
        let mut rows = self.model.rows().clone();
        let (from, to) = (from as usize, to as usize);
        if from >= rows.len() || to >= rows.len() || from == to {
            return;
        }
        let r = rows.remove(from);
        rows.insert(to, r);
        {
            let mut c = self.config.borrow_mut();
            let Some(slot) = self.order_slot(&lib, sel, &c) else { return };
            let keys = rows.iter().map(|&r| Self::order_key_in(&lib, sel, r)).collect();
            c.channel_order.insert(slot, keys);
        }
        self.save();
        self.model.set(lib, rows);
    }

    pub(super) fn refilter_keep_cursor(&self) {
        let Some(ui) = self.ui() else { return };
        let cur = self.model.rows().get(ui.get_cursor().max(0) as usize).copied();
        self.apply_filter_quiet();
        if let Some(pos) = cur.and_then(|c| self.model.position_of(c)) {
            ui.set_cursor(pos as i32);
        }
    }
















    pub(super) fn apply_filter(&self, group: Option<i32>) {
        let Some(ui) = self.ui() else { return };
        if let Some(g) = group {
            ui.set_selected_group(g);
        }
        let sel = ui.get_selected_group();
        let query = ui.get_search();
        let lib = self.library.borrow().clone();
        let rows = {
            let favs = self.favorites.borrow();
            let c = self.config.borrow();
            let mut rows = lib.filter(sel, &query, &favs, &c.recent);
            if query.trim().is_empty() {
                self.apply_custom_order(&lib, sel, &c, &mut rows);
            }
            rows
        };
        let cursor = ui.get_cursor().max(0) as usize;
        let len = rows.len();
        self.model.set(lib.clone(), rows);
        ui.set_group_title(lib.group_name(sel).into());
        if group.is_some() || cursor >= len {
            // Start at the playing channel if it is in this list.
            let pos = self.playing.get().and_then(|p| self.model.position_of(p)).unwrap_or(0);
            ui.set_cursor(pos as i32);
        }
        ui.invoke_reveal_cursor();
    }

    /// Re-runs the filter without moving the list to the playing channel.
    pub(super) fn apply_filter_quiet(&self) {
        let Some(ui) = self.ui() else { return };
        let sel = ui.get_selected_group();
        let query = ui.get_search();
        let lib = self.library.borrow().clone();
        let rows = {
            let favs = self.favorites.borrow();
            let c = self.config.borrow();
            let mut rows = lib.filter(sel, &query, &favs, &c.recent);
            if query.trim().is_empty() {
                self.apply_custom_order(&lib, sel, &c, &mut rows);
            }
            rows
        };
        let len = rows.len();
        self.model.set(lib, rows);
        if ui.get_cursor() as usize >= len {
            ui.set_cursor(len.saturating_sub(1) as i32);
        }
    }

    pub(super) fn update_counts(&self) {
        let Some(ui) = self.ui() else { return };
        let lib = self.library.borrow();
        ui.set_favorites_count(lib.count_in(self.favorites.borrow().iter()) as i32);
        ui.set_recent_count(lib.count_in(self.config.borrow().recent.iter()) as i32);
    }
}
