package com.seatlock.common;

public final class UserIdentity {
    private UserIdentity() {
    }

    public static String requireValid(String userId) {
        if (userId == null || userId.isBlank() || userId.length() > 100) {
            throw ApiException.validation("userId must contain 1 to 100 characters and must not be blank.");
        }
        return userId;
    }

    public static void requireOwner(String owner, String caller) {
        if (!owner.equals(caller)) {
            throw ApiException.forbidden("The supplied userId does not own this resource.");
        }
    }
}
