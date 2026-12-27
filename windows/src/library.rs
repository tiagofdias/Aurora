//! The loaded channel list, its groups, filtering, and the lazy Slint model
//! that turns channel indices into rows only for the rows on screen.
//!
//! Channels listed several times under different quality tags ("Sport 1",
//! "Sport 1 HD", "Sport 1 4K") form a family; lists show one entry per
//! family: its best version by the quality its name promises.

use crate::playlist::Channel;
use crate::{countries, dedupe};
use crate::{ChannelRow, GroupRow};
use slint::{Model, ModelNotify, ModelTracker};
use std::cell::{Cell, RefCell};
use std::collections::{HashMap, HashSet};
use std::rc::Rc;

pub const ALL: i32 = -1;
pub const FAVORITES: i32 = -2;
pub const RECENT: i32 = -3;
/// Region header rows in the sidebar have ids from here down.
pub const REGION_BASE: i32 = -100;

const NONE: u32 = u32::MAX;

#[derive(Default)]
pub struct Library {
    pub channels: Vec<Channel>,
    lower: Vec<String>,
    pub groups: Vec<(String, Vec<u32>)>,
    by_url: HashMap<String, u32>,
    /// The group of each channel (index into `groups`).
    group_of: Vec<u32>,
    /// Region code of each group ("" when it has none).
    group_region: Vec<&'static str>,
    /// Regions in order of first appearance.
    regions: Vec<&'static str>,
    /// Whether the sidebar groups categories by region.
    regions_on: bool,
    /// The family of each channel, and each family's channels.
    family_of: Vec<u32>,
    families: Vec<Vec<u32>>,
    /// Each family's key ("PT:sport tv 1"): stable across versions, so a
    /// custom order survives a different version being picked.
    family_keys: Vec<String>,
    /// Picture height each channel's name promises (0: no promise).
    declared: Vec<u16>,
    /// Heading rows ("##### SPORTS #####") that aren't channels.
    separator: Vec<bool>,
    /// "NO EVENT STREAMING" slots.
    placeholder: Vec<bool>,
    /// How the user arranged the groups in the sidebar.
    view: RefCell<View>,
    picks: RefCell<Picks>,
}

/// Groups in the user's order, and the ones they hid.
#[derive(Default)]
struct View {
    order: Vec<usize>,
    hidden: Vec<usize>,
    hidden_set: HashSet<usize>,
}

/// Which version of each family is shown.
#[derive(Default)]
struct Picks {
    merge: bool,
    /// Family -> channel shown (NONE: nothing worth showing).
    rep: Vec<u32>,
    /// Entries per group after merging, and outside hidden groups.
    counts: Vec<u32>,
    /// Entries per region (same order as `regions`), outside hidden groups.
    region_counts: Vec<u32>,
    visible: usize,
}

