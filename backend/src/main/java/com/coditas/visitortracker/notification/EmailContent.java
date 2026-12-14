package com.coditas.visitortracker.notification;

import java.util.List;

/** What an email says, independent of layout. Rendered to HTML + plain text at enqueue time. */
public record EmailContent(String subject, String heading, List<String> lines, List<String[]> facts,
                           String buttonLabel, String buttonUrl, String footer) {

    public static EmailContent of(String subject, String heading, List<String> lines, String buttonLabel, String buttonUrl) {
        return new EmailContent(subject, heading, lines, List.of(), buttonLabel, buttonUrl, null);
    }

    public EmailContent withFacts(List<String[]> facts) {
        return new EmailContent(subject, heading, lines, facts, buttonLabel, buttonUrl, footer);
    }

    public EmailContent withFooter(String footer) {
        return new EmailContent(subject, heading, lines, facts, buttonLabel, buttonUrl, footer);
    }
}
