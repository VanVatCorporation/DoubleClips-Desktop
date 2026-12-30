package com.vanvatcorporation.doubleclips.auth;

import com.vanvatcorporation.doubleclips.i18n.I18n;
import javafx.application.Platform;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

public class AuthRepository {
    private static AuthRepository instance;
    private final ApiService apiService;

    // Cached User Object (In-Memory)
    private User currentUser;

    // JavaFX Property for reactive UI updates
    private final ObjectProperty<User> userProperty = new SimpleObjectProperty<>();

    public interface AuthCallback<T> {
        void onSuccess(T data);
        void onError(String message);
    }

    private AuthRepository() {
        apiService = RetrofitClient.getInstance().getApi();
    }

    public static synchronized AuthRepository getInstance() {
        if (instance == null) {
            instance = new AuthRepository();
        }
        return instance;
    }

    public User getCurrentUser() {
        return currentUser;
    }

    public ObjectProperty<User> userProperty() {
        return userProperty;
    }

    /** The password step has one more outcome: the account has two-factor on and waits for {@link #verifyTwoFactor}. */
    public interface LoginCallback extends AuthCallback<User> {
        void onTwoFactorRequired(String preferredMethod);
    }

    public void login(String email, String password, LoginCallback callback) {
        EmailCodeWait.account(email);
        apiService.login(new LoginRequest(email, password)).enqueue(new Callback<ApiResponse<User>>() {
            @Override
            public void onResponse(Call<ApiResponse<User>> call, Response<ApiResponse<User>> response) {
                ApiResponse<User> body = response.body();
                if (response.isSuccessful() && body != null && body.isSuccess() && body.isTwoFactorRequired()) {
                    callback.onTwoFactorRequired(body.getPreferredMethod());
                } else {
                    finishSignIn(response, callback);
                }
            }

            @Override
            public void onFailure(Call<ApiResponse<User>> call, Throwable t) {
                callback.onError(I18n.f("Network error: %s", t.getMessage()));
            }
        });
    }

    /** Second step of {@link #login}. Takes a code of the authenticator app, an emailed code or a recovery code. */
    public void verifyTwoFactor(String code, AuthCallback<User> callback) {
        apiService.verifyTwoFactor(new TwoFactorCodeRequest(code)).enqueue(new Callback<ApiResponse<User>>() {
            @Override
            public void onResponse(Call<ApiResponse<User>> call, Response<ApiResponse<User>> response) {
                finishSignIn(response, callback);
            }

            @Override
            public void onFailure(Call<ApiResponse<User>> call, Throwable t) {
                callback.onError(I18n.f("Network error: %s", t.getMessage()));
            }
        });
    }

    /** Sends a code to the account's email. onSuccess gets the server's message. */
    public void requestEmailOtp(AuthCallback<String> callback) {
        apiService.requestEmailOtp().enqueue(new Callback<ApiResponse<Void>>() {
            @Override
            public void onResponse(Call<ApiResponse<Void>> call, Response<ApiResponse<Void>> response) {
                if (response.isSuccessful() && response.body() != null && response.body().isSuccess()) {
                    EmailCodeWait.sent();
                    callback.onSuccess(response.body().getMessage());
                } else {
                    if (response.code() == 429) EmailCodeWait.refused(response.headers().get("Retry-After"));
                    callback.onError(loginFailure(response));
                }
            }

            @Override
            public void onFailure(Call<ApiResponse<Void>> call, Throwable t) {
                callback.onError(I18n.f("Network error: %s", t.getMessage()));
            }
        });
    }

    /** False once the few minutes to enter the code are over: the password is needed again. */
    public boolean isTwoFactorPending() {
        return RetrofitClient.getInstance().hasLiveCookie("2fa_pending");
    }

    /** The server set the session cookie. Its answer has no names, so they come from the profile; without it the sign-in still counts. */
    private void finishSignIn(Response<ApiResponse<User>> response, AuthCallback<User> callback) {
        ApiResponse<User> body = response.body();
        if (!response.isSuccessful() || body == null || !body.isSuccess() || body.getUser() == null) {
            callback.onError(loginFailure(response));
            return;
        }
        User basic = body.getUser();
        apiService.getProfile().enqueue(new Callback<ApiResponse<User>>() {
            @Override
            public void onResponse(Call<ApiResponse<User>> call, Response<ApiResponse<User>> profile) {
                User full = profile.isSuccessful() && profile.body() != null ? profile.body().getUser() : null;
                done(full != null ? full : basic);
            }

            @Override
            public void onFailure(Call<ApiResponse<User>> call, Throwable t) {
                done(basic);
            }

            private void done(User user) {
                cacheUser(user);
                callback.onSuccess(user);
            }
        });
    }

    /**
     * Why a sign-in was refused, in words for the person: the server's own reason when its error body has one (the same
     * {success, error / message} shape as a success), else a plain sentence for the HTTP code. Never just "401".
     */
    private static String loginFailure(Response<?> response) {
        try {
            ApiResponse<?> body = response.body() instanceof ApiResponse<?> answer ? answer : null;   // a 200 that says success: false
            if (response.errorBody() != null) {
                body = new com.google.gson.Gson().fromJson(response.errorBody().string(), ApiResponse.class);
            }
            if (body != null) {
                if (body.getError() != null && !body.getError().isEmpty()) return body.getError();
                if (body.getMessage() != null && !body.getMessage().isEmpty()) return body.getMessage();
            }
        } catch (Exception ignored) {
            // not JSON (an HTML error page, an empty body): fall back to the code below
        }
        return loginFailureText(response.code());
    }

    private static String loginFailureText(int code) {
        if (code == 400 || code == 401 || code == 403) return I18n.t("Wrong email, username or password.");
        if (code == 429) return I18n.t("Too many attempts. Try again in a little while.");
        if (code >= 500) return I18n.f("The account server had a problem (%d). Try again later.", code);
        return I18n.f("Could not sign in (%d).", code);
    }

    public void checkSession(AuthCallback<User> callback) {
        apiService.getProfile().enqueue(new Callback<ApiResponse<User>>() {
            @Override
            public void onResponse(Call<ApiResponse<User>> call, Response<ApiResponse<User>> response) {
                if (response.isSuccessful() && response.body() != null && response.body().getUser() != null) {
                    User user = response.body().getUser();
                    cacheUser(user);
                    callback.onSuccess(user);
                } else {
                    clearUser();
                    callback.onError(I18n.t("Not logged in"));
                }
            }

            @Override
            public void onFailure(Call<ApiResponse<User>> call, Throwable t) {
                callback.onError(I18n.f("Network error: %s", t.getMessage()));
            }
        });
    }

    public void logout(AuthCallback<Void> callback) {
        apiService.logout().enqueue(new Callback<ApiResponse<Void>>() {
            @Override
            public void onResponse(Call<ApiResponse<Void>> call, Response<ApiResponse<Void>> response) {
                clearUser();
                clearLocalSession();
                callback.onSuccess(null);
            }

            @Override
            public void onFailure(Call<ApiResponse<Void>> call, Throwable t) {
                clearUser();
                clearLocalSession();
                callback.onSuccess(null);
            }
        });
    }

    private void clearLocalSession() {
        RetrofitClient.getInstance().clearCookies();
    }

    private void cacheUser(User user) {
        this.currentUser = user;
        Platform.runLater(() -> userProperty.set(user));
    }

    private void clearUser() {
        this.currentUser = null;
        Platform.runLater(() -> userProperty.set(null));
    }
}
