//! Video engines and playback.

use super::*;

impl App {
    // ------------------------------------------------------------------
    // Video
    // ------------------------------------------------------------------

    pub(super) fn engine_options(&self) -> EngineOptions {
        let c = self.config.borrow();
        let (volume, muted) = self.ui().map(|u| (u.get_volume(), u.get_muted())).unwrap_or((c.volume, c.muted));
        EngineOptions {
            hardware_decoding: c.hardware_decoding,
            buffer_ms: (c.buffer_secs * 1000.0) as u32,
            user_agent: crate::net::USER_AGENT.to_string(),
            volume,
            muted,
        }
    }

    pub(super) fn make_shared(&self) -> Arc<Shared> {
        Shared::new(|wake| {
            post(move |app| match wake {
                Wake::Redraw => {
                    if let Some(ui) = app.ui() {
                        ui.window().request_redraw();
                    }
                }
                Wake::Status => app.engine_status_changed(),
                Wake::Events => {
                    if let Some(e) = app.video.borrow_mut().engine.as_mut() {
                        e.pump();
                    }
                }
            })
        })
    }

    /// Creates the engine of `kind` (falling back to the other one if it is
    /// missing) and retires the current one.
    pub(super) fn create_engine(&self, kind: EngineKind) {
        let opts = self.engine_options();
        let mut note = String::new();
        let mut created = None;
        for k in [kind, kind.other()] {
            let shared = self.make_shared();
            match video::create_engine(k, shared.clone(), &opts) {
                Ok(e) => {
                    created = Some((e, shared));
                    break;
                }
                Err(err) => {
                    log::warn!("{} engine unavailable: {err}", k.label());
                    if k == kind {
                        note = format!("{} unavailable", k.label());
                    }
                }
            }
        }
        let mut v = self.video.borrow_mut();
        if let Some(old) = v.engine.take() {
            v.retired.push(old);
        }
        let actual = created.as_ref().map(|(e, _)| e.kind());
        if let Some((e, shared)) = created {
            log::info!("{} engine ready", e.kind().label());
            v.engine = Some(e);
            v.shared = Some(shared);
            v.needs_init = v.gl.is_some();
        } else {
            v.shared = None;
        }
        drop(v);
        if let Some(ui) = self.ui() {
            ui.set_engine_note(note.into());
            if let Some(k) = actual {
                ui.set_engine_index(k.index());
            }
            ui.window().request_redraw();
        }
    }

    pub(super) fn switch_engine(&self, kind: EngineKind) {
        {
            let mut c = self.config.borrow_mut();
            c.engine = kind;
            // A choice made by hand wins over what was learned for this channel.
            if let Some(url) = c.last_url.clone() {
                c.engine_for.remove(&url);
            }
        }
        self.save();
        if self.playing.get().is_none() && self.vod_playing.borrow().is_none() {
            if let Some(ui) = self.ui() {
                ui.set_engine_index(kind.index());
            }
            return;
        }
        self.create_engine(kind);
        let actual = self.video.borrow().engine.as_ref().map(|e| e.kind());
        if actual.is_some() && actual != Some(kind) {
            self.toast(format!("{} isn't installed, so {} is playing instead.", kind.label(), kind.other().label()));
        }
        self.retry();
    }

    pub(super) fn reload_engine_debounced(&self) {
        // Rebuild the engine once the slider settles.
        self.engine_timer.start(slint::TimerMode::SingleShot, Duration::from_millis(600), move || {
            if let Some(app) = APP.with(|a| a.borrow().clone()) {
                // Rebuild with the new settings only if an engine is running.
                let Some(kind) = app.video.borrow().engine.as_ref().map(|e| e.kind()) else { return };
                app.create_engine(kind);
                app.retry();
            }
        });
    }

