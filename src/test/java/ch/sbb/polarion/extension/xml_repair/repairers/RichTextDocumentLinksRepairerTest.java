package ch.sbb.polarion.extension.xml_repair.repairers;

import ch.sbb.polarion.extension.generic.fields.FieldType;
import ch.sbb.polarion.extension.generic.fields.model.FieldMetadata;
import ch.sbb.polarion.extension.generic.test_extensions.PlatformContextMockExtension;
import ch.sbb.polarion.extension.xml_repair.repairers.config.UserConfigs;
import ch.sbb.polarion.extension.xml_repair.service.XmlRepairPolarionService;
import ch.sbb.polarion.extension.xml_repair.service.model.DocumentProbe;
import ch.sbb.polarion.extension.xml_repair.service.model.Issue;
import ch.sbb.polarion.extension.xml_repair.service.model.IssueMetaInfo;
import ch.sbb.polarion.extension.xml_repair.service.model.repair.RepairContext;
import ch.sbb.polarion.extension.xml_repair.service.model.repair.RepairResult;
import ch.sbb.polarion.extension.xml_repair.util.Cache;
import com.polarion.alm.tracker.model.IModule;
import com.polarion.alm.tracker.model.IWorkItem;
import com.polarion.alm.tracker.model.IWorkflowObject;
import com.polarion.core.util.types.Text;
import com.polarion.subterra.base.data.identification.IContextId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.jetbrains.annotations.Nullable;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static ch.sbb.polarion.extension.xml_repair.testsupport.RepairerTestFixtures.createScanContext;
import static ch.sbb.polarion.extension.xml_repair.testsupport.RepairerTestFixtures.mockFields;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith({MockitoExtension.class, PlatformContextMockExtension.class})
@MockitoSettings(strictness = Strictness.LENIENT)
class RichTextDocumentLinksRepairerTest {

    private static final String PROJECT = "elibrary";
    private static final String FIELD = "description";
    private static final String CONTENT_FAILURE = "its content cannot be loaded: IllegalStateException: no such file";
    private static final String OUT_OF_SYNC = "Polarion data may be out of sync with the repository. A reindex may help.";
    private static final String CANNOT_READ = "Polarion returns a document for this link which the current user cannot read, so the link cannot be checked or fixed. " +
            "Check the permissions of the document, or reindex if Polarion data may be out of sync with the repository.";

    private final RichTextDocumentLinksRepairer repairer = new RichTextDocumentLinksRepairer();
    private XmlRepairPolarionService polarionService;
    private IWorkflowObject entity;

    @BeforeEach
    void setUp() {
        polarionService = mock(XmlRepairPolarionService.class);
        entity = mock(IWorkItem.class, RETURNS_DEEP_STUBS);
        when(entity.getPrototype().getName()).thenReturn(IWorkItem.PROTO);
        when(entity.getProjectId()).thenReturn(PROJECT);
        IContextId contextId = mock(IContextId.class);
        when(entity.getContextId()).thenReturn(contextId);
        Set<FieldMetadata> fields = mockFields(FieldType.TEXT, FIELD);
        when(polarionService.getAllFields(eq(IWorkItem.PROTO), any(), any(), eq(false),
                eq(FieldType.TEXT.getType()), eq(FieldType.RICH.getType()))).thenReturn(fields);
    }

    private static String link(String attributes) {
        return "<span class=\"polarion-rte-link\" data-type=\"document\" id=\"fake\" %s data-option-id=\"default\">".formatted(attributes);
    }

    private void content(String html) {
        when(entity.getValue(FIELD)).thenReturn(Text.html(html));
    }

    private static DocumentProbe found(String space, String name) {
        return new DocumentProbe(space, name, null, true, List.of());
    }

    private void probes(String space, String name, @Nullable String revision, DocumentProbe probe) {
        when(polarionService.probeDocument(PROJECT, space, name, revision)).thenReturn(probe);
    }

    private void exists(String project, String space, String name) {
        when(polarionService.probeDocument(project, space, name, null)).thenReturn(found(space, name));
    }

