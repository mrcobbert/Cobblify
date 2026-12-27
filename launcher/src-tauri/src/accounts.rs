//! The accounts Prism knows, and the one Cobblify launches as.
//!
//! PRIVACY: `accounts.json` holds live login tokens. This module only ever sees what
//! `prism::parse_accounts` lets through (its privacy note lists it), and sends the window
//! three things per account: id, name and the skin picture. A read that fails is
//! [`Read::Unreadable`], without a word of why: no error text may quote the file.
//!
//! The player's pick is the account's id in Cobblify's own preferences. Prism is told a name
//! (`--profile`) and takes the first account that has it, so a launch is only ever started
//! for an id found in the file in the same step, and only if that name leads Prism to it.

use std::path::Path;
use std::time::Duration;

use serde::Serialize;

use crate::prism::{self, PrismAccount};

const TRIES: u32 = 3;
const TRY_PAUSE: Duration = Duration::from_millis(100);

/// One read of Prism's account file. No `Debug`: nothing may print it.
pub enum Read {
    Accounts(Vec<PrismAccount>),
    /// Prism has no account file: nobody ever signed in.
    Missing,
    /// It cannot be read, or its format is one we do not know.
    Unreadable,
}

/// Prism replaces the file as a whole, so a failed read is tried again before it counts.
pub fn read(prism_data: &Path) -> Read {
    read_with(prism_data, &|| std::thread::sleep(TRY_PAUSE))
}

fn read_with(prism_data: &Path, pause: &dyn Fn()) -> Read {
    let path = prism::accounts_json(prism_data);
    let mut last = Read::Unreadable;
    for attempt in 0..TRIES {
        if attempt > 0 {
            pause();
        }
        last = match std::fs::read(&path) {
            Ok(bytes) => match prism::parse_accounts(&bytes) {
                Some(accounts) => return Read::Accounts(accounts),
                None => Read::Unreadable,
            },
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => Read::Missing,
            Err(_) => Read::Unreadable,
        };
    }
    last
}

/// An account the player can pick: online, owns the game, with an id and a name.
fn playable(a: &PrismAccount) -> Option<(&str, &str)> {
    (a.online && a.owns).then_some((a.id.as_deref()?, shown_name(a.name.as_deref()?)?))
}

/// 1 to 25 characters, none of them a control or text-direction mark.
fn shown_name(name: &str) -> Option<&str> {
    let odd = |c: char| {
        c.is_control() || matches!(c, '\u{200b}'..='\u{200f}' | '\u{2028}'..='\u{202e}' | '\u{2060}'..='\u{206f}' | '\u{feff}')
    };
    (!name.trim().is_empty() && name.chars().count() <= 25 && !name.chars().any(odd)).then_some(name)
}

/// Who a launch plays as.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Who {
    /// `profile`: the name to give Prism; `None` when Prism's own default already is this
    /// account and its name would lead Prism to another one.
    Account { id: String, profile: Option<String> },
    /// Nobody was ever picked and there is nobody to name: Prism decides, as before.
    Prism,
    /// The picked account is not in Prism any more.
    Gone,
    /// Somebody was picked, and the file cannot be read to find them.
    Unreadable,
}

/// The table of PLAN section 1. A pick always comes first.
pub fn who(read: &Read, picked: Option<&str>) -> Who {
    let accounts = match (read, picked) {
        (Read::Accounts(accounts), _) => accounts,
        (Read::Missing, Some(_)) => return Who::Gone,
        (Read::Unreadable, Some(_)) => return Who::Unreadable,
        (_, None) => return Who::Prism,
    };
    // Prism takes the first account with the name, whatever kind it is.
    let leads_to = |id: &str, name: &str| {
        accounts.iter().find(|a| a.name.as_deref() == Some(name)).and_then(|a| a.id.as_deref()) == Some(id)
    };
    let named = |a: &PrismAccount| {
        playable(a).filter(|(id, name)| leads_to(id, name)).map(|(id, name)| Who::Account { id: id.into(), profile: Some(name.into()) })
    };
    if let Some(picked) = picked {
        return accounts.iter().filter(|a| a.id.as_deref() == Some(picked)).find_map(named).unwrap_or(Who::Gone);
    }
    if let Some(active) = accounts.iter().find(|a| a.active && a.online && a.owns) {
        return match playable(active) {
            Some((id, _)) => named(active).unwrap_or(Who::Account { id: id.into(), profile: None }),
            None => Who::Prism,
        };
    }
    accounts.iter().find_map(named).unwrap_or(Who::Prism)
}

