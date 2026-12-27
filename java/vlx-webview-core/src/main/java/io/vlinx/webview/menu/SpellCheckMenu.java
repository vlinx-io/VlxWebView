package io.vlinx.webview.menu;

import java.util.List;

/** Spell-check context information when right-clicking a misspelled word. Corresponds to JxBrowser's {@code com.teamdev.jxbrowser.menu.SpellCheckMenu}. */
public interface SpellCheckMenu {

    /** Returns the misspelled word, or an empty string if the click did not target a misspelled word. */
    String misspelledWord();

    /** Returns an unmodifiable list of replacement suggestions from the dictionary (possibly empty). */
    List<String> dictionarySuggestions();

    /** Returns the localized label for the "Add to Dictionary" menu item, or an empty string if not applicable. */
    String addToDictionaryMenuItemText();
}
