package com.local.filemanager.share.server;

import java.security.SecureRandom;
import java.util.Collections;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class SessionManager {
    private static final int MAX_FAILED_ATTEMPTS = 5;
    private static final long LOCKOUT_MS = 10_000L;

    private final SecureRandom random = new SecureRandom();
    private String currentPinCode;
    private final Set<String> validTokens = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private volatile boolean authRequired = true;
    private int failedAttempts = 0;
    private long lockedUntilMs = 0L;

    public SessionManager() {
        refreshPinCode();
    }

    public synchronized String getPinCode() {
        return currentPinCode;
    }

    public synchronized String refreshPinCode() {
        int pin = 1000 + random.nextInt(9000);
        this.currentPinCode = String.valueOf(pin);
        this.failedAttempts = 0;
        this.lockedUntilMs = 0L;
        return this.currentPinCode;
    }

    public synchronized boolean isPinLocked() {
        return authRequired && System.currentTimeMillis() < lockedUntilMs;
    }

    public synchronized boolean verifyPin(String pin) {
        if (!authRequired) return true;
        long now = System.currentTimeMillis();
        if (now < lockedUntilMs) {
            return false;
        }
        boolean matched = currentPinCode != null && currentPinCode.equals(pin != null ? pin.trim() : null);
        if (matched) {
            failedAttempts = 0;
            lockedUntilMs = 0L;
            return true;
        }
        failedAttempts++;
        if (failedAttempts >= MAX_FAILED_ATTEMPTS) {
            lockedUntilMs = now + LOCKOUT_MS;
            failedAttempts = 0;
        }
        return false;
    }

    public String createSession() {
        String token = UUID.randomUUID().toString().replace("-", "");
        validTokens.add(token);
        return token;
    }

    public boolean isValidToken(String token) {
        if (!authRequired) return true;
        return token != null && validTokens.contains(token);
    }

    public void invalidateToken(String token) {
        if (token != null) {
            validTokens.remove(token);
        }
    }

    public boolean isAuthRequired() {
        return authRequired;
    }

    public void setAuthRequired(boolean authRequired) {
        this.authRequired = authRequired;
    }
}