impl Library {
    pub fn new(channels: Vec<Channel>) -> Self {
        let lower = channels.iter().map(|c| c.name.to_lowercase()).collect();
        let mut group_index: HashMap<&str, usize> = HashMap::new();
        let mut groups: Vec<(String, Vec<u32>)> = Vec::new();
        let mut by_url = HashMap::with_capacity(channels.len());
        let mut group_of = Vec::with_capacity(channels.len());
        for (i, ch) in channels.iter().enumerate() {
            by_url.entry(ch.url.clone()).or_insert(i as u32);
            let name = if ch.group.trim().is_empty() { "Other" } else { ch.group.trim() };
            let gi = *group_index.entry(name).or_insert_with(|| {
                groups.push((name.to_string(), Vec::new()));
                groups.len() - 1
            });
            groups[gi].1.push(i as u32);
            group_of.push(gi as u32);
        }

        // Regions: a guessed prefix ("PTI") counts only when several
        // categories share it, so a lone "CNN" doesn't become China.
        let prefixes: Vec<Option<countries::Prefix>> = groups.iter().map(|g| countries::prefix_of(&g.0)).collect();
        let mut token_count: HashMap<&str, usize> = HashMap::new();
        for p in prefixes.iter().flatten() {
            *token_count.entry(p.token.as_str()).or_default() += 1;
        }
        let group_region: Vec<&'static str> = prefixes
            .iter()
            .map(|p| match p {
                Some(p) if !p.guess || token_count.get(p.token.as_str()).copied().unwrap_or(0) >= 2 => p.code,
                _ => "",
            })
            .collect();
        let mut regions: Vec<&'static str> = Vec::new();
        for r in &group_region {
            if !r.is_empty() && !regions.contains(r) {
                regions.push(r);
            }
        }
        let with_region = group_region.iter().filter(|r| !r.is_empty()).count();
        let regions_on = regions.len() >= 2 && with_region * 2 >= groups.len();
        if regions_on && with_region < groups.len() {
            regions.push("");
        }

        // Families of the same channel under different tags.
        let mut family_index: HashMap<String, u32> = HashMap::new();
        let mut families: Vec<Vec<u32>> = Vec::new();
        let mut family_of = Vec::with_capacity(channels.len());
        let mut declared = Vec::with_capacity(channels.len());
        // Heading rows and empty event slots are never channels.
        let separator: Vec<bool> = channels.iter().map(|c| dedupe::is_separator(&c.name)).collect();
        let placeholder: Vec<bool> = channels.iter().map(|c| dedupe::is_placeholder(&c.name)).collect();
        for (i, ch) in channels.iter().enumerate() {
            let region = countries::code_of(&ch.name).unwrap_or(group_region[group_of[i] as usize]);
            let (key, height) = if separator[i] { (format!("\u{0}{i}"), 0) } else { dedupe::identity(&ch.name, region) };
            let f = *family_index.entry(key).or_insert_with(|| {
                families.push(Vec::new());
                families.len() as u32 - 1
            });
            families[f as usize].push(i as u32);
            family_of.push(f);
            declared.push(height);
        }
        // Mixed categories ("TENNIS LIVE") carry no country, so their copy of
        // a channel gets no region. When exactly one country has a channel of
        // that name, the copy joins it.
        let mut by_rest: HashMap<&str, Vec<u32>> = HashMap::new();
        for (key, &f) in &family_index {
            if let Some((region, rest)) = key.split_once(':') {
                if !region.is_empty() && !region.starts_with('\u{0}') {
                    by_rest.entry(rest).or_default().push(f);
                }
            }
        }
        for (key, &f) in &family_index {
            let Some(rest) = key.strip_prefix(':') else { continue };
            let Some(&[into]) = by_rest.get(rest).map(|v| v.as_slice()) else { continue };
            let moved = std::mem::take(&mut families[f as usize]);
            for &i in &moved {
                family_of[i as usize] = into;
            }
            families[into as usize].extend(moved);
            families[into as usize].sort_unstable();
        }

        let mut family_keys = vec![String::new(); families.len()];
        for (key, &f) in &family_index {
            family_keys[f as usize] = key.clone();
        }

        let lib = Self {
            channels,
            lower,
            groups,
            by_url,
            group_of,
            group_region,
            regions,
            regions_on,
            family_of,
            families,
            family_keys,
            declared,
            separator,
            placeholder,
            view: RefCell::new(View::default()),
            picks: RefCell::new(Picks { merge: true, ..Default::default() }),
        };
        lib.arrange(&[], &[]);
        lib
    }

    /// Applies the user's group order and hidden groups (by name). Groups
    /// the order doesn't mention keep their playlist order, after the rest.
    pub fn arrange(&self, order: &[String], hidden: &[String]) {
        let index: HashMap<&str, usize> = self.groups.iter().enumerate().map(|(i, g)| (g.0.as_str(), i)).collect();
        let mut view = View::default();
        for name in hidden {
            if let Some(&i) = index.get(name.as_str()) {
                if view.hidden_set.insert(i) {
                    view.hidden.push(i);
                }
            }
        }
        let mut seen: HashSet<usize> = view.hidden_set.clone();
        for name in order {
            if let Some(&i) = index.get(name.as_str()) {
                if seen.insert(i) {
                    view.order.push(i);
                }
            }
        }
        for i in 0..self.groups.len() {
            if seen.insert(i) {
                view.order.push(i);
            }
        }
        *self.view.borrow_mut() = view;
        self.choose();
    }

    /// Sets whether versions of the same channel are merged into one entry.
    pub fn set_merge(&self, merge: bool) {
        self.picks.borrow_mut().merge = merge;
        self.choose();
    }

    /// Ranking of one version, higher is better: outside a hidden category,
    /// then the picture its name promises, then the provider's order.
    fn rank(&self, view: &View, i: u32) -> (bool, u16, std::cmp::Reverse<u32>) {
        let visible = !view.hidden_set.contains(&(self.group_of[i as usize] as usize));
        (visible, self.declared[i as usize], std::cmp::Reverse(i))
    }

    fn not_channel(&self, i: u32) -> bool {
        self.separator[i as usize] || self.placeholder[i as usize]
    }

    fn choose(&self) {
        let view = self.view.borrow();
        let rep = self
            .families
            .iter()
            .map(|members| members.iter().copied().filter(|&i| !self.not_channel(i)).max_by_key(|&i| self.rank(&view, i)).unwrap_or(NONE))
            .collect();
        self.picks.borrow_mut().rep = rep;
        drop(view);
        self.recount();
    }

    /// The entry a channel shows as: its family's pick, itself, or NONE.
    fn shown_as(&self, p: &Picks, i: u32) -> u32 {
        if p.merge {
            p.rep[self.family_of[i as usize] as usize]
        } else if self.not_channel(i) {
            NONE
        } else {
            i
        }
    }

