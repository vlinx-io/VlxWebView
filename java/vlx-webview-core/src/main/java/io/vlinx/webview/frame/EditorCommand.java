package io.vlinx.webview.frame;

import io.vlinx.webview.ui.AbsoluteFontSize;
import io.vlinx.webview.ui.Color;
import io.vlinx.webview.ui.FontName;

import java.util.Objects;

/**
 * An editing command executed via {@link Frame#execute(EditorCommand)}. Operates on the currently
 * focused editable region ({@code contenteditable}, input, or textarea) and active selection in the page.
 *
 * <p>Execution follows three routes: clipboard and history commands (copy, cut, paste, delete,
 * select all, undo, redo) invoke the engine's native frame interface without requiring a user gesture;
 * commands exposed by Blink only at the key-binding layer (word movement, page scrolling, line selection,
 * etc.) are dispatched to the focused frame via DevTools; all remaining formatting commands execute
 * through {@code document.execCommand}.
 */
public final class EditorCommand {

    /** Command name. */
    public enum Name {
        BOLD("bold"), COPY(null, Route.FRAME), CREATE_LINK("createLink"), CUT(null, Route.FRAME),
        DELETE(null, Route.FRAME),
        DELETE_BACKWARD(null, Route.EDITING), DELETE_FORWARD(null, Route.EDITING),
        DELETE_TO_BEGINNING_OF_LINE(null, Route.EDITING), DELETE_WORD_BACKWARD(null, Route.EDITING),
        DELETE_WORD_FORWARD(null, Route.EDITING),
        INDENT("indent"),
        /** {@code execCommand} has no InsertNewline command; uses {@code insertHTML} to insert a line break. */
        INSERT_NEW_LINE("insertHTML"),
        INSERT_ORDERED_LIST("insertOrderedList"), INSERT_PARAGRAPH("insertParagraph"),
        /** {@code execCommand} has no InsertTab command; uses {@code insertText} to insert a tab character. */
        INSERT_TAB("insertText"),
        INSERT_UNORDERED_LIST("insertUnorderedList"),
        IGNORE_SPELLING(null, Route.EDITING),
        ITALIC("italic"), JUSTIFY_CENTER("justifyCenter"), JUSTIFY_FULL("justifyFull"),
        JUSTIFY_LEFT("justifyLeft"), JUSTIFY_RIGHT("justifyRight"),
        MOVE_PAGE_UP(null, Route.EDITING), MOVE_PAGE_DOWN(null, Route.EDITING),
        MOVE_WORD_LEFT(null, Route.EDITING), MOVE_WORD_LEFT_AND_MODIFY_SELECTION(null, Route.EDITING),
        MOVE_WORD_RIGHT(null, Route.EDITING), MOVE_WORD_RIGHT_AND_MODIFY_SELECTION(null, Route.EDITING),
        MOVE_TO_BEGINNING_OF_LINE(null, Route.EDITING),
        MOVE_TO_BEGINNING_OF_LINE_AND_MODIFY_SELECTION(null, Route.EDITING),
        MOVE_TO_END_OF_LINE(null, Route.EDITING), MOVE_TO_END_OF_LINE_AND_MODIFY_SELECTION(null, Route.EDITING),
        OUTDENT("outdent"), PASTE(null, Route.FRAME), REDO(null, Route.FRAME),
        REMOVE_FORMAT("removeFormat"),
        SCROLL_PAGE_BACKWARD(null, Route.EDITING), SCROLL_PAGE_FORWARD(null, Route.EDITING),
        SCROLL_LINE_UP(null, Route.EDITING), SCROLL_LINE_DOWN(null, Route.EDITING),
        SCROLL_TO_BEGINNING_OF_DOCUMENT(null, Route.EDITING), SCROLL_TO_END_OF_DOCUMENT(null, Route.EDITING),
        SELECT_ALL(null, Route.FRAME),
        SELECT_LINE(null, Route.EDITING), SELECT_PARAGRAPH(null, Route.EDITING),
        SELECT_SENTENCE(null, Route.EDITING), SELECT_WORD(null, Route.EDITING),
        STRIKETHROUGH("strikeThrough"), SUBSCRIPT("subscript"), SUPERSCRIPT("superscript"),
        /** {@code execCommand("bold")} already toggles bold formatting, identical to {@link #BOLD}. */
        TOGGLE_BOLD("bold"), TOGGLE_ITALIC("italic"), TOGGLE_UNDERLINE("underline"),
        UNDERLINE("underline"), UNDO(null, Route.FRAME), UNLINK("unlink"), UNSELECT("unselect"),
        BACKGROUND_COLOR("backColor"), FIND_STRING("findString"), FONT_SIZE("fontSize"),
        FONT_NAME("fontName"), FOREGROUND_COLOR("foreColor"), INSERT_IMAGE("insertImage"),
        INSERT_HTML("insertHTML"), INSERT_TEXT("insertText");