    pub(super) fn render_video(&self) {
        let Some(ui) = self.ui() else { return };
        let mut v = self.video.borrow_mut();
        let Some(gl) = v.gl.clone() else { return };

        for mut old in v.retired.drain(..) {
            log::info!("releasing {} engine", old.kind().label());
            unsafe {
                let _g = StateGuard::new(&gl);
                old.release_gl();
            }
            video::dispose(old);
        }
        // A new engine draws once right away: MDK sets up its renderer on the
        // first draw and only then starts announcing frames.
        let mut force = false;
        // Targets replaced during the previous frame are no longer on screen.
        v.old_targets.clear();
        if v.needs_init {
            v.needs_init = false;
            force = true;
            v.engine_tex.clear();
            if let Some(engine) = v.engine.as_mut() {
                let r = unsafe {
                    let g = StateGuard::new(&gl);
                    g.reset_for_engine();
                    engine.init_gl()
                };
                if let Err(e) = r {
                    log::error!("{e}");
                    ui.set_engine_note(e.into());
                }
                if let Some((url, headers, start)) = self.pending_load.borrow_mut().take() {
                    engine.load(&url, &headers, start);
                }
            }
        }
        if self.playing.get().is_none() && self.vod_playing.borrow().is_none() {
            return;
        }

        let scale = ui.window().scale_factor();
        let w = ((ui.get_video_width() * scale).round() as u32).clamp(16, 7680);
        let h = ((ui.get_video_height() * scale).round() as u32).clamp(16, 4320);
        if v.target.as_ref().map(|t| (t.width, t.height)) != Some((w, h)) {
            let new = unsafe { VideoTarget::new(&gl, w, h) };
            match &new {
                Some(t) => ui.set_video_frame(t.as_image()),
                None => ui.set_video_frame(slint::Image::default()),
            }
            if let Some(old) = std::mem::replace(&mut v.target, new) {
                v.old_targets.push(old);
            }
            force = true;
        }
        if self.clear_picture.replace(false) {
            if let Some(t) = &v.target {
                unsafe { t.clear() };
            }
        }
        let dirty = v.shared.as_ref().map(|s| s.take_frame()).unwrap_or(false);
        if ui.global::<Now>().get_protected() {
            // A DRM channel is selected: keep the picture blank while the
            // previous stream winds down.
            return;
        }
        if !(dirty || force) {
            return;
        }
        let Video { engine, target, engine_tex, .. } = &mut *v;
        if let (Some(engine), Some(target)) = (engine.as_mut(), target.as_ref()) {
            unsafe {
                let g = StateGuard::new(&gl);
                g.reset_for_engine();
                // mpv rebinds what it needs; MDK may not (see EngineTextures).
                let keep_tex = engine.kind() == EngineKind::Mdk && std::env::var_os("AURORA_NO_TEXKEEP").is_none();
                if keep_tex {
                    engine_tex.restore(&gl);
                }
                gl.bind_framebuffer(glow::FRAMEBUFFER, Some(target.fbo));
                gl.viewport(0, 0, target.width as i32, target.height as i32);
                engine.render(target);
                if keep_tex {
                    engine_tex.capture(&gl);
                }
            }
        }
    }

    pub(super) fn release_gl(&self) {
        let mut v = self.video.borrow_mut();
        let Some(gl) = v.gl.take() else { return };
        unsafe {
            let _g = StateGuard::new(&gl);
            for e in v.retired.iter_mut() {
                e.release_gl();
            }
            if let Some(e) = v.engine.as_mut() {
                e.release_gl();
            }
        }
        if let Some(ui) = self.ui() {
            ui.set_video_frame(slint::Image::default());
        }
        v.target = None;
        v.old_targets.clear();
        v.engine_tex.clear();
        v.needs_init = true;
    }

    /// When a channel fails, tries it once on the other engine and, if that
    /// one is installed, remembers the choice for the channel. Returns true
    /// when a retry started.
    pub(super) fn try_other_engine(&self) -> bool {
        let gen = self.play_gen.get();
        let Some(idx) = self.playing.get() else { return false };
        let Some(url) = self.library.borrow().channels.get(idx as usize).map(|c| c.url.clone()) else { return false };
        let Some(current) = self.video.borrow().engine.as_ref().map(|e| e.kind()) else { return false };
        if self.fallback_gen.get() == gen {
            // The other engine failed too: forget the learned choice.
            if self.config.borrow_mut().engine_for.remove(&url).is_some() {
                self.save();
            }
            return false;
        }
        // An error right after opening is often the previous channel's
        // interrupted open, reported late. Try once more before blaming the
        // engine for this channel.
        let quick = self.load_started.get().elapsed() < Duration::from_millis(1500);
        if quick && self.retried_gen.get() != gen && self.fallback_gen.get() != gen {
            log::info!("{} reported an error right after opening; retrying once", current.label());
            self.play_version(idx);
            self.retried_gen.set(self.play_gen.get());
            return true;
        }
        let other = current.other();
        if !probe(other) {
            return false;
        }
        log::info!("{} couldn't open this channel; trying {}", current.label(), other.label());
        {
            let mut c = self.config.borrow_mut();
            if other == c.engine {
                c.engine_for.remove(&url);
            } else {
                c.engine_for.insert(url, other);
            }
        }
        self.play_version(idx);
        // play() bumped the generation; mark this attempt as the fallback.
        self.fallback_gen.set(self.play_gen.get());
        self.toast(format!("Trying {} for this channel", other.label()));
        true
    }