    private void resolvesTo(String space, String name, String newSpace, String newName) {
        // Polarion resolves a location which no longer exists through its rename map
        probes(space, name, null, found(newSpace, newName));
    }

    private List<Issue> scan() {
        return repairer.scan(entity, createScanContext(polarionService));
    }

    private RepairResult repair(String linkToFix) {
        IssueMetaInfo metaInfo = mock(IssueMetaInfo.class);
        when(metaInfo.getString("fieldId")).thenReturn(FIELD);
        when(metaInfo.getString("link")).thenReturn(linkToFix);
        when(metaInfo.serialize()).thenReturn("serialized");
        return repairer.repair(entity, new RepairContext(metaInfo, polarionService, new UserConfigs(), new Cache()));
    }

    @Test
    void scanIgnoresLinkToExistingDocument() {
        content("<p>" + link("data-item-name=\"Spec\" data-space-name=\"Design\"") + "</span></p>");
        exists(PROJECT, "Design", "Spec");

        assertTrue(scan().isEmpty());
        verify(polarionService, never()).findDocumentSpaces(anyString(), anyString());
    }

    @Test
    void scanKeepsDocumentsWithSimilarNamesApart() {
        // joined by '_', both links would make the same cache key, and the second would get the answer of the first
        String broken = link("data-item-name=\"A_Spec\" data-space-name=\"Design\"");
        content(link("data-item-name=\"Spec\" data-space-name=\"Design_A\"") + "</span>" + broken + "</span>");
        exists(PROJECT, "Design_A", "Spec");

        List<Issue> issues = scan();

        assertEquals(1, issues.size());
        assertTrue(issues.getFirst().getDescription().contains("document 'A_Spec' does not exist in the space 'Design'"));
    }

    @Test
    void scanIgnoresLinksOfOtherTypes() {
        content("<span class=\"polarion-rte-link\" data-type=\"workItem\" id=\"fake\" data-item-id=\"EL-1\" data-option-id=\"long\"></span>");

        assertTrue(scan().isEmpty());
        verify(polarionService, never()).probeDocument(anyString(), anyString(), anyString(), any());
    }

    @Test
    void scanReportsNewLocationOfMovedDocument() {
        String broken = link("data-item-name=\"Spec\" data-space-name=\"Design\"");
        content(broken + "</span>");
        when(polarionService.findDocumentSpaces(PROJECT, "Spec")).thenReturn(List.of("Archive"));

        List<Issue> issues = scan();

        assertEquals(1, issues.size());
        assertEquals("Broken link found: document 'Spec' does not exist in the space 'Design' of the project 'elibrary'. " +
                "The document was found in the space 'Archive', the link can be fixed.", issues.getFirst().getDescription());
        assertEquals(broken, issues.getFirst().getRawMetaInfo().getString("link"));
        assertEquals(FIELD, issues.getFirst().getRawMetaInfo().getString("fieldId"));
    }

    @Test
    void scanReportsDocumentFoundNowhere() {
        content(link("data-item-name=\"Spec\" data-space-name=\"Design\""));
        when(polarionService.findDocumentSpaces(PROJECT, "Spec")).thenReturn(List.of());

        assertEquals("Broken link found: document 'Spec' does not exist in the space 'Design' of the project 'elibrary'. " +
                "The link cannot be fixed: document 'Spec' was not found in any other space of the project.", scan().getFirst().getDescription());
    }

    @Test
    void scanReportsDocumentFoundInSeveralSpaces() {
        content(link("data-item-name=\"Spec\" data-space-name=\"Design\""));
        when(polarionService.findDocumentSpaces(PROJECT, "Spec")).thenReturn(List.of("Archive", "Drafts"));

        assertTrue(scan().getFirst().getDescription().endsWith(
                "The link cannot be fixed: document 'Spec' exists in several spaces ('Archive', 'Drafts')."));
    }

