package io.vlinx.webview.net;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Complete User-Agent Client Hints metadata, including brands, platform, architecture, and device model.
 * Exposed to pages via {@code navigator.userAgentData} and sent to servers via {@code Sec-CH-UA-*} request headers.
 *
 * <p>This class is an immutable data carrier. Apply it via {@code Browser.userAgent(String, UserAgentData)}.
 */
public final class UserAgentData {

    private final List<UserAgentBrand> brands;
    private final List<String> formFactors;
    private final String fullVersion;
    private final String platform;
    private final String platformVersion;
    private final String architecture;
    private final String bitness;
    private final String model;
    private final boolean mobile;
    private final boolean wow64;

    private UserAgentData(Builder builder) {
        this.brands = List.copyOf(builder.brands);
        this.formFactors = List.copyOf(builder.formFactors);
        this.fullVersion = builder.fullVersion;
        this.platform = builder.platform;
        this.platformVersion = builder.platformVersion;
        this.architecture = builder.architecture;
        this.bitness = builder.bitness;
        this.model = builder.model;
        this.mobile = builder.mobile;
        this.wow64 = builder.wow64;
    }

    public static Builder newBuilder() {
        return new Builder();
    }

    public List<UserAgentBrand> brands() {
        return brands;
    }

    public List<String> formFactors() {
        return formFactors;
    }

    public String fullVersion() {
        return fullVersion;
    }

    public String platform() {
        return platform;
    }

    public String platformVersion() {
        return platformVersion;
    }

    public String architecture() {
        return architecture;
    }

    public String bitness() {
        return bitness;
    }

    public String model() {
        return model;
    }

    public boolean isMobile() {
        return mobile;
    }

    public boolean isWow64() {
        return wow64;
    }

    /** Serializes this metadata to the {@code userAgentMetadata} JSON object expected by DevTools {@code Emulation.setUserAgentOverride}. */
    public String toJson() {
        var map = new java.util.LinkedHashMap<String, Object>();
        var brandList = new ArrayList<Object>();
        for (UserAgentBrand brand : brands) {
            var item = new java.util.LinkedHashMap<String, Object>();
            item.put("brand", brand.name());
            item.put("version", brand.version());
            brandList.add(item);
        }
        map.put("brands", brandList);
        map.put("fullVersion", fullVersion);
        map.put("platform", platform);
        map.put("platformVersion", platformVersion);
        map.put("architecture", architecture);
        map.put("model", model);
        map.put("mobile", mobile);
        map.put("bitness", bitness);
        map.put("wow64", wow64);
        if (!formFactors.isEmpty()) {
            map.put("formFactors", formFactors);
        }
        return io.vlinx.webview.Json.stringify(map);
    }

    public static final class Builder {

        private final List<UserAgentBrand> brands = new ArrayList<>();
        private final List<String> formFactors = new ArrayList<>();
        private String fullVersion = "";
        private String platform = "";
        private String platformVersion = "";
        private String architecture = "";
        private String bitness = "";
        private String model = "";
        private boolean mobile;
        private boolean wow64;

        private Builder() {
        }

        public Builder addBrand(UserAgentBrand brand) {
            brands.add(Objects.requireNonNull(brand));
            return this;
        }

        public Builder addFormFactor(String formFactor) {
            formFactors.add(Objects.requireNonNull(formFactor));
            return this;
        }

        public Builder fullVersion(String value) {
            this.fullVersion = Objects.requireNonNull(value);
            return this;
        }

        public Builder platform(String value) {
            this.platform = Objects.requireNonNull(value);
            return this;
        }

        public Builder platformVersion(String value) {
            this.platformVersion = Objects.requireNonNull(value);
            return this;
        }

        public Builder architecture(String value) {
            this.architecture = Objects.requireNonNull(value);
            return this;
        }

        public Builder bitness(String value) {
            this.bitness = Objects.requireNonNull(value);
            return this;
        }

        public Builder model(String value) {
            this.model = Objects.requireNonNull(value);
            return this;
        }

        public Builder mobile(boolean value) {
            this.mobile = value;
            return this;
        }

        public Builder wow64(boolean value) {
            this.wow64 = value;
            return this;
        }

        public UserAgentData build() {
            return new UserAgentData(this);
        }
    }
}
