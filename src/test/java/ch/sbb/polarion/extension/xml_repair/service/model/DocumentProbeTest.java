package ch.sbb.polarion.extension.xml_repair.service.model;

import com.polarion.platform.security.PermissionDeniedException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class DocumentProbeTest {

    @Test
    void testPermissionDeniedIsARuntimeException() {
        // the probe catches it before any other RuntimeException, to tell a missing permission from broken data
        assertTrue(RuntimeException.class.isAssignableFrom(PermissionDeniedException.class));
    }

    private static final String SPACE = "Design";
    private static final String NAME = "Spec";

    @ParameterizedTest
    @MethodSource("dataFailureLists")
    void testDescribeFailuresJoinsTheLastOneWithAnd(List<String> dataFailures, String expected) {
        assertEquals(expected, new DocumentProbe(SPACE, NAME, null, true, dataFailures).describeFailures());
    }

    @Test
    void testDescribeFailuresAddsThatTheUserCannotReadIt() {
        assertEquals("a and the current user cannot read it", new DocumentProbe(SPACE, NAME, null, false, List.of("a")).describeFailures());
    }

    static Stream<Arguments> dataFailureLists() {
        return Stream.of(
                Arguments.of(List.of("a"), "a"),
                Arguments.of(List.of("a", "b"), "a and b"),
                Arguments.of(List.of("a", "b", "c"), "a, b and c")
        );
    }

    @ParameterizedTest
    @MethodSource("probes")
    void testPassedAndUnreadableOnly(boolean readable, List<String> dataFailures, boolean passed, boolean unreadableOnly) {
        DocumentProbe probe = new DocumentProbe(SPACE, NAME, null, readable, dataFailures);
        assertEquals(passed, probe.passed());
        assertEquals(unreadableOnly, probe.unreadableOnly());
    }

    static Stream<Arguments> probes() {
        return Stream.of(
                Arguments.of(true, List.of(), true, false),
                Arguments.of(false, List.of(), false, true),
                Arguments.of(true, List.of("it is unresolvable"), false, false),
                Arguments.of(false, List.of("it is unresolvable"), false, false)
        );
    }

    @Test
    void testConfirmsTheRequestedLocationOnly() {
        DocumentProbe probe = new DocumentProbe(SPACE, NAME, null, true, List.of());
        assertTrue(probe.confirms(SPACE, NAME, null));
        assertFalse(probe.confirms("Archive", NAME, null));
        assertFalse(probe.confirms(SPACE, "Spec v2", null));
    }

    @Test
    void testConfirmsAnyLocationForAPinnedRevision() {
        // Polarion opens a pinned link from the history of the document, even if it sat in another space at that revision
        assertTrue(new DocumentProbe(SPACE, NAME, "42", true, List.of()).confirms("Archive", NAME, "42"));
    }

    @Test
    void testConfirmsNothingWhenAProbeFails() {
        assertFalse(new DocumentProbe(SPACE, NAME, null, false, List.of()).confirms(SPACE, NAME, null));
        assertFalse(new DocumentProbe(SPACE, NAME, "42", true, List.of("it is unresolvable")).confirms("Archive", NAME, "42"));
    }
}