    @Test
    void scanUsesTheProjectAndRevisionOfTheLinkAndDecodesItsAttributes() {
        content(link("data-item-name=\"R&amp;D Spec\" data-space-name=\"Design\" data-scope=\"drivepilot\" data-revision=\"42\""));
        when(polarionService.findDocumentSpaces("drivepilot", "R&D Spec")).thenReturn(List.of("Archive", "Drafts"));
        // at the revision of the link the document was in one of them only
        when(polarionService.probeDocument("drivepilot", "Archive", "R&D Spec", "42")).thenReturn(new DocumentProbe("Archive", "R&D Spec", "42", true, List.of()));

        assertEquals("Broken link found: document 'R&D Spec:42' does not exist in the space 'Design' of the project 'drivepilot'. " +
                "The document was found in the space 'Archive', the link can be fixed.", scan().getFirst().getDescription());
    }

    @Test
    void scanTreatsMissingSpaceAsDefaultSpace() {
        content(link("data-item-name=\"Spec\""));
        exists(PROJECT, "_default", "Spec");

        assertTrue(scan().isEmpty());
    }

    @Test
    void scanCoversTheBodyOfADocument() {
        IModule module = mock(IModule.class, RETURNS_DEEP_STUBS);
        when(module.getPrototype().getName()).thenReturn(IModule.PROTO);
        when(module.getProjectId()).thenReturn(PROJECT);
        IContextId contextId = mock(IContextId.class);
        when(module.getContextId()).thenReturn(contextId);
        // the field listing does not return the body
        when(polarionService.getAllFields(eq(IModule.PROTO), any(), any(), eq(false),
                eq(FieldType.TEXT.getType()), eq(FieldType.RICH.getType()))).thenReturn(Set.of());
        when(module.getValue(IModule.KEY_HOMEPAGECONTENT)).thenReturn(Text.html(link("data-item-name=\"Spec\" data-space-name=\"Design\"")));
        when(polarionService.findDocumentSpaces(PROJECT, "Spec")).thenReturn(List.of("Archive"));

        List<Issue> issues = repairer.scan(module, createScanContext(polarionService));

        assertEquals(1, issues.size());
        assertEquals(IModule.KEY_HOMEPAGECONTENT, issues.getFirst().getRawMetaInfo().getString("fieldId"));
    }

    @Test
    void scanReportsEachOccurrence() {
        String broken = link("data-item-name=\"Spec\" data-space-name=\"Design\"") + "</span>";
        content(broken + " and " + broken);
        when(polarionService.findDocumentSpaces(PROJECT, "Spec")).thenReturn(List.of("Archive"));

        assertEquals(2, scan().size());
        // one lookup serves both
        verify(polarionService, times(1)).findDocumentSpaces(PROJECT, "Spec");
    }

    @Test
    void repairPointsTheLinkToTheNewSpace() {
        String broken = link("data-item-name=\"Spec\" data-space-name=\"Design\"");
        content("<p>" + broken + "</span></p>");
        when(polarionService.findDocumentSpaces(PROJECT, "Spec")).thenReturn(List.of("R&D"));

        RepairResult result = repair(broken);

        assertTrue(result.isSuccess());
        verify(entity).setValue(FIELD, Text.html("<p>" + link("data-item-name=\"Spec\" data-space-name=\"R&amp;D\"") + "</span></p>"));
    }

    @Test
    void repairAddsTheSpaceWhenTheLinkHasNone() {
        String broken = link("data-item-name=\"Spec\"");
        content(broken);
        when(polarionService.findDocumentSpaces(PROJECT, "Spec")).thenReturn(List.of("Archive"));

        assertTrue(repair(broken).isSuccess());
        verify(entity).setValue(FIELD, Text.html(link("data-space-name=\"Archive\" data-item-name=\"Spec\"")));
    }

    @Test
    void repairFixesOneOccurrencePerIssue() {
        String broken = link("data-item-name=\"Spec\" data-space-name=\"Design\"");
        content(broken + broken);
        when(polarionService.findDocumentSpaces(PROJECT, "Spec")).thenReturn(List.of("Archive"));

        assertTrue(repair(broken).isSuccess());
        verify(entity).setValue(FIELD, Text.html(link("data-item-name=\"Spec\" data-space-name=\"Archive\"") + broken));
    }

