package io.vlinx.webview.print;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Immutable paper dimensions. Public width and height are reported in microns; unit-based factories convert using {@code float} precision. */
public final class PaperSize {
    public enum Unit { MILLIMETERS, INCHES, MICRONS }

    public static final PaperSize NA_5X7 = of(5.0f, 7.0f, Unit.INCHES, "5x7");
    public static final PaperSize NA_6X9 = of(6.0f, 9.0f, Unit.INCHES, "6x9");
    public static final PaperSize NA_7X9 = of(7.0f, 9.0f, Unit.INCHES, "7x9");
    public static final PaperSize NA_9X11 = of(9.0f, 11.0f, Unit.INCHES, "9x11");
    public static final PaperSize NA_10X11 = of(10.0f, 11.0f, Unit.INCHES, "10x11");
    public static final PaperSize NA_10X13 = of(10.0f, 13.0f, Unit.INCHES, "10x13");
    public static final PaperSize NA_10X14 = of(10.0f, 14.0f, Unit.INCHES, "10x14");
    public static final PaperSize NA_10X15 = of(10.0f, 15.0f, Unit.INCHES, "10x15");
    public static final PaperSize NA_11X12 = of(11.0f, 12.0f, Unit.INCHES, "11x12");
    public static final PaperSize NA_11X15 = of(11.0f, 15.0f, Unit.INCHES, "11x15");
    public static final PaperSize NA_12X19 = of(12.0f, 19.0f, Unit.INCHES, "12x19");
    public static final PaperSize NA_INDEX_3X5 = of(3.0f, 5.0f, Unit.INCHES, "Index 3x5");
    public static final PaperSize NA_INDEX_4X6 = of(4.0f, 6.0f, Unit.INCHES, "Index 4x6");
    public static final PaperSize NA_INDEX_4X6_EXT = of(6.0f, 8.0f, Unit.INCHES, "Index 4x6 ext");
    public static final PaperSize NA_INDEX_5X8 = of(5.0f, 8.0f, Unit.INCHES, "Index 5x8");
    public static final PaperSize NA_NUMBER_9 = of(3.875f, 8.875f, Unit.INCHES, "Envelope #9");
    public static final PaperSize NA_NUMBER_10 = of(4.125f, 9.5f, Unit.INCHES, "Envelope #10");
    public static final PaperSize NA_NUMBER_11 = of(4.5f, 10.375f, Unit.INCHES, "Envelope #11");
    public static final PaperSize NA_NUMBER_12 = of(4.75f, 11.0f, Unit.INCHES, "Envelope #12");
    public static final PaperSize NA_NUMBER_14 = of(5.0f, 11.5f, Unit.INCHES, "Envelope #14");
    public static final PaperSize NA_PERSONAL = of(3.625f, 6.5f, Unit.INCHES, "Personal");
    public static final PaperSize NA_MONARCH = of(3.875f, 7.5f, Unit.INCHES, "Monarch");
    public static final PaperSize NA_INVOICE = of(5.5f, 8.5f, Unit.INCHES, "Invoice");
    public static final PaperSize NA_EXECUTIVE = of(7.25f, 10.5f, Unit.INCHES, "Executive");
    public static final PaperSize NA_GOVT_LETTER = of(8.0f, 10.0f, Unit.INCHES, "Government Letter");
    public static final PaperSize NA_GOVT_LEGAL = of(8.0f, 13.0f, Unit.INCHES, "Government Legal");
    public static final PaperSize NA_QUARTO = of(8.5f, 10.829999923706055f, Unit.INCHES, "Quarto");
    public static final PaperSize NA_LETTER = of(8.5f, 11.0f, Unit.INCHES, "Letter");
    public static final PaperSize NA_LETTER_PLUS = of(8.5f, 12.6899995803833f, Unit.INCHES, "Letter plus");
    public static final PaperSize NA_LETTER_EXTRA = of(9.5f, 12.0f, Unit.INCHES, "Letter extra");
    public static final PaperSize NA_LEGAL = of(8.5f, 14.0f, Unit.INCHES, "Legal");
    public static final PaperSize NA_LEGAL_EXTRA = of(9.5f, 15.0f, Unit.INCHES, "Legal extra");
    public static final PaperSize NA_FANFOLD_EUR = of(8.5f, 12.0f, Unit.INCHES, "FanFold European");
    public static final PaperSize NA_FOOLSCAP = of(8.5f, 13.0f, Unit.INCHES, "FanFold German Legal");
    public static final PaperSize NA_FANFOLD_US = of(11.0f, 14.875f, Unit.INCHES, "FanFold US");
    public static final PaperSize NA_SUPER_A = of(8.9399995803833f, 14.0f, Unit.INCHES, "Super A");
    public static final PaperSize NA_SUPER_B = of(13.0f, 19.0f, Unit.INCHES, "Super B");
    public static final PaperSize NA_A2 = of(4.375f, 5.75f, Unit.INCHES, "A2");
    public static final PaperSize NA_ARCH_A = of(9.0f, 12.0f, Unit.INCHES, "Arch A");
    public static final PaperSize NA_ARCH_B = of(12.0f, 18.0f, Unit.INCHES, "Arch B");
    public static final PaperSize NA_ARCH_C = of(18.0f, 24.0f, Unit.INCHES, "Arch C");
    public static final PaperSize NA_ARCH_D = of(24.0f, 36.0f, Unit.INCHES, "Arch D");
    public static final PaperSize NA_ARCH_E = of(36.0f, 48.0f, Unit.INCHES, "Arch E");
    public static final PaperSize NA_C = of(17.0f, 22.0f, Unit.INCHES, "C");
    public static final PaperSize NA_C5 = of(6.5f, 9.5f, Unit.INCHES, "C5");
    public static final PaperSize NA_D = of(22.0f, 34.0f, Unit.INCHES, "D");
    public static final PaperSize NA_E = of(34.0f, 44.0f, Unit.INCHES, "E");
    public static final PaperSize NA_F = of(44.0f, 68.0f, Unit.INCHES, "F");
    public static final PaperSize NA_EDP = of(11.0f, 14.0f, Unit.INCHES, "EDP");
    public static final PaperSize NA_EUR_EDP = of(12.0f, 14.0f, Unit.INCHES, "European EDP");
    public static final PaperSize NA_LEDGER = of(11.0f, 17.0f, Unit.INCHES, "Tabloid");
    public static final PaperSize NA_B_PLUS = of(12.0f, 19.170000076293945f, Unit.INCHES, "B-plus");
    public static final PaperSize NA_ASME_F = of(28.0f, 40.0f, Unit.INCHES, "ASME F");
    public static final PaperSize NA_WIDE_FORMAT = of(30.0f, 42.0f, Unit.INCHES, "Wide format");
    public static final PaperSize PRC_1 = of(102.0f, 165.0f, Unit.MILLIMETERS, "prc1 Envelope");
    public static final PaperSize PRC_2 = of(102.0f, 176.0f, Unit.MILLIMETERS, "prc2 Envelope");
    public static final PaperSize PRC_3 = of(125.0f, 176.0f, Unit.MILLIMETERS, "prc3 Envelope");
    public static final PaperSize PRC_4 = of(110.0f, 208.0f, Unit.MILLIMETERS, "prc4 Envelope");
    public static final PaperSize PRC_5 = of(110.0f, 220.0f, Unit.MILLIMETERS, "prc5 Envelope");
    public static final PaperSize PRC_6 = of(120.0f, 230.0f, Unit.MILLIMETERS, "prc6 Envelope");
    public static final PaperSize PRC_7 = of(160.0f, 230.0f, Unit.MILLIMETERS, "prc7 Envelope");
    public static final PaperSize PRC_8 = of(120.0f, 309.0f, Unit.MILLIMETERS, "prc8 Envelope");
    public static final PaperSize PRC_10 = of(324.0f, 458.0f, Unit.MILLIMETERS, "prc10 Envelope");
    public static final PaperSize PRC_16K = of(146.0f, 215.0f, Unit.MILLIMETERS, "prc 16k");
    public static final PaperSize PRC_32K = of(97.0f, 151.0f, Unit.MILLIMETERS, "prc 32K");
    public static final PaperSize ROC_8K = of(10.75f, 15.5f, Unit.INCHES, "ROC 8K");
    public static final PaperSize ROC_16K = of(7.75f, 10.75f, Unit.INCHES, "ROC 16K");
    public static final PaperSize OM_JUURO_KU_KAI = of(198.0f, 275.0f, Unit.MILLIMETERS, "Juuro-ku-kai");
    public static final PaperSize OM_PA_KAI = of(267.0f, 389.0f, Unit.MILLIMETERS, "Pa-kai");
    public static final PaperSize OM_DAI_PA_KAI = of(275.0f, 395.0f, Unit.MILLIMETERS, "Dai-pa-kai");
    public static final PaperSize ISO_A0 = of(841.0f, 1189.0f, Unit.MILLIMETERS, "A0");
    public static final PaperSize ISO_A1 = of(594.0f, 841.0f, Unit.MILLIMETERS, "A1");
    public static final PaperSize ISO_A2 = of(420.0f, 594.0f, Unit.MILLIMETERS, "A2");
    public static final PaperSize ISO_A3 = of(297.0f, 420.0f, Unit.MILLIMETERS, "A3");
    public static final PaperSize ISO_A3_EXTRA = of(322.0f, 445.0f, Unit.MILLIMETERS, "A3 Extra");
    public static final PaperSize ISO_A4 = of(210.0f, 297.0f, Unit.MILLIMETERS, "A4");
    public static final PaperSize ISO_A4_TAB = of(225.0f, 297.0f, Unit.MILLIMETERS, "A4 Tab");
    public static final PaperSize ISO_A4_EXTRA = of(235.0f, 322.0f, Unit.MILLIMETERS, "A4 Extra");
    public static final PaperSize ISO_A5 = of(148.0f, 210.0f, Unit.MILLIMETERS, "A5");
    public static final PaperSize ISO_A5_EXTRA = of(174.0f, 235.0f, Unit.MILLIMETERS, "A5 Extra");
    public static final PaperSize ISO_A6 = of(105.0f, 148.0f, Unit.MILLIMETERS, "A6");
    public static final PaperSize ISO_A7 = of(74.0f, 105.0f, Unit.MILLIMETERS, "A7");
    public static final PaperSize ISO_A8 = of(52.0f, 74.0f, Unit.MILLIMETERS, "A8");
    public static final PaperSize ISO_A9 = of(37.0f, 52.0f, Unit.MILLIMETERS, "A9");
    public static final PaperSize ISO_A10 = of(26.0f, 37.0f, Unit.MILLIMETERS, "A10");
    public static final PaperSize ISO_A4X3 = of(297.0f, 630.0f, Unit.MILLIMETERS, "A4x3");
    public static final PaperSize ISO_A4X4 = of(297.0f, 841.0f, Unit.MILLIMETERS, "A4x4");
    public static final PaperSize ISO_A4X5 = of(297.0f, 1051.0f, Unit.MILLIMETERS, "A4x5");
    public static final PaperSize ISO_A4X6 = of(297.0f, 1261.0f, Unit.MILLIMETERS, "A4x6");
    public static final PaperSize ISO_A4X7 = of(297.0f, 1471.0f, Unit.MILLIMETERS, "A4x7");
    public static final PaperSize ISO_A4X8 = of(297.0f, 1682.0f, Unit.MILLIMETERS, "A4x8");
    public static final PaperSize ISO_A4X9 = of(297.0f, 1892.0f, Unit.MILLIMETERS, "A4x9");
    public static final PaperSize ISO_A3X3 = of(420.0f, 891.0f, Unit.MILLIMETERS, "A3x3");
    public static final PaperSize ISO_A3X4 = of(420.0f, 1189.0f, Unit.MILLIMETERS, "A3x4");
    public static final PaperSize ISO_A3X5 = of(420.0f, 1486.0f, Unit.MILLIMETERS, "A3x5");
    public static final PaperSize ISO_A3X6 = of(420.0f, 1783.0f, Unit.MILLIMETERS, "A3x6");
    public static final PaperSize ISO_A3X7 = of(420.0f, 2080.0f, Unit.MILLIMETERS, "A3x7");
    public static final PaperSize ISO_A2X3 = of(594.0f, 1261.0f, Unit.MILLIMETERS, "A2x3");
    public static final PaperSize ISO_A2X4 = of(594.0f, 1682.0f, Unit.MILLIMETERS, "A2x4");
    public static final PaperSize ISO_A2X5 = of(594.0f, 2102.0f, Unit.MILLIMETERS, "A2x5");
    public static final PaperSize ISO_A1X3 = of(841.0f, 1783.0f, Unit.MILLIMETERS, "A1x3");
    public static final PaperSize ISO_A1X4 = of(841.0f, 2378.0f, Unit.MILLIMETERS, "A1x4");
    public static final PaperSize ISO_2A0 = of(1189.0f, 1682.0f, Unit.MILLIMETERS, "2A0");
    public static final PaperSize ISO_A0X3 = of(1189.0f, 2523.0f, Unit.MILLIMETERS, "A0x3");
    public static final PaperSize ISO_B0 = of(1000.0f, 1414.0f, Unit.MILLIMETERS, "B0");
    public static final PaperSize ISO_B1 = of(707.0f, 1000.0f, Unit.MILLIMETERS, "B1");
    public static final PaperSize ISO_B2 = of(500.0f, 707.0f, Unit.MILLIMETERS, "B2");
    public static final PaperSize ISO_B3 = of(353.0f, 500.0f, Unit.MILLIMETERS, "B3");
    public static final PaperSize ISO_B4 = of(250.0f, 353.0f, Unit.MILLIMETERS, "B4");
    public static final PaperSize ISO_B5 = of(176.0f, 250.0f, Unit.MILLIMETERS, "B5");
    public static final PaperSize ISO_B5_EXTRA = of(201.0f, 276.0f, Unit.MILLIMETERS, "B5 Extra");
    public static final PaperSize ISO_B6 = of(125.0f, 176.0f, Unit.MILLIMETERS, "B6");
    public static final PaperSize ISO_B6C4 = of(125.0f, 324.0f, Unit.MILLIMETERS, "B6C4");
    public static final PaperSize ISO_B7 = of(88.0f, 125.0f, Unit.MILLIMETERS, "B7");
    public static final PaperSize ISO_B8 = of(62.0f, 88.0f, Unit.MILLIMETERS, "B8");
    public static final PaperSize ISO_B9 = of(44.0f, 62.0f, Unit.MILLIMETERS, "B9");
    public static final PaperSize ISO_B10 = of(31.0f, 44.0f, Unit.MILLIMETERS, "B10");
    public static final PaperSize ISO_C0 = of(917.0f, 1297.0f, Unit.MILLIMETERS, "C0");
    public static final PaperSize ISO_C1 = of(648.0f, 917.0f, Unit.MILLIMETERS, "C1");
    public static final PaperSize ISO_C2 = of(458.0f, 648.0f, Unit.MILLIMETERS, "C2");
    public static final PaperSize ISO_C3 = of(324.0f, 458.0f, Unit.MILLIMETERS, "C3");
    public static final PaperSize ISO_C4 = of(229.0f, 324.0f, Unit.MILLIMETERS, "C4");
    public static final PaperSize ISO_C5 = of(162.0f, 229.0f, Unit.MILLIMETERS, "C5");
    public static final PaperSize ISO_C6 = of(114.0f, 162.0f, Unit.MILLIMETERS, "C6");
    public static final PaperSize ISO_C6C5 = of(114.0f, 229.0f, Unit.MILLIMETERS, "C6C5");
    public static final PaperSize ISO_C7 = of(81.0f, 114.0f, Unit.MILLIMETERS, "C7");
    public static final PaperSize ISO_C7C6 = of(81.0f, 162.0f, Unit.MILLIMETERS, "C7C6");
    public static final PaperSize ISO_C8 = of(57.0f, 81.0f, Unit.MILLIMETERS, "C8");
    public static final PaperSize ISO_C9 = of(40.0f, 57.0f, Unit.MILLIMETERS, "C9");
    public static final PaperSize ISO_C10 = of(28.0f, 40.0f, Unit.MILLIMETERS, "C10");
    public static final PaperSize ISO_DL = of(110.0f, 220.0f, Unit.MILLIMETERS, "DL");
    public static final PaperSize ISO_RA2 = of(430.0f, 610.0f, Unit.MILLIMETERS, "RA2");
    public static final PaperSize ISO_SRA2 = of(450.0f, 640.0f, Unit.MILLIMETERS, "SRA2");
    public static final PaperSize ISO_RA1 = of(610.0f, 860.0f, Unit.MILLIMETERS, "RA1");
    public static final PaperSize ISO_SRA1 = of(640.0f, 900.0f, Unit.MILLIMETERS, "SRA1");
    public static final PaperSize ISO_RA0 = of(860.0f, 1220.0f, Unit.MILLIMETERS, "RA0");
    public static final PaperSize ISO_SRA0 = of(900.0f, 1280.0f, Unit.MILLIMETERS, "SRA0");
    public static final PaperSize JIS_B0 = of(1030.0f, 1456.0f, Unit.MILLIMETERS, "B0 (JIS)");
    public static final PaperSize JIS_B1 = of(728.0f, 1030.0f, Unit.MILLIMETERS, "B1 (JIS)");
    public static final PaperSize JIS_B2 = of(515.0f, 728.0f, Unit.MILLIMETERS, "B2 (JIS)");
    public static final PaperSize JIS_B3 = of(364.0f, 515.0f, Unit.MILLIMETERS, "B3 (JIS)");
    public static final PaperSize JIS_B4 = of(257.0f, 364.0f, Unit.MILLIMETERS, "B4 (JIS)");
    public static final PaperSize JIS_B5 = of(182.0f, 257.0f, Unit.MILLIMETERS, "B5 (JIS)");
    public static final PaperSize JIS_B6 = of(128.0f, 182.0f, Unit.MILLIMETERS, "B6 (JIS)");
    public static final PaperSize JIS_B7 = of(91.0f, 128.0f, Unit.MILLIMETERS, "B7 (JIS)");
    public static final PaperSize JIS_B8 = of(64.0f, 91.0f, Unit.MILLIMETERS, "B8 (JIS)");
    public static final PaperSize JIS_B9 = of(45.0f, 64.0f, Unit.MILLIMETERS, "B9 (JIS)");
    public static final PaperSize JIS_B10 = of(32.0f, 45.0f, Unit.MILLIMETERS, "B10 (JIS)");
    public static final PaperSize JIS_EXEC = of(216.0f, 330.0f, Unit.MILLIMETERS, "Executive (JIS)");
    public static final PaperSize JPN_CHOU2 = of(111.0999984741211f, 146.0f, Unit.MILLIMETERS, "Choukei 2");
    public static final PaperSize JPN_CHOU3 = of(120.0f, 235.0f, Unit.MILLIMETERS, "Choukei 3");
    public static final PaperSize JPN_CHOU4 = of(90.0f, 205.0f, Unit.MILLIMETERS, "Choukei 4");
    public static final PaperSize JPN_HAGAKI = of(100.0f, 148.0f, Unit.MILLIMETERS, "Hagaki");
    public static final PaperSize JPN_OUFUKU = of(148.0f, 200.0f, Unit.MILLIMETERS, "Oufuku Hagaki");
    public static final PaperSize JPN_YOU4 = of(105.0f, 235.0f, Unit.MILLIMETERS, "You 4");
    public static final PaperSize JPN_KAHU = of(240.0f, 322.1000061035156f, Unit.MILLIMETERS, "Kahu Envelope");
    public static final PaperSize JPN_KAKU2 = of(240.0f, 332.0f, Unit.MILLIMETERS, "Kaku 2");
    public static final PaperSize OM_SMALL_PHOTO = of(100.0f, 150.0f, Unit.MILLIMETERS, "Small photo");
    public static final PaperSize OM_ITALIAN = of(110.0f, 230.0f, Unit.MILLIMETERS, "Italian Envelope");
    public static final PaperSize OM_POSTFIX = of(114.0f, 229.0f, Unit.MILLIMETERS, "Postfix Envelope");
    public static final PaperSize OM_LARGE_PHOTO = of(200.0f, 300.0f, Unit.MILLIMETERS, "Large photo");
    public static final PaperSize OM_FOLIO = of(210.0f, 330.0f, Unit.MILLIMETERS, "Folio");
    public static final PaperSize OM_FOLIO_SP = of(215.0f, 315.0f, Unit.MILLIMETERS, "Folio SP");
    public static final PaperSize OM_INVITE = of(220.0f, 220.0f, Unit.MILLIMETERS, "Invite Envelope");

