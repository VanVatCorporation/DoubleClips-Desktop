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

    public void login(String email, String password, AuthCallback<User> callback) {
        LoginRequest request = new LoginRequest(email, password);
        apiService.login(request).enqueue(new Callback<ApiResponse<User>>() {
            @Override
            public void onResponse(Call<ApiResponse<User>> call, Response<ApiResponse<User>> response) {
                if (response.isSuccessful() && response.body() != null) {
                    if (response.body().isSuccess()) {
                        User user = response.body().getUser();
                        cacheUser(user);
                        callback.onSuccess(user);
                    } else {
                        String reason = response.body().getError();
                        if (reason == null || reason.isEmpty()) reason = response.body().getMessage();
                        callback.onError(reason == null || reason.isEmpty() ? loginFailureText(response.code()) : reason);
                    }
                } else {
                    callback.onError(loginFailure(response));
                }
            }

            @Override
            public void onFailure(Call<ApiResponse<User>> call, Throwable t) {
                callback.onError("Network error: " + t.getMessage());
            }
        });
    }

    /**
     * Why a sign-in was refused, in words for the person: the server's own reason when its error body has one (the same
     * {success, error / message} shape as a success), else a plain sentence for the HTTP code. Never just "401".
     */
    private static String loginFailure(Response<?> response) {
        try {
            if (response.errorBody() != null) {
                String raw = response.errorBody().string();
                ApiResponse<?> body = new com.google.gson.Gson().fromJson(raw, ApiResponse.class);
                if (body != null) {
                    if (body.getError() != null && !body.getError().isEmpty()) return body.getError();
                    if (body.getMessage() != null && !body.getMessage().isEmpty()) return body.getMessage();
                }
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
                    callback.onError("Not logged in");
                }
            }

            @Override
            public void onFailure(Call<ApiResponse<User>> call, Throwable t) {
                callback.onError("Network error: " + t.getMessage());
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
