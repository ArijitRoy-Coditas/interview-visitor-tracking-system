package com.coditas.visitortracker.interview;

import static org.assertj.core.api.Assertions.assertThat;

import com.coditas.visitortracker.interview.InterviewStateMachine.Command;
import com.coditas.visitortracker.interview.InterviewStateMachine.Decision;
import com.coditas.visitortracker.timer.Fixtures;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Exhaustive status x command x context matrix. The expectations are written from the transition table of
 * modules/04-interview-lifecycle/spec.md (T1..T7 and "anything not in this table is rejected"), NOT derived from the code.
 */
class InterviewStateMachineTest {
    static final Instant NOW = Fixtures.T0;
    final InterviewStateMachine machine = new InterviewStateMachine();

    /** spec section 6: every allowed (from -> to) pair, T2..T7 (T1 creates the interview and is not a machine decision). */
    static final Set<String> SPEC_TRANSITIONS = Set.of(
            "CHECKED_IN->IN_INTERVIEW",                                   // T2
            "CHECKED_IN->OVERTIME", "IN_INTERVIEW->OVERTIME",             // T3
            "OVERTIME->EXTENDED",                                         // T4
            "EXTENDED->OVERTIME",                                         // T5
            "CHECKED_IN->TERMINATED", "IN_INTERVIEW->TERMINATED", "EXTENDED->TERMINATED", // T6
            "CHECKED_IN->EXITED", "IN_INTERVIEW->EXITED", "OVERTIME->EXITED", "EXTENDED->EXITED", "TERMINATED->EXITED"); // T7

    enum Kind { START, EXTEND_ACKED, EXTEND_NOT_ACKED, EXIT, DEADLINE_BEFORE, DEADLINE_AT, DEADLINE_AFTER }

    record Case(InterviewStatus status, Kind kind, int used, int max) {
        Interview interview() {
            // the deadline is 10 minutes after NOW; DEADLINE_* decide on which side of it "now" is
            return Fixtures.interview(UUID.randomUUID(), status, used, used, max, NOW.plusSeconds(600));
        }
        Command command() {
            return switch (kind) {
                case START -> new InterviewStateMachine.Start();
                case EXTEND_ACKED -> new InterviewStateMachine.Extend(true);
                case EXTEND_NOT_ACKED -> new InterviewStateMachine.Extend(false);
                case EXIT -> new InterviewStateMachine.Exit();
                default -> new InterviewStateMachine.DeadlineReached();
            };
        }
        Instant now() {
            return switch (kind) {
                case DEADLINE_BEFORE -> NOW.plusSeconds(599);
                case DEADLINE_AT -> NOW.plusSeconds(600);
                case DEADLINE_AFTER -> NOW.plusSeconds(601);
                default -> NOW;
            };
        }
        @Override public String toString() { return status + " " + kind + " used=" + used + "/max=" + max; }
    }

    /** (used, max) contexts: no extension used yet / one left / none left / extensions disabled. */
    static final int[][] CONTEXTS = {{0, 2}, {1, 2}, {2, 2}, {0, 0}, {0, 1}, {1, 1}};

    static List<Case> allCases() {
        List<Case> out = new ArrayList<>();
        for (InterviewStatus st : InterviewStatus.values())
            for (Kind k : Kind.values())
                for (int[] c : CONTEXTS) {
                    if (c[0] > c[1]) continue; // never stored (DB check ck_ext_limit)
                    out.add(new Case(st, k, c[0], c[1]));
                }
        return out;
    }