    @Test
    void repairLeavesAmbiguousLinkAlone() {
        String broken = link("data-item-name=\"Spec\" data-space-name=\"Design\"");
        content(broken);
        when(polarionService.findDocumentSpaces(PROJECT, "Spec")).thenReturn(List.of("Archive", "Drafts"));

        RepairResult result = repair(broken);

        assertFalse(result.isSuccess());
        assertEquals(Set.of("The link cannot be fixed: document 'Spec' exists in several spaces ('Archive', 'Drafts')."), result.getWarnings());
        verify(entity, never()).setValue(anyString(), any());
    }

    @Test
    void repairLeavesUnresolvableLinkAlone() {
        String broken = link("data-item-name=\"Spec\" data-space-name=\"Design\"");
        content(broken);
        when(polarionService.findDocumentSpaces(PROJECT, "Spec")).thenReturn(List.of());

        RepairResult result = repair(broken);

        assertFalse(result.isSuccess());
        assertEquals(Set.of("The link cannot be fixed: document 'Spec' was not found in any other space of the project."), result.getWarnings());
        verify(entity, never()).setValue(anyString(), any());
    }

    @Test
    void repairDoesNothingWhenTheDocumentIsBack() {
        String broken = link("data-item-name=\"Spec\" data-space-name=\"Design\"");
        content(broken);
        exists(PROJECT, "Design", "Spec");

        RepairResult result = repair(broken);

        assertFalse(result.isSuccess());
        assertEquals(Set.of("The link is not broken any more: document 'Spec' exists in the space 'Design'."), result.getWarnings());
        verify(entity, never()).setValue(anyString(), any());
    }

    @Test
    void repairReportsLinkGoneFromContent() {
        content("<p>changed</p>");

        RepairResult result = repair(link("data-item-name=\"Spec\" data-space-name=\"Design\""));

        assertFalse(result.isSuccess());
        assertEquals(1, result.getWarnings().size());
    }

    @Test
    void repairReportsFieldWhichIsNotText() {
        when(entity.getValue(FIELD)).thenReturn(42);

        RepairResult result = repair("any");

        assertFalse(result.isSuccess());
        assertEquals(Set.of("Field 'description' is not of type Text."), result.getWarnings());
    }

    @Test
    void scanReportsTheNewNameOfARenamedDocument() {
        content(link("data-item-name=\"Spec\" data-space-name=\"Design\""));
        resolvesTo("Design", "Spec", "Design", "Spec v2");

        assertEquals("Broken link found: document 'Spec' does not exist in the space 'Design' of the project 'elibrary'. " +
                "The document was renamed to 'Spec v2', the link can be fixed.", scan().getFirst().getDescription());
        verify(polarionService, never()).findDocumentSpaces(anyString(), anyString());
    }

    @Test
    void scanPrefersTheRenameMapToTheSearchByName() {
        content(link("data-item-name=\"Spec\" data-space-name=\"Design\""));
        resolvesTo("Design", "Spec", "Archive", "Spec");
        when(polarionService.findDocumentSpaces(PROJECT, "Spec")).thenReturn(List.of("Archive", "Drafts"));

        assertTrue(scan().getFirst().getDescription().endsWith("The document was moved to the space 'Archive', the link can be fixed."));
    }

    @Test
    void repairPointsTheLinkToTheRenamedDocumentNotToAnotherOneOfTheOldName() {
        String broken = link("data-item-name=\"Spec\" data-space-name=\"Design\"");
        content(broken);
        resolvesTo("Design", "Spec", "Design", "Spec v2");
        // an unrelated document which carries the old name
        when(polarionService.findDocumentSpaces(PROJECT, "Spec")).thenReturn(List.of("Archive"));

        assertTrue(repair(broken).isSuccess());
        verify(entity).setValue(FIELD, Text.html(link("data-item-name=\"Spec v2\" data-space-name=\"Design\"")));
    }

    @Test
    void repairPointsTheLinkToTheDocumentMovedAndRenamed() {
        String broken = link("data-item-name=\"Spec\" data-space-name=\"Design\"");
        content(broken);
        resolvesTo("Design", "Spec", "R&D", "R&D Spec");

        assertTrue(repair(broken).isSuccess());
        verify(entity).setValue(FIELD, Text.html(link("data-item-name=\"R&amp;D Spec\" data-space-name=\"R&amp;D\"")));
    }

