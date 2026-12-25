package com.vanvatcorporation.doubleclips.auth;

/** The second step of signing in: a code from the authenticator app, an emailed code, or a recovery code. */
public class TwoFactorCodeRequest {
    private final String code;

    public TwoFactorCodeRequest(String code) {
        this.code = code;
    }
}