    /// The entries of a country: its visible categories in sidebar order,
    /// each channel once.
    fn country_entries(&self, view: &View, p: &Picks, code: &str) -> Vec<u32> {
        let mut seen = HashSet::new();
        let mut names = HashSet::new();
        let mut out = Vec::new();
        for &g in &view.order {
            if self.group_region[g] != code {
                continue;
            }
            for &i in &self.groups[g].1 {
                let r = self.shown_as(p, i);
                if r == NONE || !seen.insert(r) {
                    continue;
                }
                // A copy that belongs to another country stays there.
                if p.merge && self.group_region[self.group_of[r as usize] as usize] != code {
                    continue;
                }
                if p.merge && !names.insert(dedupe::display_name(&self.channels[r as usize].name).to_lowercase()) {
                    continue;
                }
                out.push(r);
            }
        }
        // The country's usual channel order first (RTP1, RTP2, SIC, TVI...),
        // then the rest as the provider lists them.
        let mut ranked: Vec<(usize, usize, u32)> = out
            .into_iter()
            .enumerate()
            .map(|(n, r)| {
                let key = &self.family_keys[self.family_of[r as usize] as usize];
                let rest = key.split_once(':').map(|(_, k)| k).unwrap_or(key);
                (crate::lineup::position(code, rest).unwrap_or(usize::MAX), n, r)
            })
            .collect();
        ranked.sort_unstable();
        ranked.into_iter().map(|(_, _, r)| r).collect()
    }

    /// The version a channel shows as: its family's automatic pick.
    pub fn best_in_family(&self, i: u32) -> u32 {
        let p = self.picks.borrow();
        p.rep.get(self.family_of[i as usize] as usize).copied().filter(|&r| r != NONE).unwrap_or(i)
    }

    /// The channel another service calls `name`, in `country` or in
    /// categories without one.
    pub fn channel_named(&self, name: &str, country: &str) -> Option<u32> {
        let (key, _) = dedupe::identity(name, country);
        let names = crate::lineup::aliases(country, key.split_once(':')?.1);
        [country, ""].iter().find_map(|region| {
            names.iter().find_map(|n| {
                let wanted = format!("{region}:{n}");
                let family = self.family_keys.iter().zip(&self.families).find(|(k, members)| **k == wanted && !members.is_empty())?;
                let i = family.1.iter().copied().find(|&i| !self.not_channel(i))?;
                Some(self.best_in_family(i))
            })
        })
    }

    /// Every version of a channel, best first, for picking one by hand.
    pub fn versions(&self, i: u32) -> Vec<u32> {
        let view = self.view.borrow();
        let mut v: Vec<u32> = self.families[self.family_of[i as usize] as usize].iter().copied().filter(|&m| !self.not_channel(m)).collect();
        v.sort_by_key(|&m| std::cmp::Reverse(self.rank(&view, m)));
        v
    }

    /// How one version looks in the version picker.
    pub fn version_label(&self, i: u32) -> String {
        let ch = &self.channels[i as usize];
        let mut label = format!("{} · {}", dedupe::short_name(&ch.name, false), ch.group);
        if let Some(q) = quality_label(self.declared[i as usize]) {
            label.push_str(" · ");
            label.push_str(q);
        }
        label
    }

    /// What identifies a channel in a saved order: its family when channels
    /// are merged (any version), else its address.
    pub fn order_key(&self, i: u32) -> String {
        if self.picks.borrow().merge {
            self.family_keys[self.family_of[i as usize] as usize].clone()
        } else {
            self.channels[i as usize].url.clone()
        }
    }

    /// The sidebar's countries, one row each, with what they hold.
    pub fn country_rows(&self) -> Vec<GroupRow> {
        let view = self.view.borrow();
        let p = self.picks.borrow();
        let mut order: Vec<&'static str> = Vec::new();
        for &g in &view.order {
            let r = self.group_region[g];
            if !order.contains(&r) {
                order.push(r);
            }
        }
        if let Some(pos) = order.iter().position(|r| r.is_empty()) {
            let r = order.remove(pos);
            order.push(r);
        }
        order
            .into_iter()
            .filter_map(|code| {
                let ri = self.regions.iter().position(|r| *r == code)?;
                let count = p.region_counts.get(ri).copied().unwrap_or(0);
                (count > 0).then(|| GroupRow {
                    id: REGION_BASE - ri as i32,
                    name: (if code.is_empty() { "Other" } else { countries::name_of(code) }).into(),
                    count: count as i32,
                    ..Default::default()
                })
            })
            .collect()
    }

    /// The entry a channel shows as inside category `g`. With merging on, a
    /// channel lives in one category only: the one its best version comes
    /// from, so the same channel never shows up in two categories.
    fn shown_in(&self, p: &Picks, i: u32, g: usize) -> u32 {
        let r = self.shown_as(p, i);
        if p.merge && r != NONE && self.group_of[r as usize] as usize != g {
            NONE
        } else {
            r
        }
    }

