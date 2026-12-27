//! Backup server addresses: checks every address of a playlist and picks a
//! working one when the address in use stops answering.

use crate::playlist::{xtream, ServerHealth, Source, SourceKind};
use std::collections::HashMap;
use std::time::Instant;

/// An address that failed every check for this long is dropped.
pub const DROP_AFTER_SECS: i64 = 3 * 24 * 3600;

/// Checks one address of a playlist. Returns the response time in ms.
pub fn probe(source: &Source, origin: &str) -> Result<u32, String> {
    let started = Instant::now();
    match &source.kind {
        SourceKind::Xtream { username, password, .. } => {
            let account = xtream::Account::new(origin, username, password);
            account.check_login()?;
        }
        SourceKind::M3u { location } => {
            let from = source.origin().ok_or("not a server playlist")?;
            let url = crate::playlist::swap_origin(location, &from, origin).ok_or("not a server playlist")?;
            let head = crate::net::read_head(&url, 2048)?;
            if !head.trim_start_matches('\u{feff}').trim_start().starts_with("#EXTM3U") {
                return Err("the server didn't send a playlist".into());
            }
        }
    }
    Ok(started.elapsed().as_millis().min(u32::MAX as u128) as u32)
}

/// Checks every address of a playlist (in parallel, a few seconds at most).
pub fn check_all(source: &Source) -> HashMap<String, Result<u32, String>> {
    let origins = source.origins();
    let handles: Vec<_> = origins
        .into_iter()
        .map(|o| {
            let s = source.clone();
            std::thread::spawn(move || {
                let r = probe(&s, &o);
                (o, r)
            })
        })
        .collect();
    handles.into_iter().filter_map(|h| h.join().ok()).collect()
}

/// What a round of checks means for a playlist.
#[derive(Debug, Default, PartialEq)]
pub struct Outcome {
    /// Switch to this address.
    pub switch_to: Option<String>,
    /// Addresses dropped for failing too long.
    pub dropped: Vec<String>,
}

/// Records check results on the source and decides what to do. Never drops
/// the address in use or the last working one.
pub fn apply(source: &mut Source, results: &HashMap<String, Result<u32, String>>, now: i64) -> Outcome {
    for (origin, r) in results {
        let h = source.health.entry(origin.clone()).or_insert_with(ServerHealth::default);
        h.checked = now;
        match r {
            Ok(ms) => {
                h.ok = true;
                h.ms = *ms;
                h.failing_since = 0;
            }
            Err(_) => {
                if h.ok || h.failing_since == 0 {
                    h.failing_since = now;
                }
                h.ok = false;
            }
        }
    }

    let mut out = Outcome::default();
    let current = source.origin();
    let current_ok = current.as_ref().and_then(|c| source.health.get(c)).map(|h| h.ok).unwrap_or(true);
    if !current_ok {
        // The fastest working address.
        let best = source
            .origins()
            .into_iter()
            .filter(|o| Some(o) != current.as_ref())
            .filter_map(|o| source.health.get(&o).filter(|h| h.ok).map(|h| (h.ms, o)))
            .min();
        if let Some((_, to)) = best {
            source.switch_origin(&to);
            out.switch_to = Some(to);
        }
    }

    // Drop backups that have been dead for days, if something else works.
    let any_ok = source.health.values().any(|h| h.ok);
    if any_ok {
        let dead: Vec<String> = source
            .backups
            .iter()
            .filter(|b| source.health.get(*b).map(|h| !h.ok && h.failing_since > 0 && now - h.failing_since >= DROP_AFTER_SECS).unwrap_or(false))
            .cloned()
            .collect();
        for d in &dead {
            source.backups.retain(|b| b != d);
            source.health.remove(d);
        }
        out.dropped = dead;
    }
    // Forget results for addresses no longer listed.
    let known = source.origins();
    source.health.retain(|k, _| known.contains(k));
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn source() -> Source {
        Source {
            id: 1,
            name: "p".into(),
            kind: SourceKind::Xtream { server: "http://a:80".into(), username: "u".into(), password: "p".into() },
            channel_count: 0,
            updated_unix: 0,
            backups: vec!["http://b:80".into(), "http://c:80".into()],
            health: Default::default(),
        }
    }

    fn res(pairs: &[(&str, Option<u32>)]) -> HashMap<String, Result<u32, String>> {
        pairs.iter().map(|(o, r)| (o.to_string(), r.ok_or_else(|| "down".to_string()))).collect()
    }

    #[test]
    fn stays_while_current_works() {
        let mut s = source();
        let o = apply(&mut s, &res(&[("http://a:80", Some(300)), ("http://b:80", Some(50)), ("http://c:80", None)]), 1000);
        assert_eq!(o, Outcome::default());
        assert_eq!(s.origin().as_deref(), Some("http://a:80"));
    }

    #[test]
    fn switches_to_fastest_working() {
        let mut s = source();
        let o = apply(&mut s, &res(&[("http://a:80", None), ("http://b:80", Some(400)), ("http://c:80", Some(90))]), 1000);
        assert_eq!(o.switch_to.as_deref(), Some("http://c:80"));
        assert_eq!(s.origin().as_deref(), Some("http://c:80"));
        assert!(s.backups.contains(&"http://a:80".to_string()));
    }

    #[test]
    fn drops_only_after_days_and_never_when_all_fail() {
        let mut s = source();
        apply(&mut s, &res(&[("http://a:80", Some(10)), ("http://b:80", None), ("http://c:80", Some(10))]), 1000);
        let o = apply(&mut s, &res(&[("http://a:80", Some(10)), ("http://b:80", None), ("http://c:80", Some(10))]), 1000 + 3600);
        assert!(o.dropped.is_empty());
        let o = apply(&mut s, &res(&[("http://a:80", Some(10)), ("http://b:80", None), ("http://c:80", Some(10))]), 1000 + DROP_AFTER_SECS);
        assert_eq!(o.dropped, vec!["http://b:80".to_string()]);
        assert_eq!(s.backups, vec!["http://c:80".to_string()]);

        // Everything down: nothing switches, nothing is dropped.
        let mut s = source();
        apply(&mut s, &res(&[("http://a:80", None), ("http://b:80", None), ("http://c:80", None)]), 1000);
        let o = apply(&mut s, &res(&[("http://a:80", None), ("http://b:80", None), ("http://c:80", None)]), 1000 + DROP_AFTER_SECS * 2);
        assert_eq!(o, Outcome::default());
        assert_eq!(s.backups.len(), 2);
    }
}
