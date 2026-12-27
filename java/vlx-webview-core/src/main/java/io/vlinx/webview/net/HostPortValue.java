package io.vlinx.webview.net;

/** Value-based implementations of {@link Host}, {@link Port}, and {@link HostPort}, compared by value. */
record HostPortValue(Host host, Port port) implements HostPort {

    static HostPort of(String host, int port) {
        return new HostPortValue(new HostValue(host), new PortValue(port));
    }

    @Override
    public String toString() {
        return host.value() + ":" + port.value();
    }

    record HostValue(String value) implements Host {
        @Override
        public String toString() {
            return value;
        }
    }

    record PortValue(int value) implements Port {
        @Override
        public String toString() {
            return Integer.toString(value);
        }
    }
}
