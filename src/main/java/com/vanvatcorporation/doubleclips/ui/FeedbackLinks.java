package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.DoubleClipsDesktop;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/** Where feedback goes: the project's GitHub issues, or an email (Android: FeedbackLinks.java, iOS: Feedback.swift). */
public final class FeedbackLinks {
    private FeedbackLinks() {}

    public static final String ISSUES_URL = "https://github.com/VanVatCorporation/DoubleClips/issues";
    public static final String[] EMAILS = {"contact@vanvatcorp.com", "trollchannel199@gmail.com"};

    /** The app and computer details that go at the bottom of a report (a bug report needs them). */
    public static String details() {
        String version = FeedbackLinks.class.getPackage() == null ? null : FeedbackLinks.class.getPackage().getImplementationVersion();
        return "DoubleClips " + (version == null ? "?" : version) + " (" + System.getProperty("os.name") + " " + System.getProperty("os.version")
                + ", Java " + System.getProperty("java.version") + ")";
    }

    /** The mailto: address for a new email to both addresses, with the details already in the body. */
    public static String mailtoUri(String subject) {
        return "mailto:" + String.join(",", EMAILS) + "?subject=" + enc(subject) + "&body=" + enc("\n\n---\n" + details());
    }

    /** "+" is not a space in a mailto: address: spaces must be %20. */
    private static String enc(String text) {
        return URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20");
    }

    /** Opens the page or mail app; false when the system has nothing to open it with. */
    public static boolean open(String uri) {
        try {
            DoubleClipsDesktop.getInstance().getHostServices().showDocument(uri);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }
}