        /** Execution route for the command. */
        public enum Route {
            /** {@code document.execCommand} */
            EXEC_COMMAND,
            /** Engine frame interface ({@code CefFrame} Copy / Cut / Paste / Delete / SelectAll / Undo / Redo) */
            FRAME,
            /**
             * Blink editing commands (word movement, page scrolling, line selection, etc.) that are not
             * reachable via {@code document.execCommand}, dispatched to the focused frame via DevTools
             * {@code Input.dispatchKeyEvent} with {@code commands}
             */
            EDITING,
            /** Unsupported route (reserved; currently unused) */
            NONE
        }

        private final String domCommand;
        private final Route route;

        Name(String domCommand) {
            this(domCommand, Route.EXEC_COMMAND);
        }

        Name(String domCommand, Route route) {
            this.domCommand = domCommand;
            this.route = route;
        }

        /** Command name passed to {@code document.execCommand}, or {@code null} if executed via another route. */
        public String domCommand() {
            return domCommand;
        }

        public Route route() {
            return route;
        }

        /** Returns whether this command has a valid execution route. All defined commands are supported. */
        public boolean isSupported() {
            return route != Route.NONE;
        }

        /** Blink editing command name in lowerCamelCase (e.g., {@code deleteWordBackward}); meaningful only for {@link Route#EDITING}. */
        public String editingCommand() {
            StringBuilder out = new StringBuilder();
            boolean upper = false;
            for (char c : name().toLowerCase().toCharArray()) {
                if (c == '_') { upper = true; continue; }
                out.append(upper ? Character.toUpperCase(c) : c);
                upper = false;
            }
            return out.toString();
        }

        /** Canonical Chromium editor command names (e.g., {@code Bold}, {@code BackColor}), in enum ordinal order. */
        private static final String[] VALUES = {
                "Bold", "Copy", "CreateLink", "Cut", "Delete", "DeleteBackward",
                "DeleteForward", "DeleteToBeginningOfLine", "DeleteWordBackward", "DeleteWordForward", "Indent", "InsertNewLine",
                "InsertOrderedList", "InsertParagraph", "InsertTab", "InsertUnorderedList", "IgnoreSpelling", "Italic",
                "JustifyCenter", "JustifyFull", "JustifyLeft", "JustifyRight", "MovePageUp", "MovePageDown",
                "MoveWordLeft", "MoveWordLeftAndModifySelection", "MoveWordRight", "MoveWordRightAndModifySelection", "MoveToBeginningOfLine", "MoveToBeginningOfLineAndModifySelection",
                "MoveToEndOfLine", "MoveToEndOfLineAndModifySelection", "Outdent", "Paste", "Redo", "RemoveFormat",
                "ScrollPageBackward", "ScrollPageForward", "ScrollLineUp", "ScrollLineDown", "ScrollToBeginningOfDocument", "ScrollToEndOfDocument",
                "SelectAll", "SelectLine", "SelectParagraph", "SelectSentence", "SelectWord", "Strikethrough",
                "Subscript", "Superscript", "ToggleBold", "ToggleItalic", "ToggleUnderline", "Underline",
                "Undo", "Unlink", "Unselect", "BackColor", "FindString", "FontSize",
                "FontName", "ForeColor", "InsertImage", "InsertHTML", "InsertText"
        };

        /** Canonical Chromium editor command name (e.g., {@code Bold}, {@code DeleteWordBackward}). See {@link #route()} for the execution path. */
        public String value() {
            return VALUES[ordinal()];
        }
    }

    private final Name name;
    private final String value;

    private EditorCommand(Name name, String value) {
        this.name = Objects.requireNonNull(name);
        this.value = value == null ? "" : value;
    }

    public Name name() {
        return name;
    }

    /** Optional command argument (link URL, color, font size level, or text to insert); empty string when unused. */
    public String value() {
        return value;
    }

    @Override
    public String toString() {
        return value.isEmpty() ? name.toString() : name + "(" + value + ")";
    }

    public static EditorCommand bold() {
        return new EditorCommand(Name.BOLD, null);
    }

    public static EditorCommand copy() {
        return new EditorCommand(Name.COPY, null);
    }

    public static EditorCommand cut() {
        return new EditorCommand(Name.CUT, null);
    }

    public static EditorCommand delete() {
        return new EditorCommand(Name.DELETE, null);
    }

    public static EditorCommand insertNewLine() {
        return new EditorCommand(Name.INSERT_NEW_LINE, "<br>");
    }

    public static EditorCommand insertParagraph() {
        return new EditorCommand(Name.INSERT_PARAGRAPH, null);
    }

    public static EditorCommand insertTab() {
        return new EditorCommand(Name.INSERT_TAB, "\t");
    }

