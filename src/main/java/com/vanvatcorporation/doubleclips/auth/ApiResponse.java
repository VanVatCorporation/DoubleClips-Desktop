package com.vanvatcorporation.doubleclips.auth;

import com.google.gson.annotations.SerializedName;

public class ApiResponse<T> {
    private boolean success;
    private String message;
    private String error;
    private T user;

    /** Only in the answer to the password step: the account still needs a code before it is signed in. */
    @SerializedName("requires2FA")
    private boolean requiresTwoFactor;
    private String preferredMethod;

    // Getters
    public boolean isSuccess() {
        return success;
    }

    public String getMessage() {
        return message;
    }

    public String getError() {
        return error;
    }

    public T getUser() {
        return user;
    }

    public boolean isTwoFactorRequired() {
        return requiresTwoFactor;
    }

    public String getPreferredMethod() {
        return preferredMethod;
    }
}