#[derive(Clone, Serialize)]
pub struct AccountView {
    pub id: String,
    pub name: String,
    /// The skin as a base64 PNG, as Prism keeps it; the window draws the face from it.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub skin: Option<String>,
}

/// What the window shows. `me` is the id a launch would play as.
#[derive(Clone, Serialize)]
pub struct AccountsView {
    pub state: &'static str,
    pub accounts: Vec<AccountView>,
    pub me: Option<String>,
}

pub fn view(read: &Read, picked: Option<&str>) -> AccountsView {
    let accounts = match read {
        Read::Accounts(all) => all
            .iter()
            .filter_map(|a| playable(a).map(|(id, name)| AccountView { id: id.into(), name: name.into(), skin: a.skin.clone() }))
            .collect(),
        _ => Vec::new(),
    };
    let (state, me) = match who(read, picked) {
        Who::Account { id, .. } => ("ready", Some(id)),
        Who::Prism => ("none", None),
        Who::Gone => ("gone", None),
        Who::Unreadable => ("unreadable", None),
    };
    AccountsView { state, accounts, me }
}

/// The names and ids of every account, for `report.rs` to take out of a report; `None` when they
/// cannot be known.
pub fn own_words(read: &Read) -> Option<Vec<String>> {
    match read {
        Read::Accounts(all) => Some(all.iter().flat_map(|a| [a.name.clone(), a.id.clone()]).flatten().collect()),
        Read::Missing => Some(Vec::new()),
        Read::Unreadable => None,
    }
}

/// The names of the accounts a launch saw and of those there are now: one that left Prism since is
/// still taken out. `None` when neither is known.
pub fn ever_own(at_launch: Option<Vec<String>>, now: Option<Vec<String>>) -> Option<Vec<String>> {
    (at_launch.is_some() || now.is_some()).then(|| at_launch.into_iter().chain(now).flatten().collect())
}