    fn recount(&self) {
        let view = self.view.borrow();
        let mut p = self.picks.borrow_mut();
        let mut stamp = vec![u32::MAX; self.channels.len()];
        let mut counts = vec![0u32; self.groups.len()];
        for (g, (_, items)) in self.groups.iter().enumerate() {
            let mut c = 0;
            for &i in items {
                let r = self.shown_in(&p, i, g);
                if r != NONE && stamp[r as usize] != g as u32 {
                    stamp[r as usize] = g as u32;
                    c += 1;
                }
            }
            counts[g] = c;
        }
        let mut seen = vec![false; self.channels.len()];
        let mut visible = 0;
        for (i, &g) in self.group_of.iter().enumerate() {
            if view.hidden_set.contains(&(g as usize)) {
                continue;
            }
            let r = self.shown_as(&p, i as u32);
            if r != NONE && !seen[r as usize] {
                seen[r as usize] = true;
                visible += 1;
            }
        }
        let mut region_counts = vec![0u32; self.regions.len()];
        if self.regions_on {
            for (ri, &code) in self.regions.iter().enumerate() {
                region_counts[ri] = self.country_entries(&view, &p, code).len() as u32;
            }
        }
        p.counts = counts;
        p.region_counts = region_counts;
        p.visible = visible;
    }

    /// The other versions of a channel, best first.
    pub fn alternatives(&self, i: u32) -> Vec<u32> {
        let mut v = self.versions(i);
        v.retain(|&m| m != i);
        v
    }

    pub fn merging(&self) -> bool {
        self.picks.borrow().merge
    }

    /// The text under a channel's name: the quality its name promises and
    /// how many versions were folded into it. (The provider's category
    /// says nothing useful: the sidebar already names the country.)
    pub fn note(&self, i: u32) -> String {
        let p = self.picks.borrow();
        let mut parts: Vec<String> = Vec::new();
        if let Some(q) = quality_label(self.declared[i as usize]) {
            parts.push(q.to_string());
        }
        if p.merge {
            let n = self.families[self.family_of[i as usize] as usize].len();
            if n > 1 {
                parts.push(format!("{n} versions"));
            }
        }
        parts.retain(|s| !s.is_empty());
        parts.join(", ")
    }

    /// The country a channel belongs to, for the player's subtitle.
    pub fn country_label(&self, i: u32) -> String {
        let ch = &self.channels[i as usize];
        let code = countries::code_of(&ch.name).unwrap_or(self.group_region[self.group_of[i as usize] as usize]);
        if code.is_empty() { String::new() } else { countries::name_of(code).to_string() }
    }

    /// Names of the visible groups, in sidebar order.
    pub fn order_names(&self) -> Vec<String> {
        self.view.borrow().order.iter().map(|&i| self.groups[i].0.clone()).collect()
    }

    pub fn is_hidden(&self, group: i32) -> bool {
        group >= 0 && self.view.borrow().hidden_set.contains(&(group as usize))
    }

    /// Entries outside hidden groups.
    pub fn visible_channels(&self) -> usize {
        self.picks.borrow().visible
    }

    pub fn hidden_rows(&self) -> Vec<GroupRow> {
        let view = self.view.borrow();
        if !self.regions_on {
            return view.hidden.iter().map(|&i| self.row(i, false)).collect();
        }
        // Countries with hidden categories, in the order they were hidden.
        let mut rows: Vec<GroupRow> = Vec::new();
        for &g in &view.hidden {
            let code = self.group_region[g];
            let ri = self.regions.iter().position(|r| *r == code).unwrap_or(0) as i32;
            let id = REGION_BASE - ri;
            // No count: a hidden country's channels aren't sorted into
            // families, so any number would disagree with the list's.
            if !rows.iter().any(|r| r.id == id) {
                rows.push(GroupRow {
                    id,
                    name: (if code.is_empty() { "Other" } else { countries::name_of(code) }).into(),
                    ..Default::default()
                });
            }
        }
        rows
    }

    fn row(&self, i: usize, checked: bool) -> GroupRow {
        let name = &self.groups[i].0;
        let count = self.picks.borrow().counts.get(i).copied().unwrap_or(0);
        GroupRow { id: i as i32, name: name.into(), count: count as i32, checked, ..Default::default() }
    }

    pub fn index_of(&self, url: &str) -> Option<u32> {
        self.by_url.get(url).copied()
    }

    pub fn group_name(&self, sel: i32) -> String {
        match sel {
            ALL => "All channels".into(),
            FAVORITES => "Favorites".into(),
            RECENT => "Recently watched".into(),
            r if r <= REGION_BASE => match self.region_of_row(r) {
                Some("") => "Other".into(),
                Some(code) => countries::name_of(code).into(),
                None => String::new(),
            },
            g => self.groups.get(g as usize).map(|g| g.0.clone()).unwrap_or_default(),
        }
    }

    pub fn regions_on(&self) -> bool {
        self.regions_on
    }

