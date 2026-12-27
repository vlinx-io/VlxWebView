package io.vlinx.webview.download;

/**
 * Metadata describing the target resource being downloaded. Corresponds to JxBrowser's
 * {@code com.teamdev.jxbrowser.download.DownloadTarget}, additionally exposing the original URL,
 * {@code Content-Disposition}, and total byte count.
 *
 * @param url                effective download URL (after redirects)
 * @param originalUrl        initial URL that triggered the download
 * @param suggestedFileName  file name suggested by the engine, derived from Content-Disposition or the last URL segment
 * @param mimeType           content MIME type, or empty if omitted by the server
 * @param contentDisposition raw Content-Disposition header sent by the server, or empty if absent
 * @param totalBytes         total size in bytes, or -1 if the server did not specify a content length
 */
public record DownloadTarget(String url, String originalUrl, String suggestedFileName,
                             io.vlinx.webview.net.MimeType mimeType, String contentDisposition, long totalBytes) {
}
