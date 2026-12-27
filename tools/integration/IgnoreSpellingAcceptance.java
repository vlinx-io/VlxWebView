package io.vlinx.webview.integration;

import io.vlinx.webview.Browser;
import io.vlinx.webview.BrowserEvent;
import io.vlinx.webview.BrowserOptions;
import io.vlinx.webview.ContextMenuParams;
import io.vlinx.webview.MouseButton;
import io.vlinx.webview.frame.EditorCommand;
import io.vlinx.webview.frame.Frame;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * EditorCommand.ignoreSpelling() on a real misspelled word: before it, a right click on the word reports it as misspelled;
 * after selecting the word and executing the command, the marker is gone. The custom dictionary and the spell-check
 * switch are not touched.
 */
public final class IgnoreSpellingAcceptance {
    private static int checks;
    private static Browser browser;

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        System.out.println("PASS " + name);
        checks++;
    }

    private static boolean throwsType(Class<? extends Throwable> type, Runnable action) {
        try { action.run(); return false; } catch (RuntimeException e) { return type.isInstance(e); }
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

    /** Right click the element and return the misspelled word the engine reports there (empty if none). */
    private static String misspelledAt(List<BrowserEvent> events, String id) throws Exception {
        int[] at = center(id);
        events.clear();
        mouse(at[0], at[1], MouseButton.RIGHT);
        for (int w = 0; w < 40 && events.stream().noneMatch(e -> e instanceof BrowserEvent.ContextMenuRequested); w++) Thread.sleep(50);
        return events.stream().filter(e -> e instanceof BrowserEvent.ContextMenuRequested)
                .map(e -> ((BrowserEvent.ContextMenuRequested) e).params()).map(ContextMenuParams::misspelledWord)
                .findFirst().orElse("(no menu)");
    }

    public static void main(String[] args) throws Exception {
        check("ignoreSpelling(): name IGNORE_SPELLING, no value", EditorCommand.ignoreSpelling().name() == EditorCommand.Name.IGNORE_SPELLING
                && EditorCommand.ignoreSpelling().value().isEmpty());

        browser = Browser.launch(BrowserOptions.builder()
                .hostExecutable(BrowserOptions.defaultHostExecutable())
                .url("about:blank").size(500, 300).build());
        List<BrowserEvent> events = new CopyOnWriteArrayList<>();
        browser.addListener(events::add);
        try {
            browser.spellChecker().enable();
            waitForSpellCheck();
            browser.navigation().loadUrlAndWait("data:text/html,<div id=box contenteditable spellcheck=true style='font-size:20px'>"
                    + "This <span id=bad>sentense</span> and <span id=other>recieve</span> here</div>");
            browser.focus();
            int[] box = center("box");
            mouse(box[0], box[1], MouseButton.LEFT);
            String before = "";
            for (int i = 0; i < 15 && !before.equals("sentense"); i++) {
                Thread.sleep(1000);
                before = misspelledAt(events, "bad");
            }
            String otherBefore = misspelledAt(events, "other");
            System.out.println("OBSERVED before: '" + before + "' / '" + otherBefore + "'");
            check("before: both words are reported as misspelled", before.equals("sentense") && otherBefore.equals("recieve"));

            // Spelling suggestions: register the context menu callback, right-click the misspelled word, read suggestions from menu params, then close the menu.
            java.util.concurrent.CompletableFuture<List<String>> suggestions = new java.util.concurrent.CompletableFuture<>();
            browser.set(io.vlinx.webview.browser.callback.ShowContextMenuCallback.class, (params, tell) -> {
                suggestions.complete(params.spellCheckMenu().dictionarySuggestions());
                tell.close();
            });
            int[] at = center("bad");
            mouse(at[0], at[1], MouseButton.RIGHT);
            List<String> words = suggestions.get(10, TimeUnit.SECONDS);
            browser.remove(io.vlinx.webview.browser.callback.ShowContextMenuCallback.class);
            System.out.println("OBSERVED suggestions " + words);
            check("SpellCheckMenu.dictionarySuggestions: the engine's suggestions for 'sentense' include 'sentence'", words.contains("sentence"));
            check("dictionarySuggestions is immutable", throwsType(UnsupportedOperationException.class, () -> words.add("x")));

            js("(function(){var r=document.createRange();r.selectNodeContents(document.getElementById('bad'));"
                    + "var s=getSelection();s.removeAllRanges();s.addRange(r);})(); 0");
            Frame main = browser.mainFrame().orElseThrow();
            check("execute(ignoreSpelling()) is accepted", main.execute(EditorCommand.ignoreSpelling()));
            Thread.sleep(500);
            String after = misspelledAt(events, "bad");
            String otherAfter = misspelledAt(events, "other");
            System.out.println("OBSERVED after: '" + after + "' / '" + otherAfter + "'");
            check("after: the ignored word is no longer reported", after.isEmpty());
            check("after: another misspelled word is still reported", otherAfter.equals("recieve"));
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
