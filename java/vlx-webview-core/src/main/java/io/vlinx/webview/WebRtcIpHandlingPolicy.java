package io.vlinx.webview;

/** Policy controlling which local IP addresses WebRTC exposes, corresponding to Chromium's {@code webrtc.ip_handling_policy} preference. */
public enum WebRtcIpHandlingPolicy {
    DEFAULT("default"),
    DEFAULT_PUBLIC_INTERFACES_ONLY("default_public_interface_only"),
    DEFAULT_PUBLIC_AND_PRIVATE_INTERFACES("default_public_and_private_interfaces"),
    DISABLE_NON_PROXIED_UDP("disable_non_proxied_udp");

    private final String value;

    WebRtcIpHandlingPolicy(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    public static WebRtcIpHandlingPolicy of(String value) {
        for (WebRtcIpHandlingPolicy policy : values()) {
            if (policy.value.equals(value)) {
                return policy;
            }
        }
        return DEFAULT;
    }
}
