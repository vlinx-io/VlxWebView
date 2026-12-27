package io.vlinx.webview.net.event;

import io.vlinx.webview.net.Network;

/** Common base interface for network events, corresponding to {@code com.teamdev.jxbrowser.net.event.NetworkEvent} in JxBrowser. */
public interface NetworkEvent {

    Network network();
}
