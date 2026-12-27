package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.ContextMenuParams;
import io.vlinx.webview.MouseButton;
import io.vlinx.webview.spellcheck.Language;
import io.vlinx.webview.spellcheck.SpellChecker;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/** spellcheck.Language values and SpellChecker.isEnabled/enable/disable by their effect on a misspelled word. The custom dictionary is not touched. */
public final class SpellCheckSwitchAcceptance {
    private static int checks;
    private static Browser browser;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static String js(String script) {
        Object value = browser.mainFrame().orElseThrow().executeJavaScript(script);
        return String.valueOf(value);
    }

    private static void mouse(int x, int y, MouseButton button) throws Exception {
        browser.sendMouseMove(x, y, 0).get(5, TimeUnit.SECONDS);
        browser.sendMousePress(x, y, button, 1, 0).get(5, TimeUnit.SECONDS);
        Thread.sleep(60);
        browser.sendMouseRelease(x, y, button, 1, 0).get(5, TimeUnit.SECONDS);
    }

    private static int[] center(String id) {
        String[] parts = js("(function(){var r=document.getElementById('" + id + "').getBoundingClientRect();"
                + "return Math.round(r.left+r.width/2)+','+Math.round(r.top+r.height/2);})()").split(",");
        return new int[]{Integer.parseInt(parts[0]), Integer.parseInt(parts[1])};
    }

    /** Click into the editable box, then right click the word every second until the engine reports it (or the time runs out). */
    private static String misspelled(List<BrowserEvent> events, int seconds) throws Exception {
        browser.navigation().loadUrlAndWait("data:text/html,<div id=box contenteditable spellcheck=true style='font-size:20px'>This <span id=bad>sentense</span> here</div>");
        browser.focus();
        int[] box = center("box");
        mouse(box[0], box[1], MouseButton.LEFT);
        int[] bad = center("bad");
        String word = "";
        for (int i = 0; i < seconds && word.isEmpty(); i++) {
            Thread.sleep(1000);
            events.clear();
            mouse(bad[0], bad[1], MouseButton.RIGHT);
            for (int w = 0; w < 40 && events.stream().noneMatch(e -> e instanceof BrowserEvent.ContextMenuRequested); w++) Thread.sleep(50);
            word = events.stream().filter(e -> e instanceof BrowserEvent.ContextMenuRequested)
                    .map(e -> ((BrowserEvent.ContextMenuRequested) e).params()).map(ContextMenuParams::misspelledWord)
                    .filter(s -> !s.isEmpty()).findFirst().orElse("");
        }
        return word;
    }

    public static void main(String[] args) throws Exception {
        Language us = Language.of("EN", "us");
        check("Language.code / region are normalised", us.code().equals("en") && us.region().equals(java.util.Optional.of("US")));
        check("Language.toString is code-region", us.toString().equals("en-US") && Language.of("fr").toString().equals("fr")
                && Language.of("fr").region().isEmpty());
        check("Language.equals by tag", us.equals(Language.ENGLISH_US) && !us.equals(Language.ENGLISH_UK) && !us.equals("en-US"));
        check("Language.hashCode as in 9.5.0 (hash of the tag)", us.hashCode() == Objects.hash("en-US")
                && us.hashCode() == Language.ENGLISH_US.hashCode());

        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(400, 300).build());
        List<BrowserEvent> events = new CopyOnWriteArrayList<>();
        browser.addListener(events::add);
        try {
            SpellChecker checker = browser.spellChecker();
            checker.enable();
            check("enable: isEnabled true", checker.isEnabled());
            waitForSpellCheck();
            String on = misspelled(events, 15);
            System.out.println("OBSERVED with spell checking on: '" + on + "'");
            check("enable: a misspelled word is reported", on.equals("sentense"));
            checker.disable();
            check("disable: isEnabled false", !checker.isEnabled());
            String off = misspelled(events, 4);
            System.out.println("OBSERVED with spell checking off: '" + off + "'");
            check("disable: the same word is no longer reported", off.isEmpty());
            checker.enable();
            check("enable again: reported again", misspelled(events, 15).equals("sentense"));
        } finally {
            browser.close();
        }
        System.out.println("RESULT passed=" + checks + " failed=0");
    }

    /**
     * Linux checks spelling with Hunspell, whose dictionary is downloaded after spell checking is turned on; a page
     * loaded before it arrives stays unmarked even once it is there. Reload a probe page until a right click on its
     * misspelled word reports it (macOS and Windows use the system checker and pass the first time). About a minute at most.
     */
    private static void waitForSpellCheck() throws Exception {
        List<BrowserEvent> seen = new CopyOnWriteArrayList<>();
        java.util.function.Consumer<BrowserEvent> listener = seen::add;
        browser.addListener(listener);
        try {
            for (int load = 0; load < 15; load++) {
                browser.navigation().loadUrlAndWait("data:text/html,<div id=probe contenteditable spellcheck=true"
                        + " style='font-size:20px'><span id=start>This</span> <span id=word>sentense</span> here</div>");
                browser.focus();
                String[] xy = String.valueOf((Object) browser.mainFrame().orElseThrow().executeJavaScript(
                        "['start','word'].map(function(id){var r=document.getElementById(id).getBoundingClientRect();"
                                + "return Math.round(r.left+r.width/2)+','+Math.round(r.top+r.height/2);}).join(',')")).split(",");
                // Left click the correct word to focus the box, then right click the misspelled one once a second (checking
                // a fresh page takes a moment). The misspelled word is not the last one: Chromium leaves that unmarked.
                for (int click = 0; click < 4; click++) {
                    MouseButton button = click == 0 ? MouseButton.LEFT : MouseButton.RIGHT;
                    int x = Integer.parseInt(xy[click == 0 ? 0 : 2]), y = Integer.parseInt(xy[click == 0 ? 1 : 3]);
                    if (button == MouseButton.RIGHT) {
                        Thread.sleep(1000);
                        seen.clear();
                    }
                    browser.sendMouseMove(x, y, 0).get(5, TimeUnit.SECONDS);
                    browser.sendMousePress(x, y, button, 1, 0).get(5, TimeUnit.SECONDS);
                    Thread.sleep(60);
                    browser.sendMouseRelease(x, y, button, 1, 0).get(5, TimeUnit.SECONDS);
                    if (button == MouseButton.LEFT) continue;
                    for (int w = 0; w < 40 && seen.stream().noneMatch(e -> e instanceof BrowserEvent.ContextMenuRequested); w++) Thread.sleep(50);
                    if (seen.stream().filter(e -> e instanceof BrowserEvent.ContextMenuRequested)
                            .anyMatch(e -> !((BrowserEvent.ContextMenuRequested) e).params().misspelledWord().isEmpty())) {
                        if (load > 0) System.out.println("OBSERVED spell checking ready after " + load + " probe reloads");
                        return;
                    }
                }
            }
            System.out.println("OBSERVED spell checking still not ready after 15 probe loads");
        } finally {
            browser.removeListener(listener);
        }
    }
}
