package com.vanvatcorporation.doubleclips.vcs;

/** Who a version is attributed to: the signed-in Van Vat account ("@alan"), else the computer's user name. */
public final class VcsAuthor {
    private VcsAuthor() {}

    public static String current() {
        String name = null;
        try {
            com.vanvatcorporation.doubleclips.auth.User u = com.vanvatcorporation.doubleclips.auth.AuthRepository.getInstance().getCurrentUser();
            if (u != null && u.getUsername() != null && !u.getUsername().trim().isEmpty()) name = u.getUsername().trim();
        } catch (RuntimeException | LinkageError ignored) { /* not signed in */ }
        if (name == null) name = System.getProperty("user.name", "me");
        return name.startsWith("@") ? name : "@" + name;
    }
}