    @Test
    void repairAddsTheSpaceAndRenamesWhenTheLinkHasNoSpace() {
        String broken = link("data-item-name=\"Spec\"");
        content(broken);
        resolvesTo("_default", "Spec", "Archive", "Spec v2");

        assertTrue(repair(broken).isSuccess());
        verify(entity).setValue(FIELD, Text.html(link("data-space-name=\"Archive\" data-item-name=\"Spec v2\"")));
    }

    @Test
    void scanExplainsAPinnedLinkWhichFailsAProbeAndIgnoresTheLocationPolarionReturns() {
        // at a revision Polarion returns the document as it was then, which says nothing about where it is now
        content(link("data-item-name=\"Spec\" data-space-name=\"Design\" data-revision=\"42\""));
        probes("Design", "Spec", "42", new DocumentProbe("Archive", "Spec v2", "42", true, List.of(CONTENT_FAILURE)));
        when(polarionService.findDocumentSpaces(PROJECT, "Spec")).thenReturn(List.of());

        assertEquals("Broken link found: document 'Spec:42' does not exist in the space 'Design' of the project 'elibrary'. " +
                "Polarion returns document 'Spec v2' in the space 'Archive' (revision 42), but " + CONTENT_FAILURE + ". " + OUT_OF_SYNC +
                " The link cannot be fixed: document 'Spec' was not found in any other space of the project.", scan().getFirst().getDescription());
        verify(polarionService, times(1)).probeDocument(PROJECT, "Design", "Spec", "42");
    }

    @Test
    void scanIgnoresAnIncompleteLocation() {
        content(link("data-item-name=\"Spec\" data-space-name=\"Design\""));
        resolvesTo("Design", "Spec", null, "Spec");
        when(polarionService.findDocumentSpaces(PROJECT, "Spec")).thenReturn(List.of());

        assertTrue(scan().getFirst().getDescription().endsWith("was not found in any other space of the project."));
    }

    @Test
    void scanExplainsWhatPolarionReturnsForADocumentWithBrokenData() {
        // Polarion data out of sync with the repository: the document moved, but Polarion still returns it from the old space
        content(link("data-item-name=\"Spec\" data-space-name=\"Design\""));
        probes("Design", "Spec", null, new DocumentProbe("Design", "Spec", "1234", true, List.of("it is unresolvable", CONTENT_FAILURE)));
        when(polarionService.findDocumentSpaces(PROJECT, "Spec")).thenReturn(List.of("Design", "Sensor Set"));

        assertEquals("Broken link found: document 'Spec' does not exist in the space 'Design' of the project 'elibrary'. " +
                "Polarion returns document 'Spec' in the space 'Design', but it is unresolvable and " + CONTENT_FAILURE + ". " + OUT_OF_SYNC +
                " The document was found in the space 'Sensor Set', the link can be fixed.", scan().getFirst().getDescription());
        // one probe answers whether the link is broken, where Polarion moved the document, and what is wrong with it
        verify(polarionService, times(1)).probeDocument(PROJECT, "Design", "Spec", null);
    }

    @Test
    void scanFallsBackToTheSearchByNameWhenTheRenameMapPointsToBrokenData() {
        content(link("data-item-name=\"Spec\" data-space-name=\"Design\""));
        probes("Design", "Spec", null, new DocumentProbe("Archive", "Spec v2", null, true, List.of(CONTENT_FAILURE)));
        when(polarionService.findDocumentSpaces(PROJECT, "Spec")).thenReturn(List.of("Sensor Set"));

        assertEquals("Broken link found: document 'Spec' does not exist in the space 'Design' of the project 'elibrary'. " +
                "Polarion returns document 'Spec v2' in the space 'Archive', but " + CONTENT_FAILURE + ". " + OUT_OF_SYNC +
                " The document was found in the space 'Sensor Set', the link can be fixed.", scan().getFirst().getDescription());
    }

