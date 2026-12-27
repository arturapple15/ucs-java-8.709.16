package com.ucs.server.config;

import java.util.Objects;

/**
 * Client/server version triple parsed from {@code ClientVersion=8.709.16}:
 * {@code major=8}, {@code build=709}, {@code content=16}.
 */
public record ServerVersion(int major, int build, int content) {

    public ServerVersion {
        if (major < 0 || build < 0 || content < 0) {
            throw new IllegalArgumentException("Version components must be non-negative");
        }
    }

    public static ServerVersion parse(String value) {
        Objects.requireNonNull(value, "value");
        String[] parts = value.trim().split("\\.");
        if (parts.length != 3) {
            throw new IllegalArgumentException("ClientVersion must have form major.build.content, got '" + value + "'");
        }
        try {
            return new ServerVersion(
                    Integer.parseInt(parts[0]),
                    Integer.parseInt(parts[1]),
                    Integer.parseInt(parts[2]));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid ClientVersion: '" + value + "'", e);
        }
    }

    @Override
    public String toString() {
        return major + "." + build + "." + content;
    }
}