/// Whether `id` can be picked now.
pub fn can_pick(read: &Read, id: &str) -> bool {
    matches!(who(read, Some(id)), Who::Account { .. })
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::Cell;

    const A: &str = "0123456789abcdef0123456789abcdef";
    const B: &str = "fedcba9876543210fedcba9876543210";
    const C: &str = "00000000000000000000000000000001";

    fn account(id: &str, name: &str, active: bool) -> String {
        format!(
            r#"{{"type":"MSA","active":{active},"profile":{{"id":"{id}","name":"{name}"}},"entitlement":{{"ownsMinecraft":true}}}}"#
        )
    }
    fn offline(id: &str, name: &str) -> String {
        format!(r#"{{"type":"Offline","profile":{{"id":"{id}","name":"{name}"}},"entitlement":{{"ownsMinecraft":true}}}}"#)
    }
    fn file(accounts: &[String]) -> Read {
        let json = format!(r#"{{"formatVersion":3,"accounts":[{}]}}"#, accounts.join(","));
        Read::Accounts(prism::parse_accounts(json.as_bytes()).expect("a readable file"))
    }
    fn plays(id: &str, name: &str) -> Who {
        Who::Account { id: id.into(), profile: Some(name.into()) }
    }

    #[test]
    fn a_pick_comes_before_everything() {
        let read = file(&[account(A, "One", true), account(B, "Two", false)]);
        assert_eq!(who(&read, Some(B)), plays(B, "Two"));
        assert_eq!(who(&read, Some(A)), plays(A, "One"));
        // Found by id: a new name is simply the name now.
        assert_eq!(who(&file(&[account(B, "Renamed", false)]), Some(B)), plays(B, "Renamed"));
    }

    #[test]
    fn a_pick_that_cannot_be_confirmed_starts_nothing() {
        let gone = [file(&[account(A, "One", true)]), file(&[]), Read::Missing];
        for read in &gone {
            assert_eq!(who(read, Some(B)), Who::Gone);
        }
        assert_eq!(who(&Read::Unreadable, Some(B)), Who::Unreadable);
        // Still there, but offline now, or without the game.
        assert_eq!(who(&file(&[offline(B, "Two")]), Some(B)), Who::Gone);
        let lost = account(B, "Two", false).replace("true", "false");
        assert_eq!(who(&file(&[lost]), Some(B)), Who::Gone);
    }

    /// Prism would start the first account with the name, so a taken name is no way to the pick.
    #[test]
    fn a_name_that_leads_prism_to_another_account_is_refused() {
        let taken = file(&[offline(C, "Two"), account(B, "Two", false)]);
        assert_eq!(who(&taken, Some(B)), Who::Gone);
        let after = file(&[account(B, "Two", false), offline(C, "Two")]);
        assert_eq!(who(&after, Some(B)), plays(B, "Two"));
        // Never picked: Prism's own default is that account, so no name is needed.
        let active = file(&[offline(C, "Two"), account(B, "Two", true)]);
        assert_eq!(who(&active, None), Who::Account { id: B.into(), profile: None });
    }

    #[test]
    fn never_picked_is_prisms_active_account_then_the_first() {
        assert_eq!(who(&file(&[account(A, "One", false), account(B, "Two", true)]), None), plays(B, "Two"));
        assert_eq!(who(&file(&[account(A, "One", false), account(B, "Two", false)]), None), plays(A, "One"));
        for read in [file(&[]), file(&[offline(C, "Three")]), Read::Missing, Read::Unreadable] {
            assert_eq!(who(&read, None), Who::Prism, "as before: Prism decides");
        }
        let odd = file(&[account(A, "One", false), account("no id", "Two", true)]);
        assert_eq!(who(&odd, None), Who::Prism, "an active account we cannot name is still Prism's own choice");
    }

    #[test]
    fn the_list_is_the_playable_accounts_in_prisms_order() {
        let read = file(&[account(B, "Two", false), offline(C, "Three"), account(A, "One", true)]);
        let v = view(&read, None);
        assert_eq!(v.accounts.iter().map(|a| a.name.as_str()).collect::<Vec<_>>(), ["Two", "One"]);
        assert_eq!((v.state, v.me.as_deref()), ("ready", Some(A)));
        assert_eq!(view(&read, Some(C)).state, "gone");
        assert_eq!(view(&Read::Unreadable, Some(A)).state, "unreadable");
        assert_eq!(view(&Read::Missing, None).state, "none");
        assert!(can_pick(&read, B) && !can_pick(&read, C) && !can_pick(&Read::Missing, B));
    }

    #[test]
    fn names_with_marks_that_change_the_reading_are_left_out() {
        for (name, ok) in [("Steve", true), ("小明", true), ("😀 fun", true), ("a\u{202e}b", false), ("\\u0007", false), (" ", false), (&"x".repeat(26), false)] {
            let read = file(&[account(A, name, true)]);
            assert_eq!(view(&read, None).accounts.len(), usize::from(ok), "{name:?}");
        }
    }

    #[test]
    fn a_failed_read_is_tried_three_times() {
        let dir = tempfile::tempdir().unwrap();
        let pauses = Cell::new(0);
        assert!(matches!(read_with(dir.path(), &|| pauses.set(pauses.get() + 1)), Read::Missing));
        assert_eq!(pauses.get(), 2);
        // Prism finishes writing between two tries.
        std::fs::write(prism::accounts_json(dir.path()), "{").unwrap();
        let write = || std::fs::write(prism::accounts_json(dir.path()), r#"{"formatVersion":3,"accounts":[]}"#).unwrap();
        assert!(matches!(read_with(dir.path(), &write), Read::Accounts(_)));
        std::fs::write(prism::accounts_json(dir.path()), r#"{"formatVersion":4,"accounts":[]}"#).unwrap();
        assert!(matches!(read_with(dir.path(), &|| ()), Read::Unreadable), "a format we do not know");
    }

    /// Every field that is not allowed out holds a marker; none may reach the window.
    #[test]
    fn nothing_but_id_name_and_skin_reaches_the_window() {
        let png = "iVBORw0KGgoAAAANSUhEUg==";
        let json = format!(
            r#"{{"formatVersion":3,"MARKER":"MARKER","accounts":[{{"type":"MSA","active":true,"msa-client-id":"MARKER",
            "msa":{{"token":"MARKER","refresh_token":"MARKER","extra":{{"a":"MARKER"}}}},"utoken":{{"token":"MARKER"}},"ygg":{{"token":"MARKER","iat":1}},
            "profile":{{"id":"{A}","name":"One","capes":[{{"id":"MARKER","data":"MARKER"}}],"skin":{{"id":"MARKER","url":"https://MARKER","variant":"MARKER","data":"{png}"}}}},
            "entitlement":{{"ownsMinecraft":true,"MARKER":"MARKER"}}}}]}}"#
        );
        let read = Read::Accounts(prism::parse_accounts(json.as_bytes()).unwrap());
        let out = serde_json::to_string(&view(&read, Some(A))).unwrap();
        assert!(!out.contains("MARKER"), "a marker got out");
        assert_eq!(out, format!(r#"{{"state":"ready","accounts":[{{"id":"{A}","name":"One","skin":"{png}"}}],"me":"{A}"}}"#));
        assert!(!format!("{:?}", who(&read, Some(A))).contains("MARKER"));
    }
}
