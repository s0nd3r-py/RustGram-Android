use super::KEY_MAP;
use crate::ios_lang::convert_ios_lang;
use serde_json::{json, Value};
use std::collections::BTreeSet;

#[test]
fn ios_lang_generated_map_is_sorted_and_unique() {
    assert!(KEY_MAP.len() > 3_000);
    assert!(KEY_MAP.windows(2).all(|pair| pair[0] < pair[1]));
    let unique = KEY_MAP.iter().copied().collect::<BTreeSet<_>>();
    assert_eq!(unique.len(), KEY_MAP.len());
}

#[test]
fn ios_lang_generated_map_has_source_verified_ui_pairs() {
    for pair in [
        ("Common.Cancel", "Cancel"),
        ("Common.OK", "OK"),
        ("Common.Search", "Search"),
        ("DialogList.Title", "Chats"),
        ("Conversation.InputTextPlaceholder", "TypeMessage"),
        ("DialogList.SavedMessages", "SavedMessages"),
        ("Conversation.typing", "Typing"),
        ("Calls.TabTitle", "Calls"),
        ("Settings.Title", "Settings"),
        ("Presence.online", "Online"),
    ] {
        assert!(KEY_MAP.contains(&pair), "missing reviewed pair {pair:?}");
    }
}

#[test]
fn ios_lang_real_public_custom_pack_preserves_decorative_unicode() {
    let fixture: Value = serde_json::from_str(include_str!(
        "../testdata/ios_lang_aestheticfonts.json"
    ))
    .unwrap();
    assert_eq!(fixture["lang_pack"], "ios");
    let converted: Value = serde_json::from_str(
        &convert_ios_lang(
            &fixture["strings"].to_string(),
            &json!({"Settings": "Settings"}).to_string(),
        )
        .unwrap(),
    )
    .unwrap();
    assert_eq!(converted["Settings"], fixture["strings"]["Settings.Title"]);
    assert!(converted["Settings"].as_str().unwrap().contains('𝓢'));
    assert!(converted["Settings"].as_str().unwrap().ends_with("⚙️"));
}
