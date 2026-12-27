package io.vlinx.webview.card;

/**
 * Payment card network inferred automatically by the engine from the card number.
 */
public enum CreditCardNetwork {
    UNKNOWN,
    AMERICAN_EXPRESS,
    DINERS,
    DISCOVER,
    ELO,
    GENERIC,
    JCB,
    MASTER_CARD,
    MIR,
    TROY,
    UNION_PAY,
    VERVE,
    VISA;

    /** Maps an engine network identifier (such as {@code "visaCC"}) to an enum constant, defaulting to {@link #UNKNOWN}. */
    public static CreditCardNetwork fromIdentifier(String identifier) {
        if (identifier == null) {
            return UNKNOWN;
        }
        return switch (identifier) {
            case "americanExpressCC" -> AMERICAN_EXPRESS;
            case "dinersCC" -> DINERS;
            case "discoverCC" -> DISCOVER;
            case "eloCC" -> ELO;
            case "genericCC" -> GENERIC;
            case "jcbCC" -> JCB;
            case "masterCardCC" -> MASTER_CARD;
            case "mirCC" -> MIR;
            case "troyCC" -> TROY;
            case "unionPayCC" -> UNION_PAY;
            case "verveCC" -> VERVE;
            case "visaCC" -> VISA;
            default -> UNKNOWN;
        };
    }
}