    private static final List<PaperSize> VALUES = List.of(
            NA_5X7,
            NA_6X9,
            NA_7X9,
            NA_9X11,
            NA_10X11,
            NA_10X13,
            NA_10X14,
            NA_10X15,
            NA_11X12,
            NA_11X15,
            NA_12X19,
            NA_INDEX_3X5,
            NA_INDEX_4X6,
            NA_INDEX_4X6_EXT,
            NA_INDEX_5X8,
            NA_NUMBER_9,
            NA_NUMBER_10,
            NA_NUMBER_11,
            NA_NUMBER_12,
            NA_NUMBER_14,
            NA_PERSONAL,
            NA_MONARCH,
            NA_INVOICE,
            NA_EXECUTIVE,
            NA_GOVT_LETTER,
            NA_GOVT_LEGAL,
            NA_QUARTO,
            NA_LETTER,
            NA_LETTER_PLUS,
            NA_LETTER_EXTRA,
            NA_LEGAL,
            NA_LEGAL_EXTRA,
            NA_FANFOLD_EUR,
            NA_FOOLSCAP,
            NA_FANFOLD_US,
            NA_SUPER_A,
            NA_SUPER_B,
            NA_A2,
            NA_ARCH_A,
            NA_ARCH_B,
            NA_ARCH_C,
            NA_ARCH_D,
            NA_ARCH_E,
            NA_C,
            NA_C5,
            NA_D,
            NA_E,
            NA_F,
            NA_EDP,
            NA_EUR_EDP,
            NA_LEDGER,
            NA_B_PLUS,
            NA_ASME_F,
            NA_WIDE_FORMAT,
            PRC_1,
            PRC_2,
            PRC_3,
            PRC_4,
            PRC_5,
            PRC_6,
            PRC_7,
            PRC_8,
            PRC_10,
            PRC_16K,
            PRC_32K,
            ROC_8K,
            ROC_16K,
            OM_JUURO_KU_KAI,
            OM_PA_KAI,
            OM_DAI_PA_KAI,
            ISO_A0,
            ISO_A1,
            ISO_A2,
            ISO_A3,
            ISO_A3_EXTRA,
            ISO_A4,
            ISO_A4_TAB,
            ISO_A4_EXTRA,
            ISO_A5,
            ISO_A5_EXTRA,
            ISO_A6,
            ISO_A7,
            ISO_A8,
            ISO_A9,
            ISO_A10,
            ISO_A4X3,
            ISO_A4X4,
            ISO_A4X5,
            ISO_A4X6,
            ISO_A4X7,
            ISO_A4X8,
            ISO_A4X9,
            ISO_A3X3,
            ISO_A3X4,
            ISO_A3X5,
            ISO_A3X6,
            ISO_A3X7,
            ISO_A2X3,
            ISO_A2X4,
            ISO_A2X5,
            ISO_A1X3,
            ISO_A1X4,
            ISO_2A0,
            ISO_A0X3,
            ISO_B0,
            ISO_B1,
            ISO_B2,
            ISO_B3,
            ISO_B4,
            ISO_B5,
            ISO_B5_EXTRA,
            ISO_B6,
            ISO_B6C4,
            ISO_B7,
            ISO_B8,
            ISO_B9,
            ISO_B10,
            ISO_C0,
            ISO_C1,
            ISO_C2,
            ISO_C3,
            ISO_C4,
            ISO_C5,
            ISO_C6,
            ISO_C6C5,
            ISO_C7,
            ISO_C7C6,
            ISO_C8,
            ISO_C9,
            ISO_C10,
            ISO_DL,
            ISO_RA2,
            ISO_SRA2,
            ISO_RA1,
            ISO_SRA1,
            ISO_RA0,
            ISO_SRA0,
            JIS_B0,
            JIS_B1,
            JIS_B2,
            JIS_B3,
            JIS_B4,
            JIS_B5,
            JIS_B6,
            JIS_B7,
            JIS_B8,
            JIS_B9,
            JIS_B10,
            JIS_EXEC,
            JPN_CHOU2,
            JPN_CHOU3,
            JPN_CHOU4,
            JPN_HAGAKI,
            JPN_OUFUKU,
            JPN_YOU4,
            JPN_KAHU,
            JPN_KAKU2,
            OM_SMALL_PHOTO,
            OM_ITALIAN,
            OM_POSTFIX,
            OM_LARGE_PHOTO,
            OM_FOLIO,
            OM_FOLIO_SP,
            OM_INVITE);