    /// The region code behind a header row id.
    pub fn region_of_row(&self, id: i32) -> Option<&'static str> {
        let i = REGION_BASE - id;
        (i >= 0).then(|| self.regions.get(i as usize).copied()).flatten()
    }

    /// Visible categories of a region, in sidebar order.
    pub fn region_groups(&self, code: &str) -> Vec<i32> {
        self.view.borrow().order.iter().filter(|&&g| self.group_region[g] == code).map(|&g| g as i32).collect()
    }

    /// The visible groups in sidebar order. With regions on, each region gets
    /// a header row, and its categories follow when it is expanded.
    pub fn group_rows(&self, checked: &HashSet<i32>) -> Vec<GroupRow> {
        let view = self.view.borrow();
        if !self.regions_on {
            return view.order.iter().map(|&i| self.row(i, checked.contains(&(i as i32)))).collect();
        }
        // Regions in the order their first category appears.
        let mut order: Vec<&'static str> = Vec::new();
        for &g in &view.order {
            let r = self.group_region[g];
            if !order.contains(&r) {
                order.push(r);
            }
        }
        // Categories without a region go last.
        if let Some(pos) = order.iter().position(|r| r.is_empty()) {
            let r = order.remove(pos);
            order.push(r);
        }
        let mut rows = Vec::new();
        for code in order {
            let cats: Vec<usize> = view.order.iter().copied().filter(|&g| self.group_region[g] == code).collect();
            let ticked = cats.iter().filter(|&&g| checked.contains(&(g as i32))).count();
            let ri = self.regions.iter().position(|r| *r == code).unwrap_or(0) as i32;
            // One row per country: its categories are hidden and moved
            // together, never shown on their own.
            let p = self.picks.borrow();
            rows.push(GroupRow {
                id: REGION_BASE - ri,
                name: (if code.is_empty() { "Other" } else { countries::name_of(code) }).into(),
                count: p.region_counts.get(ri as usize).copied().unwrap_or(0) as i32,
                checked: ticked > 0 && ticked == cats.len(),
                partial: ticked > 0 && ticked < cats.len(),
            });
        }
        rows
    }

    /// Every category of a country, hidden ones included.
    pub fn groups_in_region(&self, code: &str) -> Vec<usize> {
        (0..self.groups.len()).filter(|&g| self.group_region[g] == code).collect()
    }

    /// The categories a sidebar row stands for: a country's, or itself.
    pub fn row_groups(&self, id: i32) -> Vec<i32> {
        match self.region_of_row(id) {
            Some(code) if id <= REGION_BASE => self.region_groups(code),
            _ => vec![id],
        }
    }

    pub fn count_in(&self, urls: impl IntoIterator<Item = impl AsRef<str>>) -> usize {
        self.one_per_channel(urls.into_iter().filter_map(|u| self.index_of(u.as_ref()))).len()
    }

    /// Keeps the first version of each channel when versions are merged.
    fn one_per_channel(&self, rows: impl Iterator<Item = u32>) -> Vec<u32> {
        let merge = self.merging();
        let mut seen = HashSet::new();
        rows.filter(|&i| !merge || seen.insert(self.family_of[i as usize])).collect()
    }

    /// Every entry that counts as the same channel as `i`, `i` included.
    pub fn same_channel(&self, i: u32) -> Vec<u32> {
        if self.merging() {
            self.families[self.family_of[i as usize] as usize].clone()
        } else {
            vec![i]
        }
    }

    /// Starred, in any of its versions.
    pub fn is_favorite(&self, i: u32, favorites: &HashSet<String>) -> bool {
        self.same_channel(i).iter().any(|&m| favorites.contains(&self.channels[m as usize].url))
    }

    /// Channel indices for a group selection and search text.
    pub fn filter(&self, sel: i32, query: &str, favorites: &HashSet<String>, recent: &[String]) -> Vec<u32> {
        let base: Vec<u32> = match sel {
            ALL => {
                let view = self.view.borrow();
                if view.hidden_set.is_empty() {
                    (0..self.channels.len() as u32).collect()
                } else {
                    (0..self.channels.len() as u32).filter(|&i| !view.hidden_set.contains(&(self.group_of[i as usize] as usize))).collect()
                }
            }
            FAVORITES => {
                return self.search(self.one_per_channel((0..self.channels.len() as u32).filter(|&i| favorites.contains(&self.channels[i as usize].url))), query, false);
            }
            RECENT => return self.search(self.one_per_channel(recent.iter().filter_map(|u| self.index_of(u))), query, true),
            r if r <= REGION_BASE => {
                let Some(code) = self.region_of_row(r) else { return Vec::new() };
                let rows = self.country_entries(&self.view.borrow(), &self.picks.borrow(), code);
                return self.search(rows, query, false);
            }
            g => {
                let Some(group) = self.groups.get(g as usize) else { return Vec::new() };
                let p = self.picks.borrow();
                let mut seen = HashSet::new();
                let mut names = HashSet::new();
                let rows = group
                    .1
                    .iter()
                    .map(|&i| self.shown_in(&p, i, g as usize))
                    .filter(|&r| r != NONE && seen.insert(r) && (!p.merge || names.insert(dedupe::display_name(&self.channels[r as usize].name).to_lowercase())))
                    .collect();
                drop(p);
                return self.search(rows, query, false);
            }
        };
        // One entry per family, in the place of its first member.
        let shown: Vec<u32> = {
            let p = self.picks.borrow();
            let mut seen = HashSet::new();
            // Two families can still end up showing the same name (one copy
            // labelled with a country, one in a mixed category without);
            // the list shows that name once.
            let mut names = HashSet::new();
            base.into_iter()
                .map(|i| self.shown_as(&p, i))
                .filter(|&r| r != NONE && seen.insert(r) && (!p.merge || names.insert(dedupe::display_name(&self.channels[r as usize].name).to_lowercase())))
                .collect()
        };
        self.search(shown, query, false)
    }

    fn search(&self, base: Vec<u32>, query: &str, keep_order: bool) -> Vec<u32> {
        let q = query.trim().to_lowercase();
        if q.is_empty() {
            return base;
        }
        // Every word must appear, in any order: "bbc hd" finds "BBC One HD".
        let words: Vec<&str> = q.split_whitespace().collect();
        let mut hits: Vec<(u8, u32)> = base
            .into_iter()
            .filter_map(|i| {
                let name = &self.lower[i as usize];
                if !words.iter().all(|w| name.contains(w)) {
                    return None;
                }
                // Names that start with the query rank first.
                let rank = if name.starts_with(&q) { 0 } else if name.split_whitespace().any(|t| t.starts_with(words[0])) { 1 } else { 2 };
                Some((rank, i))
            })
            .collect();
        hits.sort_by_key(|&(rank, i)| (rank, if keep_order { 0 } else { i }));
        hits.into_iter().map(|(_, i)| i).collect()
    }
}