    pub(super) fn engine_status_changed(&self) {
        let Some(shared) = self.video.borrow().shared.clone() else { return };
        let st = shared.take_status();
        let Some(ui) = self.ui() else { return };
        let now = ui.global::<Now>();
        if now.get_protected() {
            // Nothing is playing; the message for the DRM channel stays.
            return;
        }
        let state = match &st.state {
            PlayState::Idle => {
                if self.playing.get().is_some() || self.vod_playing.borrow().is_some() {
                    PlayerState::Loading
                } else {
                    PlayerState::Idle
                }
            }
            PlayState::Loading => PlayerState::Loading,
            PlayState::Buffering(p) => {
                now.set_buffer_pct(*p as i32);
                PlayerState::Buffering
            }
            PlayState::Playing => PlayerState::Playing,
            PlayState::Paused => PlayerState::Paused,
            PlayState::Ended => {
                // A channel has no end: its stream was cut off.
                if self.live_was_playing() && self.try_other_version() {
                    return;
                }
                self.vod_ended();
                PlayerState::Ended
            }
            PlayState::Error(msg) if self.vod_playing.borrow().is_some() => {
                if self.vod_try_other_engine() {
                    return;
                }
                now.set_error_text(msg.as_str().into());
                PlayerState::Error
            }
            PlayState::Error(msg) => {
                // A late error from the previous open gets one quick retry
                // (inside try_other_engine); a real failure tries the next
                // version of the channel before the other engine.
                let quick = self.load_started.get().elapsed() < Duration::from_millis(1500) && self.retried_gen.get() != self.play_gen.get();
                if (!quick && self.try_other_version()) || self.try_other_engine() {
                    return;
                }
                // Maybe the server itself went away: check its backups.
                if let Some(id) = self.config.borrow().active_source {
                    post(move |app| app.check_servers(Some(id), 60));
                }
                now.set_error_text(msg.as_str().into());
                PlayerState::Error
            }
        };
        let was = now.get_state();
        let mut state = state;
        self.engine_buffering.set(state == PlayerState::Buffering);
        if state == PlayerState::Buffering && was == PlayerState::Playing {
            // Show it only if the stall lasts.
            if !self.stall_timer.running() {
                self.stall_timer.start(slint::TimerMode::SingleShot, Duration::from_millis(1500), || {
                    post(|app| {
                        if app.engine_buffering.get() {
                            if let Some(ui) = app.ui() {
                                ui.global::<Now>().set_state(PlayerState::Buffering);
                            }
                        }
                    })
                });
            }
            state = PlayerState::Playing;
        } else if state != PlayerState::Buffering {
            self.stall_timer.stop();
        }
        if was != state {
            log::debug!("player state {was:?} -> {state:?}");
        }
        now.set_state(state);
        if state == PlayerState::Playing && matches!(was, PlayerState::Loading | PlayerState::Idle) {
            ui.invoke_flash_controls();
        }
        now.set_resolution(resolution(st.width, st.height).into());
        now.set_video_codec(codec_label(&st.video_codec).into());
        now.set_audio_codec(codec_label(&st.audio_codec).into());
        now.set_fps(if st.fps > 1.0 { format!("{} fps", st.fps.round() as i32).into() } else { SharedString::new() });
        now.set_decoder(decoder_label(&st.hwdec).into());
    }


    // ------------------------------------------------------------------
    // Playback
    // ------------------------------------------------------------------

    /// Plays a channel the user picked.
    pub(super) fn play(&self, idx: u32) {
        // A version you picked by hand wins over the automatic choice, as
        // long as it still works.
        let lib = self.library.borrow().clone();
        let pinned = {
            let c = self.config.borrow();
            c.pinned_versions.get(&lib.order_key(idx)).cloned()
        };
        let idx = pinned.and_then(|url| lib.versions(idx).into_iter().find(|&v| lib.channels[v as usize].url == url)).unwrap_or(idx);
        self.start_over_versions(idx);
        self.play_version(idx);
    }