    // Convenience aliases preserved for existing callers; VALUES lists the full standard constants above.
    public static final PaperSize A3 = ISO_A3;
    public static final PaperSize A4 = ISO_A4;
    public static final PaperSize A5 = ISO_A5;
    public static final PaperSize B5 = ISO_B5;
    public static final PaperSize LETTER = NA_LETTER;
    public static final PaperSize LEGAL = NA_LEGAL;
    public static final PaperSize TABLOID = NA_LEDGER;

    private final int width;
    private final int height;
    private final String name;

    private PaperSize(int width, int height, String name) {
        this.width = width;
        this.height = height;
        this.name = name;
    }

    public static PaperSize of(float width, float height, Unit unit) {
        checkNonNegative(width, height);
        Objects.requireNonNull(unit, "unit");
        return new PaperSize(toMicrons(width, unit), toMicrons(height, unit), null);
    }

    public static PaperSize of(float width, float height, Unit unit, String name) {
        checkNonNegative(width, height);
        Objects.requireNonNull(unit, "unit");
        Objects.requireNonNull(name, "name");
        if (name.isBlank()) throw new IllegalArgumentException("The paper name must not be empty or blank.");
        return new PaperSize(toMicrons(width, unit), toMicrons(height, unit), name);
    }

    public static Collection<PaperSize> values() { return VALUES; }
    public int width() { return width; }
    public int height() { return height; }
    public Optional<String> name() { return Optional.ofNullable(name); }

    public int widthMicrons() { return width; }
    public int heightMicrons() { return height; }
    public double widthInches() { return width / 25400.0; }
    public double heightInches() { return height / 25400.0; }
    public PaperSize rotated() { return new PaperSize(height, width, name); }

    private static void checkNonNegative(float width, float height) {
        if (!(width >= 0)) throw new IllegalArgumentException("The paper width must be >= 0.");
        if (!(height >= 0)) throw new IllegalArgumentException("The paper height must be >= 0.");
    }

    private static int toMicrons(float value, Unit unit) {
        return Math.round(switch (unit) {
            case MICRONS -> value;
            case MILLIMETERS -> value * 1000f;
            case INCHES -> value * 25400f;
        });
    }

    @Override public String toString() {
        return String.format("%s [%d x %d]", name().orElse("Unknown"), width, height);
    }
    @Override public boolean equals(Object other) {
        return other instanceof PaperSize paper && width == paper.width && height == paper.height;
    }
    @Override public int hashCode() { return Objects.hash(width, height); }
}