/// The quality a channel's name promises ("4K", "1080p"), if any.
pub fn quality_label(height: u16) -> Option<&'static str> {
    Some(match height {
        0 => return None,
        h if h >= 2000 => "4K",
        h if h >= 1400 => "1440p",
        h if h >= 1000 => "1080p",
        h if h >= 700 => "720p",
        _ => "SD",
    })
}

/// A lazy view over the library: rows are built only when the list asks for
/// them, which is only for rows that are visible.
pub struct ChannelModel {
    lib: RefCell<Rc<Library>>,
    rows: RefCell<Vec<u32>>,
    favorites: Rc<RefCell<HashSet<String>>>,
    playing: Cell<i32>,
    notify: ModelNotify,
}

impl ChannelModel {
    pub fn new(favorites: Rc<RefCell<HashSet<String>>>) -> Rc<Self> {
        Rc::new(Self {
            lib: RefCell::new(Rc::new(Library::default())),
            rows: RefCell::new(Vec::new()),
            favorites,
            playing: Cell::new(-1),
            notify: ModelNotify::default(),
        })
    }

    pub fn set(&self, lib: Rc<Library>, rows: Vec<u32>) {
        *self.lib.borrow_mut() = lib;
        *self.rows.borrow_mut() = rows;
        self.notify.reset();
    }

    pub fn rows(&self) -> std::cell::Ref<'_, Vec<u32>> {
        self.rows.borrow()
    }

    pub fn position_of(&self, channel: u32) -> Option<usize> {
        self.rows.borrow().iter().position(|&c| c == channel)
    }

    fn refresh_channel(&self, channel: i32) {
        if channel < 0 {
            return;
        }
        if let Some(pos) = self.position_of(channel as u32) {
            self.notify.row_changed(pos);
        }
    }

    pub fn set_playing(&self, channel: i32) {
        let old = self.playing.replace(channel);
        self.refresh_channel(old);
        self.refresh_channel(channel);
    }

    pub fn channel_changed(&self, channel: u32) {
        self.refresh_channel(channel as i32);
    }
}

impl Model for ChannelModel {
    type Data = ChannelRow;

    fn row_count(&self) -> usize {
        self.rows.borrow().len()
    }

    fn row_data(&self, row: usize) -> Option<ChannelRow> {
        let idx = *self.rows.borrow().get(row)?;
        let lib = self.lib.borrow();
        let ch = lib.channels.get(idx as usize)?;
        Some(ChannelRow {
            id: idx as i32,
            number: ch.number as i32,
            name: dedupe::short_name(&ch.name, lib.merging()).into(),
            group: lib.note(idx).into(),
            favorite: lib.is_favorite(idx, &self.favorites.borrow()),
            playing: self.playing.get() == idx as i32,
        })
    }

