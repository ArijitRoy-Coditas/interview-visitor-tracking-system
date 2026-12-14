package com.coditas.visitortracker.notification;

import java.util.List;

public record OutgoingEmail(String from, List<String> to, List<String> cc, String subject, String html, String text) {}
