#!/usr/bin/env python3
"""Compile and exercise production ad boundaries with captured offline callbacks.

Only Android/UI/transport collaborators are faked. Production getters, callbacks,
queue, support-screen lifecycle, and policy methods are extracted unchanged.
No network, device, Gradle build, or server premium mutation is involved.
"""
from pathlib import Path
import re
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
JAVA = ROOT / "TMessagesProj/src/main/java"


def source(path):
    return (JAVA / path).read_text()


def block(text, signature):
    start = text.index(signature)
    opening = text.index("{", start)
    # Ignore braces inside strings/comments while retaining the exact source.
    tokens = re.finditer(r'"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|//[^\n]*|/\*[\s\S]*?\*/|[{}]', text[opening:])
    depth = 0
    for token in tokens:
        if token.group() == "{":
            depth += 1
        elif token.group() == "}":
            depth -= 1
            if depth == 0:
                return text[start:opening + token.end()]
    raise AssertionError(signature)


mc = source("org/telegram/messenger/MessagesController.java")
news = source("org/telegram/ui/NewsAds.java")
gram = source("uz/unnarsx/cherrygram/donates/adsgram/NewsAdsGram.java")
screen = source("uz/unnarsx/cherrygram/donates/adsgram/AdsScreen.java")
video = source("org/telegram/messenger/video/VideoAds.java")
search = source("org/telegram/ui/Adapters/DialogsSearchAdapter.java")
activity = source("org/telegram/ui/NewsActivity.java")
adapter = source("org/telegram/ui/Components/UniversalAdapter.java")

parts = {
    "MC": "\n".join(block(mc, sig) for sig in (
        "public static void refreshLocalPremium()", "public static long getLocalPremiumAdsGeneration()",
        "public boolean isSponsoredDisabled()", "public SponsoredMessagesInfo getSponsoredMessages(long dialogId)",
        "public SponsoredMessagesInfo getSponsoredMessagesForADSgram(long dialogId)",
        "private void requestAdsGramAd(")),
    "NEWS_AD": block(news, "public static class Ad"),
    "NEWS_QUEUE": block(news, "public static class Queue"),
    "NEWS_GRAM": block(gram, "public class NewsAdsGram").replace("public class NewsAdsGram", "static class NewsAdsGram", 1),
    "SCREEN": block(screen, "public class AdsScreen").replace("public class AdsScreen", "static class AdsScreen", 1),
    "VIDEO": "\n".join(block(video, sig) for sig in (
        "private boolean adsDisabled()", "public void didReceivedNotification(",
        "private void refreshAdsGeneration()",
        "private void init(", "private void load()", "private void schedule()", "public void setWaitingPaused(",
        "public void stop()", "private void stop(boolean removeObserver)",
        "private void stopAds(boolean removeObserver)",
        "public void logSponsoredShown(", "public void logSponsoredClicked(")),
    "SEARCH": "\n".join(block(search, sig) for sig in (
        "private void cancelSponsoredRequest()", "public void clearDisabledAds()",
        "public void seenSponsoredPeer(", "public void clickedSponsoredPeer(")),
    "SEARCH_REQUEST": search[search.index("        if (!TextUtils.equals(sponsoredQuery, query)) {"):search.index("        if (TextUtils.isEmpty(query)) {", search.index("public void searchDialogs("))],
    "FEED": "\n".join(block(activity, sig) for sig in (
        "private class AdRebuildAnchor",
        "private void rebuildWithoutAds(", "private void requestAds(", "private void placeAds(")),
    "ADAPTER_UPDATE": "\n".join(
        block(adapter, sig) for sig in ("public void update(boolean animated)",
            "private void updateInternal(boolean animated)",
            "private boolean isItemAnimatorRunning()", "private void scheduleDeferredUpdate()",
            "private void flushDeferredUpdate()")),
}
# The fixture compiles the real feed row builder's ad selection expression too.
parts["ROW_POLICY"] = re.search(r"int adDesign = .*?;", activity).group()

fixture = (ROOT / "Tools/tests/local_premium_ads/BoundaryTest.java.in").read_text()
for key, value in parts.items():
    fixture = fixture.replace("__" + key + "__", value)
# Only package qualifications change: collaborators are nested offline fakes.
fixture = fixture.replace("org.telegram.messenger.video.VideoAds", "VideoAds")
fixture = fixture.replace("me.s0nd3r.rustgram.features.RustChatEffectsConfig", "RustChatEffectsConfig")
assert not re.search(r"__[A-Z_]+__", fixture)
with tempfile.TemporaryDirectory(prefix="rustgram-local-premium-ads-") as directory:
    tmp = Path(directory)
    java = tmp / "LocalPremiumAdsBoundaryTest.java"
    java.write_text(fixture)
    subprocess.run(["javac", "-d", str(tmp), str(java)], check=True)
    subprocess.run(["java", "-ea", "-cp", str(tmp), "LocalPremiumAdsBoundaryTest"], check=True)
