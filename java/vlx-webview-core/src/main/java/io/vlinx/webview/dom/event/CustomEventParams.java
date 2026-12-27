package io.vlinx.webview.dom.event;

import io.vlinx.webview.dom.Document;

import java.util.Objects;

/**
 * Parameters for constructing a DOM {@code CustomEvent} on the Java side.
 *
 * <p>The {@link #detail()} payload is serialized to JSON when dispatched to the page: {@code Map},
 * {@code List}, {@code String}, numeric, boolean, and {@code null} values are preserved as their
 * corresponding JSON types, while other objects are converted via {@code toString()}. JavaScript
 * listeners in the page read this value from {@code event.detail}.
 */
public interface CustomEventParams extends EventParams {

    static Builder newBuilder() {
        return new Builder();
    }

    /** Overload aligned with JxBrowser's signature; JSON serialization does not require {@code document}. */
    static Builder newBuilder(Document document) {
        return new Builder();
    }

    <T> T detail();

    final class Builder {

        private EventParams eventParams = EventParams.newBuilder().build();
        private Object detail;

        Builder() {
        }

        public Builder detail(Object value) {
            this.detail = value;
            return this;
        }

        public Builder eventParams(EventParams value) {
            this.eventParams = Objects.requireNonNull(value);
            return this;
        }

        public CustomEventParams build() {
            return new ParamsImpl.Custom(eventParams.isBubbles(), eventParams.isCancelable(),
                    detail);
        }
    }
}
