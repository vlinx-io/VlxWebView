package io.vlinx.webview.net;

/** Host and port of an address, corresponding to JxBrowser's {@code com.teamdev.jxbrowser.net.HostPort}. */
public interface HostPort {

    Host host();

    Port port();
}
