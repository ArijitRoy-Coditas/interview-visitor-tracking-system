package com.coditas.visitortracker.user;

import com.coditas.visitortracker.common.ApiException;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
public class PasswordPolicy {
    private static final Set<String> COMMON = Set.of("password123", "1234567890", "qwertyuiop", "password1234", "admin12345",
            "welcome123", "letmein1234", "changeme123", "iloveyou123", "abcd123456", "123456789012");

    public void check(String password, String email) {
        if (password == null || password.length() < 10)
            throw ApiException.badRequest("WEAK_PASSWORD", "Password must be at least 10 characters.");
        String lower = password.toLowerCase();
        if (COMMON.contains(lower))
            throw ApiException.badRequest("WEAK_PASSWORD", "That password is too common. Please choose another.");
        if (email != null && email.contains("@") && lower.contains(email.substring(0, email.indexOf('@')).toLowerCase())
                && email.indexOf('@') >= 4)
            throw ApiException.badRequest("WEAK_PASSWORD", "Password must not contain your email name.");
        if (password.chars().distinct().count() < 5)
            throw ApiException.badRequest("WEAK_PASSWORD", "Password is too repetitive.");
    }
}
