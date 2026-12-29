#!/usr/bin/env python3
"""Host verification for RustGram Pixel Pets catalog, parity, localization, and renderer invariants."""
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
CATALOG_PATH = ROOT / "TMessagesProj/src/main/assets/pets/catalog.json"
LICENSE_PATH = ROOT / "TMessagesProj/src/main/assets/pets/LICENSE-claude-pets.txt"
WORKER_PETS = ROOT / "cloudflare-worker/src/pets.ts"
REGISTRY_KT = ROOT / "TMessagesProj/src/main/java/me/s0nd3r/rustgram/pet/PetRegistry.kt"
RENDERER_KT = ROOT / "TMessagesProj/src/main/java/me/s0nd3r/rustgram/pet/PetPixelRenderer.kt"
SYNC_KT = ROOT / "TMessagesProj/src/main/java/me/s0nd3r/rustgram/pet/PetSyncManager.kt"
RES_DIRS = [
    ROOT / "TMessagesProj/src/main/res-cherrygram/values/cg_strings.xml",
    ROOT / "TMessagesProj/src/main/res-cherrygram/values-ru/cg_strings.xml",
    ROOT / "TMessagesProj/src/main/res-cherrygram/values-uk/cg_strings.xml",
]

HEX_RE = re.compile(r"^#([0-9A-Fa-f]{6}|[0-9A-Fa-f]{8})$")


def main() -> None:
    assert LICENSE_PATH.exists(), "Missing claude-pets MIT license file"
    catalog = json.loads(CATALOG_PATH.read_text(encoding="utf-8"))
    assert catalog["defaultPetId"] == "clawd"
    pets = catalog["pets"]
    ids = [p["id"] for p in pets]
    assert len(ids) == len(set(ids)), "Duplicate pet IDs"
    assert ids[0] == "clawd", "Clawd must be first/default"
    expected_claude = {"cat", "chick", "dog", "slime", "bunny", "hamster", "penguin", "frog"}
    assert expected_claude.issubset(set(ids)), f"Missing claude-pets species: {expected_claude - set(ids)}"

    needed_keys = set()
    for p in pets:
        assert p["available"] is True
        assert p["assetVersion"] >= 1
        assert HEX_RE.match(p["accentColor"]), f"Bad accent color in {p['id']}"
        needed_keys.add(p["nameKey"])
        needed_keys.add(p["descKey"])
        states = p["supportedStates"]
        assert "eating" not in states, f"{p['id']} must not fabricate missing eating animation"
        if p["id"] != "clawd":
            assert "jump" not in states, f"{p['id']} must not fabricate missing jump animation"
            assert p["big"]["w"] == 12 and p["big"]["h"] == 12
            assert p["mini"]["w"] == 8 and p["mini"]["h"] == 8
        else:
            assert p["isDefault"] is True
            assert "jump" in states
        for size_key in ("big", "mini"):
            ss = p[size_key]
            for st in states:
                frames = ss["frames"].get(st, [])
                assert frames, f"{p['id']}.{size_key}.{st} has no frames"
                for f in frames:
                    assert f["w"] > 0 and f["h"] > 0 and f["d"] >= 40
                    assert f["s"], f"Empty spans in {p['id']}.{size_key}.{st}"
                    for x, y, w, col in f["s"]:
                        assert x >= 0 and y >= 0 and w > 0 and x + w <= f["w"] and y < f["h"], (
                            f"Out-of-bounds span in {p['id']}.{size_key}.{st}: {(x, y, w)} vs {(f['w'], f['h'])}"
                        )
                        assert HEX_RE.match(col), f"Invalid hex color {col}"

    # Verify Worker catalog parity
    worker_src = WORKER_PETS.read_text(encoding="utf-8")
    m = re.search(r"ALLOWED_PET_IDS[^=]+=\s*new Set\(\[([\s\S]*?)\]\);", worker_src)
    assert m, "ALLOWED_PET_IDS not found in pets.ts"
    worker_ids = set(re.findall(r'"([a-z0-9_]+)"', m.group(1)))
    assert worker_ids == set(ids), f"Worker/Android pet mismatch: {worker_ids} vs {set(ids)}"

    # Verify PetRegistry cold-start fallback parity
    reg_src = REGISTRY_KT.read_text(encoding="utf-8")
    rm = re.search(r"KNOWN_BUILTIN_IDS\s*=\s*setOf\(([\s\S]*?)\)", reg_src)
    assert rm, "KNOWN_BUILTIN_IDS not found"
    builtin_ids = set(re.findall(r'"([a-z0-9_]+)"', rm.group(1)))
    assert builtin_ids == set(ids), f"KNOWN_BUILTIN_IDS mismatch: {builtin_ids} vs {set(ids)}"

    # Verify pixel-perfect renderer invariants
    rend_src = RENDERER_KT.read_text(encoding="utf-8")
    assert "isAntiAlias = false" in rend_src
    assert "isFilterBitmap = false" in rend_src
    assert "isDither = false" in rend_src
    assert "isAntiAlias = true" not in rend_src
    assert "isFilterBitmap = true" not in rend_src

    # Verify sync invariants
    sync_src = SYNC_KT.read_text(encoding="utf-8")
    for token in ("forOwnerUid", "If-None-Match", "res.code == 304", "res.code == 409", "inFlightUsers", "/pets/me", "/pets/users/", "/pets/batch"):
        assert token in sync_src, f"Missing sync contract token: {token}"

    # Verify localization keys across en, ru, uk
    required_ui_keys = {
        "RG_Pets_Title", "RG_Pets_Available", "RG_Pets_Select", "RG_Pets_Selected",
        "RG_Pets_Settings", "RG_Pets_Loading", "RG_Pets_Empty", "RG_Pets_LoadError",
        "RG_Pets_Retry", "RG_Pets_Sync_Synced", "RG_Pets_Sync_Offline", "RG_Pets_Sync_Error",
        "RG_Pets_ShowProfile", "RG_Pets_ShowChats", "RG_Pets_ShowDialogs", "RG_Pets_ShowOthers",
        "RG_Pets_AnimEnabled", "RG_Pets_AnimSpeed", "RG_Pets_ExtraAnims", "RG_Pets_ReduceMotion",
        "RG_Pets_EcoMode", "RG_Pets_PauseOffscreen", "RG_Pets_MaxConcurrent",
        "RG_Pet_State_Idle", "RG_Pet_State_Blink", "RG_Pet_State_Walk", "RG_Pet_State_Sleep",
        "RG_Pet_State_Happy", "RG_Pet_State_Eating", "RG_Pet_State_Jump", "RG_Pet_State_Love",
        "RG_Pet_State_Tear",
    } | needed_keys
    for res_file in RES_DIRS:
        text = res_file.read_text(encoding="utf-8")
        defined = set(re.findall(r'<string name="([^"]+)">', text))
        missing = sorted(required_ui_keys - defined)
        assert not missing, f"Missing keys in {res_file.name}: {missing}"

    print(f"OK: {len(ids)} pets, {len(required_ui_keys)} localized keys x 3 locales, worker & renderer invariants verified")


if __name__ == "__main__":
    main()