    /** What the spec says should happen: {allowed, next, code}. */
    static Object[] oracle(Case c) {
        InterviewStatus st = c.status();
        boolean left = c.used() < c.max();
        switch (c.kind()) {
            case START:
                return st == InterviewStatus.CHECKED_IN ? ok(InterviewStatus.IN_INTERVIEW) : no("INVALID_STATE");
            case EXIT:
                return st == InterviewStatus.EXITED ? no("ALREADY_EXITED") : ok(InterviewStatus.EXITED);
            case DEADLINE_BEFORE:
            case DEADLINE_AT:
            case DEADLINE_AFTER: {
                boolean timed = st == InterviewStatus.CHECKED_IN || st == InterviewStatus.IN_INTERVIEW || st == InterviewStatus.EXTENDED;
                if (!timed) return no("INVALID_STATE");                          // T3/T5/T6 start only from these three
                if (c.kind() == Kind.DEADLINE_BEFORE) return no("NOT_DUE");     // "now >= deadline_at" is part of the guard
                return left ? ok(InterviewStatus.OVERTIME) : ok(InterviewStatus.TERMINATED);
            }
            case EXTEND_ACKED:
            case EXTEND_NOT_ACKED: {
                if (st == InterviewStatus.EXITED) return no("ALREADY_EXITED");
                if (st == InterviewStatus.TERMINATED || !left) return no("MAX_EXTENSIONS_REACHED");
                if (st != InterviewStatus.OVERTIME) return no("EXTEND_NOT_ALLOWED");   // only T4: OVERTIME -> EXTENDED
                return c.kind() == Kind.EXTEND_ACKED ? ok(InterviewStatus.EXTENDED) : no("EXTEND_NOT_ALLOWED");
            }
        }
        throw new AssertionError();
    }

    private static Object[] ok(InterviewStatus next) { return new Object[]{true, next, null}; }
    private static Object[] no(String code) { return new Object[]{false, null, code}; }

    static Stream<Arguments> matrix() { return allCases().stream().map(Arguments::of); }

    @ParameterizedTest(name = "{0}")
    @MethodSource("matrix")
    void everyCellOfTheMatrixBehavesAsTheSpecSays(Case c) {
        Decision d = machine.decide(c.interview(), c.command(), c.now());
        Object[] expected = oracle(c);
        assertThat(d.allowed()).as("allowed").isEqualTo(expected[0]);
        assertThat(d.next()).as("next status").isEqualTo(expected[1]);
        assertThat(d.code()).as("reject code").isEqualTo(expected[2]);
        if (!d.allowed()) assertThat(d.message()).as("readable reason").isNotBlank();
        else assertThat(d.message()).isNull();
    }

    @Test
    void theMatrixCoversEveryStatusAndEveryCommandKind() {
        List<Case> cases = allCases();
        assertThat(cases.stream().map(Case::status).collect(java.util.stream.Collectors.toSet())).containsExactlyInAnyOrder(InterviewStatus.values());
        assertThat(cases.stream().map(Case::kind).collect(java.util.stream.Collectors.toSet())).containsExactlyInAnyOrder(Kind.values());
        assertThat(cases).hasSize(6 * 7 * CONTEXTS.length);
    }

    @Test
    void theSetOfAllowedTransitionsIsExactlyTheSpecTable() {
        Set<String> seen = new LinkedHashSet<>();
        for (Case c : allCases()) {
            Decision d = machine.decide(c.interview(), c.command(), c.now());
            if (d.allowed()) seen.add(c.status() + "->" + d.next());
        }
        assertThat(seen).isEqualTo(SPEC_TRANSITIONS);
    }

    @Test
    void exitedIsTerminalNothingIsAllowedAfterIt() {
        for (Case c : allCases()) {
            if (c.status() != InterviewStatus.EXITED) continue;
            assertThat(machine.decide(c.interview(), c.command(), c.now()).allowed()).as(c.toString()).isFalse();
        }
    }

    // ---- named acceptance checks from spec section 12 ---------------------------------------------------------------

    @Test
    void extendFailsWithExtendNotAllowedUntilTheAlertIsAcknowledged() {
        Interview iv = Fixtures.interview(UUID.randomUUID(), InterviewStatus.OVERTIME, 0, 0, 2, NOW.minusSeconds(60));
        Decision d = machine.decide(iv, new InterviewStateMachine.Extend(false), NOW);
        assertThat(d.allowed()).isFalse();
        assertThat(d.code()).isEqualTo("EXTEND_NOT_ALLOWED");
        assertThat(d.message()).contains("acknowledged");
        assertThat(machine.decide(iv, new InterviewStateMachine.Extend(true), NOW).next()).isEqualTo(InterviewStatus.EXTENDED);
    }