    /** Deletes one character backward from the caret. */
    public static EditorCommand deleteBackward() {
        return new EditorCommand(Name.DELETE_BACKWARD, null);
    }

    /** Deletes one character forward from the caret. */
    public static EditorCommand deleteForward() {
        return new EditorCommand(Name.DELETE_FORWARD, null);
    }

    /** Deletes from the caret to the beginning of the line. */
    public static EditorCommand deleteToBeginningOfLine() {
        return new EditorCommand(Name.DELETE_TO_BEGINNING_OF_LINE, null);
    }

    /** Deletes one word backward from the caret. */
    public static EditorCommand deleteWordBackward() {
        return new EditorCommand(Name.DELETE_WORD_BACKWARD, null);
    }

    /** Deletes one word forward from the caret. */
    public static EditorCommand deleteWordForward() {
        return new EditorCommand(Name.DELETE_WORD_FORWARD, null);
    }

    /** Ignores the current spelling error marker. */
    public static EditorCommand ignoreSpelling() {
        return new EditorCommand(Name.IGNORE_SPELLING, null);
    }

    /** Moves the caret up by one page. */
    public static EditorCommand movePageUp() {
        return new EditorCommand(Name.MOVE_PAGE_UP, null);
    }

    /** Moves the caret down by one page. */
    public static EditorCommand movePageDown() {
        return new EditorCommand(Name.MOVE_PAGE_DOWN, null);
    }

    /** Moves the caret one word to the left. */
    public static EditorCommand moveWordLeft() {
        return new EditorCommand(Name.MOVE_WORD_LEFT, null);
    }

    /** Extends the selection one word to the left. */
    public static EditorCommand moveWordLeftAndModifySelection() {
        return new EditorCommand(Name.MOVE_WORD_LEFT_AND_MODIFY_SELECTION, null);
    }

    /** Moves the caret one word to the right. */
    public static EditorCommand moveWordRight() {
        return new EditorCommand(Name.MOVE_WORD_RIGHT, null);
    }

    /** Extends the selection one word to the right. */
    public static EditorCommand moveWordRightAndModifySelection() {
        return new EditorCommand(Name.MOVE_WORD_RIGHT_AND_MODIFY_SELECTION, null);
    }

    /** Moves the caret to the beginning of the line. */
    public static EditorCommand moveToBeginningOfLine() {
        return new EditorCommand(Name.MOVE_TO_BEGINNING_OF_LINE, null);
    }

    /** Extends the selection to the beginning of the line. */
    public static EditorCommand moveToBeginningOfLineAndModifySelection() {
        return new EditorCommand(Name.MOVE_TO_BEGINNING_OF_LINE_AND_MODIFY_SELECTION, null);
    }

    /** Moves the caret to the end of the line. */
    public static EditorCommand moveToEndOfLine() {
        return new EditorCommand(Name.MOVE_TO_END_OF_LINE, null);
    }

    /** Extends the selection to the end of the line. */
    public static EditorCommand moveToEndOfLineAndModifySelection() {
        return new EditorCommand(Name.MOVE_TO_END_OF_LINE_AND_MODIFY_SELECTION, null);
    }

    /** Scrolls backward by one page. */
    public static EditorCommand scrollPageBackward() {
        return new EditorCommand(Name.SCROLL_PAGE_BACKWARD, null);
    }

    /** Scrolls forward by one page. */
    public static EditorCommand scrollPageForward() {
        return new EditorCommand(Name.SCROLL_PAGE_FORWARD, null);
    }

    /** Scrolls up by one line. */
    public static EditorCommand scrollLineUp() {
        return new EditorCommand(Name.SCROLL_LINE_UP, null);
    }

    /** Scrolls down by one line. */
    public static EditorCommand scrollLineDown() {
        return new EditorCommand(Name.SCROLL_LINE_DOWN, null);
    }

    /** Scrolls to the beginning of the document. */
    public static EditorCommand scrollToBeginningOfDocument() {
        return new EditorCommand(Name.SCROLL_TO_BEGINNING_OF_DOCUMENT, null);
    }

    /** Scrolls to the end of the document. */
    public static EditorCommand scrollToEndOfDocument() {
        return new EditorCommand(Name.SCROLL_TO_END_OF_DOCUMENT, null);
    }

    /** Selects the line containing the caret. */
    public static EditorCommand selectLine() {
        return new EditorCommand(Name.SELECT_LINE, null);
    }

    /** Selects the paragraph containing the caret. */
    public static EditorCommand selectParagraph() {
        return new EditorCommand(Name.SELECT_PARAGRAPH, null);
    }

    /** Selects the sentence containing the caret. */
    public static EditorCommand selectSentence() {
        return new EditorCommand(Name.SELECT_SENTENCE, null);
    }

