package com.coditas.visitortracker.timer.handler;

import com.coditas.visitortracker.interview.InterviewCommandService;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class AutoStartHandler {
    private final InterviewCommandService commands;

    public AutoStartHandler(InterviewCommandService commands) { this.commands = commands; }

    public void onAutoStart(UUID interviewId) { commands.autoStart(interviewId); }
}