    @Test
    void aThirdExtensionWithDefaultSettingsIsMaxExtensionsReached() {
        Interview iv = Fixtures.interview(UUID.randomUUID(), InterviewStatus.OVERTIME, 2, 2, 2, NOW.minusSeconds(60));
        assertThat(machine.decide(iv, new InterviewStateMachine.Extend(true), NOW).code()).isEqualTo("MAX_EXTENSIONS_REACHED");
    }

    @Test
    void afterTheLastExtensionRunsOutTheNextDeadlineTerminates() {
        Interview iv = Fixtures.interview(UUID.randomUUID(), InterviewStatus.EXTENDED, 2, 2, 2, NOW.minusSeconds(1));
        assertThat(machine.decide(iv, new InterviewStateMachine.DeadlineReached(), NOW).next()).isEqualTo(InterviewStatus.TERMINATED);
    }

    @Test
    void withNoExtensionsAllowedTheFirstDeadlineTerminatesStraightAway() {
        for (InterviewStatus st : new InterviewStatus[]{InterviewStatus.CHECKED_IN, InterviewStatus.IN_INTERVIEW}) {
            Interview iv = Fixtures.interview(UUID.randomUUID(), st, 0, 0, 0, NOW.minusSeconds(1));
            assertThat(machine.decide(iv, new InterviewStateMachine.DeadlineReached(), NOW).next()).isEqualTo(InterviewStatus.TERMINATED);
            assertThat(machine.decide(iv, new InterviewStateMachine.Extend(true), NOW).code()).isEqualTo("MAX_EXTENSIONS_REACHED");
        }
    }

    // ---- property style: random command sequences never break the invariants (spec section 13) ------------------------

    @Test
    void randomCommandSequencesNeverViolateTheInvariants() {
        Random rnd = new Random(20261214);
        for (int run = 0; run < 3000; run++) {
            int max = rnd.nextInt(4);
            InterviewStatus st = InterviewStatus.CHECKED_IN;
            int used = 0, cycle = 0;
            Instant now = NOW, deadline = NOW.plusSeconds(600);
            boolean exited = false;
            Instant lastDeadlineForCycle = deadline;
            for (int step = 0; step < 40; step++) {
                Interview iv = Fixtures.interview(UUID.randomUUID(), st, cycle, used, max, deadline);
                Command cmd = switch (rnd.nextInt(5)) {
                    case 0 -> new InterviewStateMachine.Start();
                    case 1 -> new InterviewStateMachine.Extend(rnd.nextBoolean());
                    case 2 -> new InterviewStateMachine.Exit();
                    default -> new InterviewStateMachine.DeadlineReached();
                };
                now = now.plusSeconds(rnd.nextInt(400));
                Decision d = machine.decide(iv, cmd, now);
                if (exited) assertThat(d.allowed()).as("EXITED is terminal").isFalse();
                if (!d.allowed()) {
                    assertThat(d.code()).isNotBlank();
                    continue;
                }
                assertThat(SPEC_TRANSITIONS).contains(st + "->" + d.next());
                if (d.next() == InterviewStatus.EXTENDED) { used++; cycle++; deadline = now.plusSeconds(900); assertThat(deadline).isAfter(lastDeadlineForCycle.minusSeconds(1)); lastDeadlineForCycle = deadline; }
                if (d.next() == InterviewStatus.TERMINATED) assertThat(used).as("terminated only when no extension is left").isEqualTo(max);
                if (d.next() == InterviewStatus.OVERTIME) assertThat(used).isLessThan(max);
                if (d.next() == InterviewStatus.EXITED) exited = true;
                st = d.next();
                assertThat(used).isLessThanOrEqualTo(max);
            }
        }
    }

    @Test
    void decisionAndEnumHelpersAreConsistent() {
        assertThat(EnumSet.allOf(InterviewStatus.class).stream().filter(InterviewStatus::live)).doesNotContain(InterviewStatus.EXITED).hasSize(5);
        assertThat(EnumSet.allOf(InterviewStatus.class).stream().filter(InterviewStatus::timed))
                .containsExactlyInAnyOrder(InterviewStatus.CHECKED_IN, InterviewStatus.IN_INTERVIEW, InterviewStatus.EXTENDED);
    }
}
