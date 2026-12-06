package com.vanvatcorporation.doubleclips.drive;

import java.io.IOException;
import java.util.Map;

/**
 * Where a Terms of Service popup gets its text from and where it sends the acceptance: the legal API of one product's host
 * (Van Vat Drive on drive.vanvatcorp.com, OpenEditz on app.vanvatcorp.com). {@link DriveClient} and {@link LegalClient}
 * implement it, so one popup ({@code TermsGate}) serves both.
 */
public interface LegalSource {

    /** Public. The language falls back on the server: lang -> Accept-Language -> English. */
    LegalModels.Document legalDocument(String key, String lang) throws IOException;

    /** Records that the user accepted exactly the versions they were shown. 409 {@code version_changed} = new terms were published meanwhile. */
    void acceptLegal(Map<String, String> versions, String lang) throws IOException;

    /** The full page on the web: {@code terms} or {@code privacy}. */
    String legalPageUrl(String slug, String lang);
}
