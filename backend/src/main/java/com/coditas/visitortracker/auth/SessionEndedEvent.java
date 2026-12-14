package com.coditas.visitortracker.auth;

/** One login session was ended on purpose (logout). */
public record SessionEndedEvent(String sessionId) {}