    @Test
    void repairDoesNotPointTheLinkToTheBrokenDocumentTheRenameMapReturns() {
        // the search by name finds the very document the probe rejected
        content(link("data-item-name=\"Spec\" data-space-name=\"Design\""));
        DocumentProbe broken = new DocumentProbe("Archive", "Spec", null, true, List.of(CONTENT_FAILURE));
        probes("Design", "Spec", null, broken);
        probes("Archive", "Spec", null, broken);
        when(polarionService.findDocumentSpaces(PROJECT, "Spec")).thenReturn(List.of("Archive"));

        assertTrue(scan().getFirst().getDescription().contains("The link cannot be fixed"));
        assertFalse(repair(link("data-item-name=\"Spec\" data-space-name=\"Design\"")).isSuccess());
    }

    @Test
    void repairDoesNotChooseAnUnreadableDocumentLeftBesideABrokenOne() {
        // without the broken one, the unreadable one must not look like the only match
        String link = link("data-item-name=\"Spec\" data-space-name=\"Design\"");
        content(link);
        when(polarionService.findDocumentSpaces(PROJECT, "Spec")).thenReturn(List.of("Archive", "Restricted"));
        probes("Archive", "Spec", null, new DocumentProbe("Archive", "Spec", null, true, List.of(CONTENT_FAILURE)));
        probes("Restricted", "Spec", null, new DocumentProbe("Restricted", "Spec", null, false, List.of()));

        assertTrue(scan().getFirst().getDescription().contains("The link cannot be fixed"));
        assertFalse(repair(link).isSuccess());
    }

