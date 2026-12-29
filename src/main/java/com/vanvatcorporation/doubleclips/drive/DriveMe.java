package com.vanvatcorporation.doubleclips.drive;

import com.google.gson.JsonObject;

import java.time.Instant;

/** The signed-in account's Drive numbers (GET /me): storage, plan, today's transfer counters and compute quota. */
public final class DriveMe {
    public final String userId, username, email;
    public final long quotaBytes, usedBytes;
    public final int chunkSize;

    /** Largest single file the plan allows (0 from older servers). */
    public final long maxFileBytes;
    /** The account tier (free, personal, pro...), or null from older servers. */
    public final String planName;
    /** What it is called inside: free, personal, pro, business. */
    public final String planKey;

    /** Today's counters; {@code hasUsage} is false from older servers. */
    public final boolean hasUsage;
    public final long uploadedBytes, downloadedBytes, uploadLimit, downloadLimit;
    public final Instant resetsAt;
    /** Account-wide compute credits shared with every Van Vat service; {@code hasCompute} false when absent. */
    public final boolean hasCompute;
    public final double computeUsed, computeLimit;
    /** What usage credits can pay on top of the daily limits (0 with automatic spending off, or from older servers). */
    public final long uploadExtra, downloadExtra;

    /** Image thumbnails in the lists: on unless the account turned them off (shared with the web and the Drive apps). */
    public final boolean previewThumbnails;

    /** Terms of Service / Privacy Policy still to accept (null from older servers). */
    public final LegalModels.Status legal;

    DriveMe(JsonObject o) {
        userId = DriveJson.str(o, "userId");
        username = DriveJson.str(o, "username");
        email = DriveJson.str(o, "email");
        quotaBytes = DriveJson.lng(o, "quotaBytes", 0);
        usedBytes = DriveJson.lng(o, "usedBytes", 0);
        chunkSize = (int) Math.max(64 * 1024, DriveJson.lng(o, "chunkSize", 4L * 1024 * 1024));
        maxFileBytes = DriveJson.lng(o, "maxFileBytes", 0);

        JsonObject legalObj = DriveJson.obj(o, "legal");
        legal = legalObj == null ? null : new com.google.gson.Gson().fromJson(legalObj, LegalModels.Status.class);

        JsonObject settings = DriveJson.obj(o, "settings");
        previewThumbnails = settings == null || !settings.has("previewThumbnails") || settings.get("previewThumbnails").isJsonNull()
                || settings.get("previewThumbnails").getAsBoolean();

        JsonObject plan = DriveJson.obj(o, "plan");
        planName = plan == null ? null : DriveJson.str(plan, "name");
        planKey = plan == null ? null : DriveJson.str(plan, "key");

        JsonObject usage = DriveJson.obj(o, "usage");
        hasUsage = usage != null;
        uploadedBytes = DriveJson.lng(usage, "uploadedBytes", 0);
        downloadedBytes = DriveJson.lng(usage, "downloadedBytes", 0);
        uploadLimit = DriveJson.lng(usage, "uploadLimit", 0);
        downloadLimit = DriveJson.lng(usage, "downloadLimit", 0);
        resetsAt = DriveJson.date(usage, "resetsAt");
        hasCompute = usage != null && usage.has("computeLimit") && !usage.get("computeLimit").isJsonNull();
        computeUsed = DriveJson.dbl(usage, "computeUsed", 0);
        computeLimit = DriveJson.dbl(usage, "computeLimit", 0);
        uploadExtra = DriveJson.lng(usage, "uploadExtra", 0);
        downloadExtra = DriveJson.lng(usage, "downloadExtra", 0);
    }

    /** True when the user must accept the current Terms of Service / Privacy Policy before using Drive. */
    public boolean legalRequired() { return legal != null && legal.required; }

    public long freeBytes() { return Math.max(0, quotaBytes - usedBytes); }

    /** Room left in today's upload allowance, with what usage credits can pay on top (unlimited when the server did not say). */
    public long uploadFree() { return hasUsage ? Math.max(0, uploadLimit - uploadedBytes) + uploadExtra : Long.MAX_VALUE; }

    /** Room left in today's download allowance, with what usage credits can pay on top (unlimited when the server did not say). */
    public long downloadFree() { return hasUsage ? Math.max(0, downloadLimit - downloadedBytes) + downloadExtra : Long.MAX_VALUE; }
}