    fn model_tracker(&self) -> &dyn ModelTracker {
        &self.notify
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn ch(name: &str, group: &str) -> Channel {
        Channel { name: name.into(), url: format!("http://x/{name}"), group: group.into(), ..Default::default() }
    }

    #[test]
    fn groups_and_search() {
        let lib = Library::new(vec![ch("BBC One HD", "UK"), ch("CNN", "News"), ch("BBC News", "News"), ch("Arte", "")]);
        lib.set_merge(true);
        assert_eq!(lib.groups.len(), 3);
        assert_eq!(lib.groups[2].0, "Other");
        let favs = HashSet::new();
        assert_eq!(lib.filter(ALL, "bbc", &favs, &[]), vec![0, 2]);
        assert_eq!(lib.filter(ALL, "hd bbc", &favs, &[]), vec![0]);
        assert_eq!(lib.filter(1, "", &favs, &[]), vec![1, 2]);
        assert_eq!(lib.filter(ALL, "news", &favs, &[]), vec![2]);
        let recent = vec!["http://x/CNN".to_string(), "http://x/Arte".to_string()];
        assert_eq!(lib.filter(RECENT, "", &favs, &recent), vec![1, 3]);
    }

    #[test]
    fn finds_channels_by_the_name_others_use() {
        let lib = Library::new(vec![
            ch("ES: DAZN 1 HD", "ES| Sports"),
            ch("PT: SPORT TV 1 FHD", "PT| Sports"),
            ch("PT: SPORT TV 10", "PT| Sports"),
            ch("VO: BTV", "PT| Sports"),
            ch("MEO: SPORT TV + ᴴᴰ", "PT| Sports"),
            ch("PT: ELEVEN 2 HD", "PT| Sports"),
            ch("Sporting TV", "Clubs"),
        ]);
        let find = |n| lib.channel_named(n, "PT");
        assert_eq!(find("SPORT TV 1"), Some(1));
        assert_eq!(find("Benfica TV"), Some(3));
        assert_eq!(find("SPORT TV+"), Some(4));
        assert_eq!(find("DAZN 2"), Some(5));
        assert_eq!(find("Sporting TV"), Some(6));
        // Another country's DAZN 1 is not the Portuguese one.
        assert_eq!(find("DAZN 1"), None);
        assert_eq!(find("SPORT TV 2"), None);
    }

    #[test]
    fn order_and_hidden() {
        let lib = Library::new(vec![ch("BBC One HD", "UK"), ch("CNN", "News"), ch("BBC News", "News"), ch("Arte", "")]);
        lib.set_merge(true);
        let s = |v: &[&str]| v.iter().map(|x| x.to_string()).collect::<Vec<_>>();
        lib.arrange(&s(&["Other", "Gone", "UK"]), &s(&["News"]));
        assert_eq!(lib.order_names(), s(&["Other", "UK"]));
        assert!(lib.is_hidden(1));
        assert_eq!(lib.visible_channels(), 2);
        let favs: HashSet<String> = ["http://x/CNN".to_string()].into();
        // Hidden groups leave "All channels" and its search, not favorites.
        assert_eq!(lib.filter(ALL, "", &favs, &[]), vec![0, 3]);
        assert_eq!(lib.filter(ALL, "bbc", &favs, &[]), vec![0]);
        assert_eq!(lib.filter(FAVORITES, "", &favs, &[]), vec![1]);
        let rows = lib.group_rows(&[2].into());
        assert_eq!(rows.iter().map(|r| r.id).collect::<Vec<_>>(), vec![2, 0]);
        assert!(rows[0].checked);
        assert_eq!(lib.hidden_rows()[0].name, "News");
    }

    #[test]
    fn families_and_regions() {
        let lib = Library::new(vec![
            ch("PT: SPORT TV 1", "PTI DESPORTO"),
            ch("PT: SPORT TV 1 4K", "PTI DESPORTO"),
            ch("PT: SPORT TV 1 ᴿᴬᵂ", "PTI MEO RAW"),
            ch("PT: RTP 1", "PTI GENERALISTAS"),
            ch("US: ESPN", "USI SPORTS"),
            ch("US: ESPN HD", "USI SPORTS"),
            ch("CNN", "USI NEWS"),
        ]);
        let favs = HashSet::new();
        // The version whose name promises most wins.
        assert_eq!(lib.filter(ALL, "", &favs, &[]), vec![1, 3, 5, 6]);
        assert_eq!(lib.filter(0, "", &favs, &[]), vec![1]);
        // The channel lives in its best version's category only.
        assert_eq!(lib.filter(1, "", &favs, &[]), Vec::<u32>::new());
        assert!(lib.regions_on());
        let rows = lib.group_rows(&HashSet::new());
        assert_eq!(rows.iter().map(|r| r.name.to_string()).collect::<Vec<_>>(), vec!["Portugal", "United States"]);
        // Countries in the sidebar: each holds its channels once.
        let nav = lib.country_rows();
        assert_eq!(nav.iter().map(|r| (r.name.to_string(), r.count)).collect::<Vec<_>>(), vec![("Portugal".into(), 2), ("United States".into(), 2)]);
        assert_eq!(lib.filter(nav[0].id, "", &favs, &[]), vec![3, 1]); // RTP 1 comes first: the usual Portuguese order.
        assert_eq!(lib.group_name(nav[1].id), "United States");
        let rows = lib.group_rows(&HashSet::new());
        // Edit lists countries only, never their categories.
        assert_eq!(rows.iter().map(|r| (r.name.to_string(), r.count)).collect::<Vec<_>>(), vec![("Portugal".into(), 2), ("United States".into(), 2)]);
        assert_eq!(lib.row_groups(rows[0].id).len(), 3);

        assert_eq!(lib.alternatives(1), vec![0, 2]);
        assert_eq!(lib.note(1), "4K, 3 versions");
        lib.set_merge(false);
        assert_eq!(lib.filter(ALL, "", &favs, &[]), vec![0, 1, 2, 3, 4, 5, 6]);
    }

    #[test]
    fn versions_are_one_channel() {
        let lib = Library::new(vec![ch("PT: SPORT TV 2 HD", "PT| A"), ch("PT: SPORT TV 2 4K", "PT| B"), ch("PT: SIC", "PT| A")]);
        let recent: Vec<String> = lib.channels.iter().map(|c| c.url.clone()).collect();
        let favs: HashSet<String> = [recent[1].clone()].into();
        // Watching two versions leaves one entry, the latest watched.
        assert_eq!(lib.filter(RECENT, "", &favs, &recent), vec![0, 2]);
        // A star on one version shows on every version.
        assert!(lib.is_favorite(0, &favs) && lib.is_favorite(1, &favs) && !lib.is_favorite(2, &favs));
        lib.set_merge(false);
        assert_eq!(lib.filter(RECENT, "", &favs, &recent), vec![0, 1, 2]);
        assert!(!lib.is_favorite(0, &favs));
    }
}

#[cfg(test)]
mod sample {
    use super::*;