    @Test
    void anUnreadableDocumentKeepsAMatchByNameAmbiguous() {
        String link = link("data-item-name=\"Spec\" data-space-name=\"Design\"");
        content(link);
        when(polarionService.findDocumentSpaces(PROJECT, "Spec")).thenReturn(List.of("Drafts", "Restricted"));
        probes("Drafts", "Spec", null, found("Drafts", "Spec"));
        probes("Restricted", "Spec", null, new DocumentProbe("Restricted", "Spec", null, false, List.of()));

        assertTrue(scan().getFirst().getDescription().endsWith("The link cannot be fixed: document 'Spec' exists in several spaces ('Drafts', 'Restricted')."));
        assertFalse(repair(link).isSuccess());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " data-revision=\"42\""})
    void repairDoesNotPointTheLinkToADocumentTheUserCannotRead(String revision) {
        String link = link("data-item-name=\"Spec\" data-space-name=\"Design\"" + revision);
        content(link);
        when(polarionService.findDocumentSpaces(PROJECT, "Spec")).thenReturn(List.of("Restricted"));
        String rev = revision.isEmpty() ? null : "42";
        probes("Restricted", "Spec", rev, new DocumentProbe("Restricted", "Spec", rev, false, List.of()));

        assertEquals("Broken link found: document 'Spec%s' does not exist in the space 'Design' of the project 'elibrary'. ".formatted(rev == null ? "" : ":42") +
                "The link cannot be fixed: the current user cannot read document 'Spec' in the other space where it was found.", scan().getFirst().getDescription());
        assertFalse(repair(link).isSuccess());
    }

    @ParameterizedTest
    @MethodSource("probesWhichHideTheLocationPolarionReturns")
    void scanNamesTheLocationOfTheLinkWhenTheProbeHidesItsOwn(DocumentProbe probe, String failures) {
        content(link("data-item-name=\"Spec\" data-space-name=\"Design\""));
        probes("Design", "Spec", null, probe);
        when(polarionService.findDocumentSpaces(PROJECT, "Spec")).thenReturn(List.of());

        assertTrue(scan().getFirst().getDescription().contains(
                "Polarion returns document 'Spec' in the space 'Design', but " + failures + ". " + OUT_OF_SYNC));
    }

    static Stream<Arguments> probesWhichHideTheLocationPolarionReturns() {
        return Stream.of(
                // the user may not see where a confidential document went
                Arguments.of(new DocumentProbe("Secret", "Secret Spec", null, false, List.of("it is unresolvable")),
                        "it is unresolvable and the current user cannot read it"),
                Arguments.of(new DocumentProbe(null, "Spec", null, true, List.of("its location cannot be read")),
                        "its location cannot be read")
        );
    }

    @Test
    void scanDoesNotExplainADocumentWhichPassesTheProbe() {
        content(link("data-item-name=\"Spec\" data-space-name=\"Design\""));
        when(polarionService.findDocumentSpaces(PROJECT, "Spec")).thenReturn(List.of("Archive"));
        probes("Design", "Spec", null, found("Design", "Spec v2"));

        assertEquals("Broken link found: document 'Spec' does not exist in the space 'Design' of the project 'elibrary'. " +
                "The document was renamed to 'Spec v2', the link can be fixed.", scan().getFirst().getDescription());
    }

    @Test
    void scanReportsALinkTheUserCannotCheckWithoutSearchingForATarget() {
        content(link("data-item-name=\"Spec\" data-space-name=\"Design\""));
        probes("Design", "Spec", null, new DocumentProbe("Secret", "Secret Spec", null, false, List.of()));
        when(polarionService.findDocumentSpaces(PROJECT, "Spec")).thenReturn(List.of("Archive"));

        assertEquals("Unreadable link found: document 'Spec' in the space 'Design' of the project 'elibrary'. " + CANNOT_READ,
                scan().getFirst().getDescription());
        verify(polarionService, never()).findDocumentSpaces(anyString(), anyString());
    }

    @Test
    void repairLeavesALinkTheUserCannotCheckAlone() {
        String broken = link("data-item-name=\"Spec\" data-space-name=\"Design\"");
        content(broken);
        probes("Design", "Spec", null, new DocumentProbe("Secret", "Secret Spec", null, false, List.of()));
        when(polarionService.findDocumentSpaces(PROJECT, "Spec")).thenReturn(List.of("Archive"));

        RepairResult result = repair(broken);

        assertFalse(result.isSuccess());
        assertEquals(Set.of(CANNOT_READ), result.getWarnings());
        verify(entity, never()).setValue(anyString(), any());
        verify(polarionService, never()).findDocumentSpaces(anyString(), anyString());
    }

    @Test
    void repairPointsTheLinkOfADocumentWithBrokenDataToTheOtherSpace() {
        String broken = link("data-item-name=\"Spec\" data-space-name=\"Design\"");
        content(broken);
        probes("Design", "Spec", null, new DocumentProbe("Design", "Spec", null, true, List.of(CONTENT_FAILURE)));
        when(polarionService.findDocumentSpaces(PROJECT, "Spec")).thenReturn(List.of("Design", "Sensor Set"));

        RepairResult result = repair(broken);

        assertTrue(result.isSuccess());
        assertEquals(Set.of("Polarion returns document 'Spec' in the space 'Design', but " + CONTENT_FAILURE + ". " + OUT_OF_SYNC), result.getWarnings());
        verify(entity).setValue(FIELD, Text.html(link("data-item-name=\"Spec\" data-space-name=\"Sensor Set\"")));
        verify(polarionService, times(1)).probeDocument(PROJECT, "Design", "Spec", null);
    }

    @Test
    void repairExplainsWhyALinkWithBrokenDataCannotBeFixed() {
        String broken = link("data-item-name=\"Spec\" data-space-name=\"Design\"");
        content(broken);
        probes("Design", "Spec", null, new DocumentProbe("Design", "Spec", null, true, List.of(CONTENT_FAILURE)));
        when(polarionService.findDocumentSpaces(PROJECT, "Spec")).thenReturn(List.of());

        RepairResult result = repair(broken);

        assertFalse(result.isSuccess());
        assertEquals(List.of("Polarion returns document 'Spec' in the space 'Design', but " + CONTENT_FAILURE + ". " + OUT_OF_SYNC,
                "The link cannot be fixed: document 'Spec' was not found in any other space of the project."), List.copyOf(result.getWarnings()));
    }

    @Test
    void describesItself() {
        assertEquals("Rich text: Broken Links to Documents", repairer.getDisplayName());
        assertFalse(repairer.getDescription().isEmpty());
        assertTrue(repairer.getConfigs().isEmpty());
    }

}
