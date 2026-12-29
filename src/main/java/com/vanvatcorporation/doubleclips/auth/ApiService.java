package com.vanvatcorporation.doubleclips.auth;

import retrofit2.Call;
import retrofit2.http.Body;
import retrofit2.http.GET;
import retrofit2.http.POST;

public interface ApiService {
    @POST("/api/v2/account/login")
    Call<ApiResponse<User>> login(@Body LoginRequest request);

    @POST("/api/v2/2fa/verify")
    Call<ApiResponse<User>> verifyTwoFactor(@Body TwoFactorCodeRequest request);

    @POST("/api/v2/2fa/request-email-otp")
    Call<ApiResponse<Void>> requestEmailOtp();

    @POST("/api/login/google")
    Call<ApiResponse<User>> loginWithGoogle(@Body GoogleLoginRequest request);

    @POST("/api/register")
    Call<ApiResponse<User>> register(@Body RegisterRequest request);

    @GET("/api/profile")
    Call<ApiResponse<User>> getProfile();

    @POST("/api/logout")
    Call<ApiResponse<Void>> logout();
}