    /// Every version of the channel gets its go again.
    fn start_over_versions(&self, idx: u32) {
        let lib = self.library.borrow().clone();
        let urls = lib.versions(idx).into_iter().map(|v| lib.channels[v as usize].url.clone()).collect();
        *self.hopper.borrow_mut() = VersionHopper::new(urls);
    }

    /// The version picker: index 0 is automatic, then each version.
    pub(super) fn pick_version(&self, index: i32) {
        let Some(idx) = self.playing.get() else { return };
        let lib = self.library.borrow().clone();
        let versions = self.version_list.borrow().clone();
        let key = lib.order_key(idx);
        let target = if index <= 0 {
            self.config.borrow_mut().pinned_versions.remove(&key);
            lib.best_in_family(idx)
        } else {
            let Some(&v) = versions.get(index as usize - 1) else { return };
            self.config.borrow_mut().pinned_versions.insert(key, lib.channels[v as usize].url.clone());
            v
        };
        self.save();
        self.start_over_versions(target);
        self.play_version(target);
    }

    /// Fills the version picker for the channel being opened.
    pub(super) fn show_versions(&self, idx: u32) {
        let Some(ui) = self.ui() else { return };
        let lib = self.library.borrow().clone();
        let versions = lib.versions(idx);
        let now = ui.global::<Now>();
        if versions.len() < 2 {
            self.version_list.borrow_mut().clear();
            now.set_versions(slint::ModelRc::default());
            now.set_version_index(0);
            return;
        }
        let pinned = self.config.borrow().pinned_versions.contains_key(&lib.order_key(idx));
        // Automatic moves between versions, so it names the one it is on.
        let automatic = if pinned { lib.best_in_family(idx) } else { idx };
        let mut labels: Vec<SharedString> = vec![format!("Automatic: {}", lib.version_label(automatic)).into()];
        labels.extend(versions.iter().map(|&v| SharedString::from(lib.version_label(v))));
        let index = if pinned { versions.iter().position(|&v| v == idx).map(|p| p as i32 + 1).unwrap_or(0) } else { 0 };
        now.set_versions(slint::ModelRc::new(slint::VecModel::from(labels)));
        now.set_version_index(index);
        *self.version_list.borrow_mut() = versions;
    }

    /// Plays one version of a channel (also used for retries).
    pub(super) fn play_version(&self, idx: u32) {
        let lib = self.library.borrow().clone();
        let Some(ch) = lib.channels.get(idx as usize).cloned() else { return };
        let Some(ui) = self.ui() else { return };

        self.end_vod();
        self.playing.set(Some(idx));
        self.show_versions(idx);
        self.play_gen.set(self.play_gen.get() + 1);
        self.load_started.set(std::time::Instant::now());
        self.clear_picture.set(true);
        // A version picked by hand shows on its channel's row.
        let row = if self.model.position_of(idx).is_some() { idx } else { lib.best_in_family(idx) };
        self.mark_playing(row as i32);
        if let Some(pos) = self.model.position_of(row) {
            ui.set_cursor(pos as i32);
        }

        let now = ui.global::<Now>();
        now.set_playing_id(idx as i32);
        now.set_number(ch.number as i32);
        now.set_name(crate::dedupe::short_name(&ch.name, lib.merging()).into());
        now.set_group(lib.country_label(idx).into());
        now.set_favorite(lib.is_favorite(idx, &self.favorites.borrow()));
        now.set_state(PlayerState::Loading);
        self.stall_timer.stop();
        self.watch_health();
        now.set_error_text(SharedString::new());
        now.set_protected(ch.drm);
        for setter in [Now::set_resolution, Now::set_video_codec, Now::set_audio_codec, Now::set_fps, Now::set_decoder] {
            setter(&now, SharedString::new());
        }

        if ch.drm {
            // Encrypted with Widevine, PlayReady or ClearKey. Decrypting it
            // would mean getting around the broadcaster's protection, which
            // Aurora doesn't do; say so instead of failing vaguely.
            {
                let mut v = self.video.borrow_mut();
                if let Some(e) = v.engine.as_mut() {
                    e.stop();
                }
            }
            *self.pending_load.borrow_mut() = None;
            now.set_error_text("The playlist marks it as DRM-encrypted, and Aurora doesn't play encrypted streams. It plays in the broadcaster's own app or website.".into());
            now.set_state(PlayerState::Error);
            ui.window().request_redraw();
            return;
        }

        let has_engine = self.open_stream(&ch.url, &ch.headers, 0.0);
        if !has_engine {
            now.set_error_text("No player engine is installed. Run the setup script, then restart the app.".into());
            now.set_state(PlayerState::Error);
        }
        ui.window().request_redraw();

        {
            let mut c = self.config.borrow_mut();
            c.recent.retain(|u| u != &ch.url);
            c.recent.insert(0, ch.url.clone());
            c.recent.truncate(RECENT_MAX);
            c.last_url = Some(ch.url.clone());
        }
        self.update_counts();
        if ui.get_selected_group() == library::RECENT {
            self.apply_filter(None);
        }
        self.save();
        self.fetch_epg(&ch);
    }

