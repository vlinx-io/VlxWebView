package io.vlinx.webview.dialog;

/**
 * Parameters of a JavaScript dialog requested by a page. Consolidates the fields of JxBrowser's
 * {@code AlertCallback.Params}, {@code ConfirmCallback.Params}, {@code PromptCallback.Params},
 * and {@code BeforeUnloadCallback.Params} into a single record.
 *
 * @param id          internal dialog correlation ID used when sending the response
 * @param type        kind of dialog requested
 * @param url         originating page URL, or empty for {@link JsDialogType#BEFORE_UNLOAD}
 * @param message     dialog message supplied by the page
 * @param defaultText initial input value for {@link JsDialogType#PROMPT}, or empty for other types
 * @param reload      for {@link JsDialogType#BEFORE_UNLOAD}, {@code true} when triggered by a reload rather than navigation
 */
public record JsDialogRequest(long id, JsDialogType type, String url, String message,
                              String defaultText, boolean reload) {
}