    /// Lists entries that still look alike inside one category, from a real
    /// cached playlist: AURORA_SAMPLE=/path/playlist.json cargo test sample -- --ignored --nocapture
    #[test]
    #[ignore]
    fn duplicates_left() {
        let Ok(path) = std::env::var("AURORA_SAMPLE") else { return };
        let channels: Vec<Channel> = serde_json::from_slice(&std::fs::read(path).unwrap()).unwrap();
        let lib = Library::new(channels);
        let favs = HashSet::new();
        let only = std::env::var("AURORA_GROUP").unwrap_or_default();
        let mut total = 0;
        for (g, (name, _)) in lib.groups.iter().enumerate() {
            if !only.is_empty() && !name.contains(&only) {
                continue;
            }
            let rows = lib.filter(g as i32, "", &favs, &[]);
            let mut seen: HashMap<String, Vec<String>> = HashMap::new();
            for r in &rows {
                let n = &lib.channels[*r as usize].name;
                let key = dedupe::display_name(n).to_lowercase();
                seen.entry(key).or_default().push(n.clone());
            }
            let dups: Vec<_> = seen.values().filter(|v| v.len() > 1).collect();
            if !only.is_empty() {
                println!("== {name}: {} rows", rows.len());
                for r in &rows {
                    println!("   {}", lib.channels[*r as usize].name);
                }
            }
            for d in dups {
                total += 1;
                if total < 60 {
                    println!("{name}: {d:?}");
                }
            }
        }
        println!("groups with look-alikes: {total}");
        // The same channel listed in two categories of one country.
        let mut placed: HashMap<(String, String), Vec<String>> = HashMap::new();
        let mut empty = 0;
        for (g, (name, _)) in lib.groups.iter().enumerate() {
            let rows = lib.filter(g as i32, "", &favs, &[]);
            if rows.is_empty() {
                empty += 1;
            }
            for r in rows {
                let key = (lib.group_region[g].to_string(), dedupe::display_name(&lib.channels[r as usize].name).to_lowercase());
                placed.entry(key).or_default().push(name.clone());
            }
        }
        let cross: Vec<_> = placed.iter().filter(|(_, v)| v.len() > 1).collect();
        for (k, v) in cross.iter().take(15) {
            println!("in several categories: {k:?} {v:?}");
        }
        for r in lib.country_rows() {
            let rows = lib.filter(r.id, "", &favs, &[]);
            let mut names = HashSet::new();
            let dup = rows.iter().filter(|&&i| !names.insert(dedupe::display_name(&lib.channels[i as usize].name).to_lowercase())).count();
            println!("country {}: {} channels, {} repeated", r.name, r.count, dup);
            if std::env::var("AURORA_COUNTRY").is_ok_and(|c| c == r.name.as_str()) {
                for &i in rows.iter().take(45) {
                    println!("   {}", lib.channels[i as usize].name);
                }
            }
        }
        println!("channels in several categories: {}, empty categories: {empty} of {}", cross.len(), lib.groups.len());
        if let Ok(q) = std::env::var("AURORA_FAMILY") {
            for f in &lib.families {
                let names: Vec<&str> = f.iter().map(|&i| lib.channels[i as usize].name.as_str()).collect();
                if names.iter().any(|n| n.to_lowercase().contains(&q)) {
                    println!("family: {names:?}");
                }
            }
        }
    }
}