    /// Opens a stream on the engine it is known to need (else the default),
    /// `start_secs` in. False when no engine is installed.
    pub(super) fn open_stream(&self, url: &str, headers: &crate::playlist::StreamHeaders, start_secs: f64) -> bool {
        let wanted = {
            let c = self.config.borrow();
            c.engine_for.get(url).copied().unwrap_or(c.engine)
        };
        let current = self.video.borrow().engine.as_ref().map(|e| e.kind());
        if current.is_none() || (current != Some(wanted) && probe(wanted)) {
            self.create_engine(wanted);
        }
        let mut v = self.video.borrow_mut();
        let gl_ready = v.gl.is_some() && !v.needs_init;
        match v.engine.as_mut() {
            Some(e) if gl_ready => {
                e.load(url, headers, start_secs);
                true
            }
            Some(_) => {
                // Opened right after the engine's first frame setup.
                *self.pending_load.borrow_mut() = Some((url.to_string(), headers.clone(), start_secs));
                true
            }
            None => false,
        }
    }

    pub(super) fn retry(&self) {
        if self.vod_playing.borrow().is_some() {
            self.replay_vod();
        } else if let Some(idx) = self.playing.get() {
            self.play(idx);
        }
    }

    pub(super) fn zap(&self, delta: i32) {
        let rows = self.model.rows().clone();
        if rows.is_empty() {
            return;
        }
        let pos = self.playing.get().and_then(|p| rows.iter().position(|&c| c == p));
        let next = match pos {
            Some(p) => (p as i32 + delta).rem_euclid(rows.len() as i32) as usize,
            None => 0,
        };
        self.play(rows[next]);
        if let Some(ui) = self.ui() {
            ui.set_cursor(next as i32);
            ui.invoke_reveal_cursor();
            ui.invoke_flash_controls();
        }
    }

    pub(super) fn toggle_pause(&self) {
        let Some(ui) = self.ui() else { return };
        if self.playing.get().is_none() && self.vod_playing.borrow().is_none() {
            return;
        }
        let paused = ui.global::<Now>().get_state() == PlayerState::Paused;
        if let Some(e) = self.video.borrow_mut().engine.as_mut() {
            e.set_paused(!paused);
        }
    }


    pub(super) fn toggle_mute(&self) {
        let Some(ui) = self.ui() else { return };
        let muted = !ui.get_muted();
        ui.set_muted(muted);
        if let Some(e) = self.video.borrow_mut().engine.as_mut() {
            e.set_muted(muted);
        }
    }

    pub(super) fn set_volume(&self, v: f32) {
        if let Some(ui) = self.ui() {
            if ui.get_muted() && v > 0.0 {
                ui.set_muted(false);
                if let Some(e) = self.video.borrow_mut().engine.as_mut() {
                    e.set_muted(false);
                }
            }
        }
        if let Some(e) = self.video.borrow_mut().engine.as_mut() {
            e.set_volume(v);
        }
    }

    pub(super) fn toggle_fullscreen(&self) {
        let Some(ui) = self.ui() else { return };
        let fs = !ui.get_fullscreen();
        ui.set_fullscreen(fs);
        ui.window().set_fullscreen(fs);
        ui.invoke_flash_controls();
    }