    /** Selects the word containing the caret. */
    public static EditorCommand selectWord() {
        return new EditorCommand(Name.SELECT_WORD, null);
    }

    public static EditorCommand italic() {
        return new EditorCommand(Name.ITALIC, null);
    }

    public static EditorCommand paste() {
        return new EditorCommand(Name.PASTE, null);
    }

    public static EditorCommand redo() {
        return new EditorCommand(Name.REDO, null);
    }

    public static EditorCommand selectAll() {
        return new EditorCommand(Name.SELECT_ALL, null);
    }

    public static EditorCommand toggleBold() {
        return new EditorCommand(Name.TOGGLE_BOLD, null);
    }

    public static EditorCommand toggleItalic() {
        return new EditorCommand(Name.TOGGLE_ITALIC, null);
    }

    public static EditorCommand toggleUnderline() {
        return new EditorCommand(Name.TOGGLE_UNDERLINE, null);
    }

    public static EditorCommand underline() {
        return new EditorCommand(Name.UNDERLINE, null);
    }

    public static EditorCommand undo() {
        return new EditorCommand(Name.UNDO, null);
    }

    public static EditorCommand unselect() {
        return new EditorCommand(Name.UNSELECT, null);
    }

    public static EditorCommand strikethrough() {
        return new EditorCommand(Name.STRIKETHROUGH, null);
    }

    public static EditorCommand superscript() {
        return new EditorCommand(Name.SUPERSCRIPT, null);
    }

    public static EditorCommand subscript() {
        return new EditorCommand(Name.SUBSCRIPT, null);
    }

    public static EditorCommand removeFormat() {
        return new EditorCommand(Name.REMOVE_FORMAT, null);
    }

    public static EditorCommand unlink() {
        return new EditorCommand(Name.UNLINK, null);
    }

    public static EditorCommand justifyCenter() {
        return new EditorCommand(Name.JUSTIFY_CENTER, null);
    }

    public static EditorCommand justifyFull() {
        return new EditorCommand(Name.JUSTIFY_FULL, null);
    }

    public static EditorCommand justifyLeft() {
        return new EditorCommand(Name.JUSTIFY_LEFT, null);
    }

    public static EditorCommand justifyRight() {
        return new EditorCommand(Name.JUSTIFY_RIGHT, null);
    }

    public static EditorCommand indent() {
        return new EditorCommand(Name.INDENT, null);
    }

    public static EditorCommand outdent() {
        return new EditorCommand(Name.OUTDENT, null);
    }

    public static EditorCommand insertOrderedList() {
        return new EditorCommand(Name.INSERT_ORDERED_LIST, null);
    }

    public static EditorCommand insertUnorderedList() {
        return new EditorCommand(Name.INSERT_UNORDERED_LIST, null);
    }

    public static EditorCommand backgroundColor(Color color) {
        return new EditorCommand(Name.BACKGROUND_COLOR, color.toHexRGB());
    }

    /** @param color CSS color value, such as {@code #ff0000} or {@code red} */
    public static EditorCommand backgroundColor(String color) {
        requireNonBlank(color);
        return new EditorCommand(Name.BACKGROUND_COLOR, color);
    }

    /** Finds and selects the specified text string within the page. */
    public static EditorCommand findText(String text) {
        if (text != null && text.isEmpty()) {
            throw new IllegalArgumentException("Search text must not be empty");
        }
        return new EditorCommand(Name.FIND_STRING, text);
    }

    public static EditorCommand fontSize(AbsoluteFontSize size) {
        return new EditorCommand(Name.FONT_SIZE, String.valueOf(size.level()));
    }

    public static EditorCommand fontName(FontName font) {
        return new EditorCommand(Name.FONT_NAME, font.value());
    }

    public static EditorCommand foregroundColor(Color color) {
        return new EditorCommand(Name.FOREGROUND_COLOR, color.toHexRGB());
    }

    public static EditorCommand foregroundColor(String color) {
        requireNonBlank(color);
        return new EditorCommand(Name.FOREGROUND_COLOR, color);
    }

    public static EditorCommand insertImage(String url) {
        requireNonBlank(url);
        return new EditorCommand(Name.INSERT_IMAGE, url);
    }

    public static EditorCommand insertHtml(String html) {
        requireNonBlank(html);
        return new EditorCommand(Name.INSERT_HTML, html);
    }

    public static EditorCommand insertText(String text) {
        return new EditorCommand(Name.INSERT_TEXT, text);
    }

    public static EditorCommand createLink(String url) {
        requireNonBlank(url);
        return new EditorCommand(Name.CREATE_LINK, url);
    }

    private static void requireNonBlank(String value) {
        if (value != null && value.isBlank()) {
            throw new IllegalArgumentException("Command argument must not be empty or blank");
        }
    }
}
