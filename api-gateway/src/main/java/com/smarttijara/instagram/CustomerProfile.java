package com.smarttijara.instagram;

public record CustomerProfile(String name, String username, String profilePicUrl) {
    public static final CustomerProfile EMPTY = new CustomerProfile(null, null, null);

    public boolean isEmpty() {
        return name == null && username == null && profilePicUrl == null;
    }
}