    // ------------------------------------------------------------------
    // Moving between versions
    // ------------------------------------------------------------------

    /// When a channel fails to open, the next best version of it.
    pub(super) fn try_other_version(&self) -> bool {
        self.leave_version(VersionHopper::FAILED, "That version didn't open. Trying another one.")
    }

    /// Goes on with another version of the channel, and says why. False when
    /// there is none worth it.
    fn leave_version(&self, trouble: f32, why: &str) -> bool {
        let Some(idx) = self.playing.get() else { return false };
        let lib = self.library.borrow().clone();
        if !lib.merging() {
            return false;
        }
        let Some(url) = lib.channels.get(idx as usize).map(|c| c.url.as_str()) else { return false };
        let next = self.hopper.borrow_mut().leave(url, trouble, std::time::Instant::now());
        let Some(next) = next.and_then(|url| lib.versions(idx).into_iter().find(|&v| lib.channels[v as usize].url == url)) else { return false };
        log::info!("leaving version {idx} of the channel for {next} (trouble {trouble:.2})");
        self.toast(why);
        self.play_version(next);
        true
    }

    fn live_was_playing(&self) -> bool {
        self.playing.get().is_some()
            && self.load_started.get().elapsed() > Duration::from_millis(1500)
            && self.ui().is_some_and(|ui| matches!(ui.global::<Now>().get_state(), PlayerState::Playing | PlayerState::Buffering))
    }

    fn watch_health(&self) {
        *self.health.borrow_mut() = StreamHealth::default();
        self.show_health(None);
        self.health_timer.start(slint::TimerMode::Repeated, Duration::from_millis(500), || post(|app| app.check_health()));
    }

    fn stop_watching_health(&self) {
        self.health_timer.stop();
        self.show_health(None);
    }

    fn check_health(&self) {
        if self.playing.get().is_none() {
            return self.stop_watching_health();
        }
        let Some(ui) = self.ui() else { return };
        let (state, frames) = {
            let v = self.video.borrow();
            let (Some(engine), Some(shared)) = (&v.engine, &v.shared) else { return };
            let Ok(status) = shared.status.lock() else { return };
            let state = status.state.clone();
            drop(status);
            (state, engine.frames())
        };
        let playing = state == PlayState::Playing;
        let watching = playing || matches!(state, PlayState::Buffering(_));
        // Nothing is drawn while minimized, which looks like a frozen picture.
        if !watching || ui.window().is_minimized() {
            return self.health.borrow_mut().pause();
        }
        let now = std::time::Instant::now();
        let report = self.health.borrow_mut().observe(now, playing, frames);
        self.show_health(Some(&report));
        if report.poor {
            self.leave_poor_version(report.trouble, now);
        }
    }

    /// Looks for a version that plays better, unless this one was picked by hand.
    fn leave_poor_version(&self, trouble: f32, now: std::time::Instant) {
        let Some(idx) = self.playing.get() else { return };
        let pinned = self.config.borrow().pinned_versions.contains_key(&self.library.borrow().order_key(idx));
        if pinned || self.hopper.borrow().resting(now) {
            return;
        }
        let moved = self.leave_version(trouble, "That version kept stopping. Trying another one.");
        let hopper = self.hopper.borrow();
        if hopper.resting(now) && (moved || hopper.has_choice()) {
            self.toast("Every version is struggling. This one did best, and your connection may be the cause.");
        }
    }

    fn show_health(&self, report: Option<&health::Report>) {
        let Some(ui) = self.ui() else { return };
        let now = ui.global::<Now>();
        now.set_health(match report.map(|r| r.level) {
            None => Health::Unknown,
            Some(health::Level::Stable) => Health::Stable,
            Some(health::Level::Unstable) => Health::Unstable,
            Some(health::Level::Stopped) => Health::Stopped,
        });
        now.set_health_detail(report.map(health_detail).unwrap_or_default().into());
    }

    pub(super) fn stop_playback(&self) {
        self.end_vod();
        if let Some(e) = self.video.borrow_mut().engine.as_mut() {
            e.stop();
        }
        self.playing.set(None);
        self.stop_watching_health();
        if let Some(ui) = self.ui() {
            let now = ui.global::<Now>();
            now.set_playing_id(-1);
            now.set_state(PlayerState::Idle);
        }
        self.mark_playing(-1);
        trim_memory();
    }

}
