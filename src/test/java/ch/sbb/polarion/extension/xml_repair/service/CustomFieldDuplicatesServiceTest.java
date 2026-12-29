package ch.sbb.polarion.extension.xml_repair.service;

import ch.sbb.polarion.extension.generic.rest.exception.UnauthorizedException;
import ch.sbb.polarion.extension.generic.test_extensions.PlatformContextMockExtension;
import ch.sbb.polarion.extension.xml_repair.service.model.duplicates.CustomFieldDuplicateRef;
import ch.sbb.polarion.extension.xml_repair.service.model.duplicates.CustomFieldDuplicateRepairResult;
import ch.sbb.polarion.extension.xml_repair.service.model.duplicates.CustomFieldDuplicatesRepairParams;
import ch.sbb.polarion.extension.xml_repair.service.model.duplicates.CustomFieldDuplicatesScanResult;
import com.polarion.alm.projects.model.IProject;
import com.polarion.platform.persistence.ICustomFieldsService;
import com.polarion.platform.persistence.IPrototypeService;
import com.polarion.platform.persistence.model.IPrototype;
import com.polarion.platform.service.repository.IRepositoryConnection;
import com.polarion.subterra.base.data.model.IStructType;
import com.polarion.subterra.base.location.ILocation;
import com.polarion.subterra.base.location.Location;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Answers;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// the platform must be mocked before Mockito mocks the polarion service, whose superclass looks it up
@ExtendWith({PlatformContextMockExtension.class, MockitoExtension.class})
@MockitoSettings(strictness = Strictness.LENIENT)
class CustomFieldDuplicatesServiceTest {

    private static final String PROJECT_ID = "elibrary";
    private static final String PROJECT_ROOT = "/elibrary";
    private static final String WORK_ITEM_FIELDS = "/.polarion/tracker/fields/custom-fields.xml";
    private static final String REQUIREMENT_FIELDS = "/.polarion/tracker/fields/requirement-custom-fields.xml";
    private static final String DOCUMENT_FIELDS = "/.polarion/documents/fields/custom-fields.xml";

    private static final String CLEAN = "<fields>\n    <field id=\"a\" name=\"A\" type=\"string\"/>\n</fields>\n";
    private static final String DUPLICATED = """
            <fields>
                <field id="a" name="A" type="string"/>
                <field id="a" name="A" type="string"/>
                <field id="b" name="B" type="string"/>
                <field id="b" name="Other" type="string"/>
            </fields>
            """;

    @Mock
    private XmlRepairPolarionService polarionService;

    @Mock
    private IRepositoryConnection connection;

    @Mock(answer = Answers.RETURNS_DEEP_STUBS)
    private IProject project;

    @Mock
    private IPrototypeService prototypeService;

    private final Map<String, String> files = new LinkedHashMap<>();

    private CustomFieldDuplicatesService service;

    @BeforeEach
    void setUp() {
        service = new CustomFieldDuplicatesService(polarionService, prototypeService);
        // the data model: three prototypes with custom fields, one without, one which names no file, and two structures
        Map<String, IPrototype> prototypes = new LinkedHashMap<>();
        prototypes.put("WorkItem", prototype(true, ".polarion/tracker/fields/custom-fields.xml"));
        prototypes.put("Module", prototype(true, "/.polarion/documents/fields/custom-fields.xml"));
        prototypes.put("TestRun", prototype(true, ".polarion/testing/configuration/testrun-custom-fields.xml"));
        prototypes.put("User", prototype(true, ".polarion/users/custom-fields.xml"));
        prototypes.put("Revision", prototype(false, ".polarion/revisions/custom-fields.xml"));
        prototypes.put("Category", prototype(true, null));
        when(prototypeService.getPrototypeNames()).thenReturn(new ArrayList<>(prototypes.keySet()));
        when(prototypeService.getPrototype(any(String.class))).thenAnswer(invocation -> prototypes.get(invocation.<String>getArgument(0)));
        Map<String, IStructType> structures = new LinkedHashMap<>();
        structures.put("TestRecord", structure(true, ".polarion/testing/configuration/testrecord-custom-fields.xml"));
        structures.put("Comment", structure(false, ".polarion/comments/custom-fields.xml"));
        when(prototypeService.getStructPrototypeNames()).thenReturn(new ArrayList<>(structures.keySet()));
        when(prototypeService.getStructPrototype(any())).thenAnswer(invocation -> structures.get(invocation.<String>getArgument(0)));

        when(polarionService.getProject(PROJECT_ID)).thenReturn(project);
        when(project.getLocation()).thenReturn(Location.getLocationWithRepository("default", PROJECT_ROOT));
        when(polarionService.getReadOnlyConnection(any())).thenReturn(connection);
        when(polarionService.getConnection(any())).thenReturn(connection);
        when(project.can().read()).thenReturn(true);
        when(polarionService.userAuthorizedForRepair(PROJECT_ID)).thenReturn(true);
        when(polarionService.userCanModifyConfiguration(PROJECT_ID)).thenReturn(true);

        when(connection.exists(any())).thenAnswer(invocation -> isFolder(invocation.getArgument(0)) || isFile(invocation.getArgument(0)));
        when(connection.isFolder(any())).thenAnswer(invocation -> isFolder(invocation.getArgument(0)));
        when(connection.isFile(any())).thenAnswer(invocation -> isFile(invocation.getArgument(0)));
        when(connection.getSubLocations(any(), anyBoolean())).thenAnswer(invocation -> {
            ILocation folder = invocation.getArgument(0);
            List<ILocation> children = new ArrayList<>();
            // reversed, so that the order of the result is the service's doing
            new ArrayList<>(files.keySet()).reversed().stream()
                    .filter(path -> path.startsWith(folder.getLocationPath() + "/"))
                    .forEach(path -> children.add(Location.getLocationWithRepository("default", path)));
            children.add(folder.append("subfolder-custom-fields.xml"));
            return children;
        });
        when(connection.getContent(any())).thenAnswer(invocation -> content(files.get(invocation.<ILocation>getArgument(0).getLocationPath())));
    }

    private static IPrototype prototype(boolean allowsCustomFields, String definitionFile) {
        IPrototype prototype = mock(IPrototype.class);
        when(prototype.allowsCustomFields()).thenReturn(allowsCustomFields);
        when(prototype.getAnnotationValue(ICustomFieldsService.ANNOTATION_KEY_DEFINITION_FILE)).thenReturn(definitionFile);
        return prototype;
    }

    private static IStructType structure(boolean allowsCustomFields, String definitionFile) {
        IStructType structure = mock(IStructType.class);
        when(structure.allowsCustomFields()).thenReturn(allowsCustomFields);
        when(structure.getAnnotation(ICustomFieldsService.ANNOTATION_KEY_DEFINITION_FILE)).thenReturn(definitionFile);
        return structure;
    }

    private boolean isFile(ILocation location) {
        return files.containsKey(location.getLocationPath());
    }

    private boolean isFolder(ILocation location) {
        return files.keySet().stream().anyMatch(path -> path.startsWith(location.getLocationPath() + "/"));
    }

    private static InputStream content(String xml) {
        return new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8));
    }

    private static CustomFieldDuplicatesRepairParams params(String projectId, boolean removeDiffering, CustomFieldDuplicateRef... refs) {
        return new CustomFieldDuplicatesRepairParams(projectId, Arrays.asList(refs), removeDiffering);
    }

    @Test
    void testScanChecksTheDefinitionFilesOfTheProject() {
        files.put(PROJECT_ROOT + REQUIREMENT_FIELDS, DUPLICATED);
        files.put(PROJECT_ROOT + WORK_ITEM_FIELDS, CLEAN);
        files.put(PROJECT_ROOT + DOCUMENT_FIELDS, CLEAN);
        files.put(PROJECT_ROOT + "/.polarion/tracker/fields/enumeration.xml", DUPLICATED);
        files.put(PROJECT_ROOT + "/.polarion/other/custom-fields.xml", DUPLICATED);
        files.put(WORK_ITEM_FIELDS, DUPLICATED);

        CustomFieldDuplicatesScanResult result = service.scan(PROJECT_ID);

        assertEquals(List.of(PROJECT_ROOT + DOCUMENT_FIELDS, PROJECT_ROOT + WORK_ITEM_FIELDS, PROJECT_ROOT + REQUIREMENT_FIELDS), result.files());
        assertEquals(2, result.duplicates().size());
        assertEquals(PROJECT_ROOT + REQUIREMENT_FIELDS, result.duplicates().get(0).location());
        assertEquals("a", result.duplicates().get(0).fieldId());
        assertTrue(result.duplicates().get(0).identical());
        assertEquals("b", result.duplicates().get(1).fieldId());
        assertFalse(result.duplicates().get(1).identical());
        assertTrue(result.warnings().isEmpty());
    }

    @Test
    void testDefinitionPathsComeFromThePrototypesWhichAllowCustomFields() {
        assertEquals(List.of(
                ".polarion/documents/fields/custom-fields.xml",
                ".polarion/testing/configuration/testrecord-custom-fields.xml",
                ".polarion/testing/configuration/testrun-custom-fields.xml",
                ".polarion/tracker/fields/custom-fields.xml",
                ".polarion/users/custom-fields.xml"
        ), List.copyOf(service.getDefinitionPaths()));
    }

    @Test
    void testScanChecksOnlyTheFilesThePrototypesName() {
        String folder = PROJECT_ROOT + "/.polarion/testing/configuration/";
        files.put(folder + "testrun-custom-fields.xml", CLEAN);
        files.put(folder + "manual-testrun-custom-fields.xml", DUPLICATED);
        files.put(folder + "testrecord-custom-fields.xml", CLEAN);
        // not a definition file of any prototype, although it ends like one
        files.put(folder + "plan-custom-fields.xml", DUPLICATED);
        files.put(folder + "testrun-status-enum.xml", DUPLICATED);
        // the file a prototype names which does not allow custom fields
        files.put(PROJECT_ROOT + "/.polarion/revisions/custom-fields.xml", DUPLICATED);

        CustomFieldDuplicatesScanResult result = service.scan(PROJECT_ID);

        assertEquals(List.of(folder + "manual-testrun-custom-fields.xml", folder + "testrecord-custom-fields.xml", folder + "testrun-custom-fields.xml"), result.files());
        assertEquals(2, result.duplicates().size());
    }

    @Test
    void testProjectIsRequired() {
        files.put(WORK_ITEM_FIELDS, DUPLICATED);

        for (String projectId : Arrays.asList(null, "", " ")) {
            assertThrows(IllegalArgumentException.class, () -> service.scan(projectId));
            CustomFieldDuplicatesRepairParams params = params(projectId, true, new CustomFieldDuplicateRef(WORK_ITEM_FIELDS, "a"));
            assertThrows(IllegalArgumentException.class, () -> service.repair(params));
        }
        verify(connection, never()).setContent(any(), any());
    }

    @Test
    void testScanReportsFileWhichCannotBeChecked() {
        files.put(PROJECT_ROOT + WORK_ITEM_FIELDS, "<fields><field></fields>");
        files.put(PROJECT_ROOT + REQUIREMENT_FIELDS, DUPLICATED);

        CustomFieldDuplicatesScanResult result = service.scan(PROJECT_ID);

        assertEquals(2, result.files().size());
        assertEquals(2, result.duplicates().size());
        assertEquals(1, result.warnings().size());
        assertTrue(result.warnings().get(0).startsWith(PROJECT_ROOT + WORK_ITEM_FIELDS + ": The file is not well-formed XML"));
    }

    @Test
    void testRepairWritesEachFileOnce() throws IOException {
        String path = PROJECT_ROOT + REQUIREMENT_FIELDS;
        files.put(path, DUPLICATED);

        List<CustomFieldDuplicateRepairResult> results = service.repair(params(PROJECT_ID, false, new CustomFieldDuplicateRef(path, "a"), new CustomFieldDuplicateRef(path, "b")));

        assertEquals(List.of(
                new CustomFieldDuplicateRepairResult(path, "a", true, 1, 0, null),
                new CustomFieldDuplicateRepairResult(path, "b", false, 0, 1, "1 subsequent declaration differs from the first one and was kept.")
        ), results);
        ArgumentCaptor<InputStream> written = ArgumentCaptor.forClass(InputStream.class);
        verify(connection).setContent(eq(Location.getLocationWithRepository("default", path)), written.capture());
        assertEquals("""
                <fields>
                    <field id="a" name="A" type="string"/>
                    <field id="b" name="B" type="string"/>
                    <field id="b" name="Other" type="string"/>
                </fields>
                """,
                new String(written.getValue().readAllBytes(), StandardCharsets.UTF_8));
    }

    @Test
    void testRepairRemovesDifferingDeclarationsWhenAsked() throws IOException {
        String path = PROJECT_ROOT + REQUIREMENT_FIELDS;
        files.put(path, DUPLICATED);

        List<CustomFieldDuplicateRepairResult> results = service.repair(params(PROJECT_ID, true, new CustomFieldDuplicateRef(path, "b")));

        assertEquals(List.of(new CustomFieldDuplicateRepairResult(path, "b", true, 1, 0, null)), results);
        ArgumentCaptor<InputStream> written = ArgumentCaptor.forClass(InputStream.class);
        verify(connection).setContent(any(), written.capture());
        assertFalse(new String(written.getValue().readAllBytes(), StandardCharsets.UTF_8).contains("Other"));
    }

    @Test
    void testRepairDecidesPerFieldWhetherDifferingDeclarationsAreRemoved() throws IOException {
        String path = PROJECT_ROOT + REQUIREMENT_FIELDS;
        files.put(path, """
                <fields>
                    <field id="b" name="B" type="string"/>
                    <field id="b" name="Other B" type="string"/>
                    <field id="c" name="C" type="string"/>
                    <field id="c" name="Other C" type="string"/>
                    <field id="d" name="D" type="string"/>
                    <field id="d" name="Other D" type="string"/>
                </fields>
                """);

        // the request says "remove", 'c' says "keep" for itself, 'b' says "remove" and 'd' says nothing
        List<CustomFieldDuplicateRepairResult> results = service.repair(params(PROJECT_ID, true,
                new CustomFieldDuplicateRef(path, "b", true), new CustomFieldDuplicateRef(path, "c", false), new CustomFieldDuplicateRef(path, "d")));

        assertEquals(List.of(
                new CustomFieldDuplicateRepairResult(path, "b", true, 1, 0, null),
                new CustomFieldDuplicateRepairResult(path, "c", false, 0, 1, "1 subsequent declaration differs from the first one and was kept."),
                new CustomFieldDuplicateRepairResult(path, "d", true, 1, 0, null)
        ), results);
        ArgumentCaptor<InputStream> written = ArgumentCaptor.forClass(InputStream.class);
        verify(connection).setContent(any(), written.capture());
        String content = new String(written.getValue().readAllBytes(), StandardCharsets.UTF_8);
        assertFalse(content.contains("Other B"));
        assertTrue(content.contains("Other C"));
        assertFalse(content.contains("Other D"));
    }

    @Test
    void testRepairOfOneFieldOverridesTheRequestDefault() {
        String path = PROJECT_ROOT + REQUIREMENT_FIELDS;
        files.put(path, DUPLICATED);

        List<CustomFieldDuplicateRepairResult> results = service.repair(params(PROJECT_ID, false, new CustomFieldDuplicateRef(path, "b", true)));

        assertEquals(List.of(new CustomFieldDuplicateRepairResult(path, "b", true, 1, 0, null)), results);
        verify(connection).setContent(any(), any());
    }

    @Test
    void testFieldNamedTwiceKeepsDifferingDeclarationsUnlessEveryMentionRemovesThem() {
        String path = PROJECT_ROOT + REQUIREMENT_FIELDS;
        files.put(path, DUPLICATED);

        List<CustomFieldDuplicateRepairResult> results = service.repair(params(PROJECT_ID, false, new CustomFieldDuplicateRef(path, "b", true), new CustomFieldDuplicateRef(path, "b", false)));

        assertEquals(2, results.size());
        assertFalse(results.get(0).success());
        assertEquals(results.get(0), results.get(1));
        verify(connection, never()).setContent(any(), any());
    }

    @Test
    void testRepairDoesNotWriteAnUnchangedFile() {
        String path = PROJECT_ROOT + REQUIREMENT_FIELDS;
        files.put(path, DUPLICATED);

        List<CustomFieldDuplicateRepairResult> results = service.repair(params(PROJECT_ID, false, new CustomFieldDuplicateRef(path, "b"), new CustomFieldDuplicateRef(path, "gone")));

        assertFalse(results.get(0).success());
        assertFalse(results.get(1).success());
        verify(connection, never()).setContent(any(), any());
    }

    @Test
    void testRepairRefusesFileOutsideTheScope() {
        files.put(WORK_ITEM_FIELDS, DUPLICATED);
        files.put(PROJECT_ROOT + "/.polarion/tracker/fields/enumeration.xml", DUPLICATED);

        List<CustomFieldDuplicateRepairResult> results = service.repair(params(PROJECT_ID, true,
                new CustomFieldDuplicateRef(WORK_ITEM_FIELDS, "a"),
                new CustomFieldDuplicateRef(PROJECT_ROOT + "/.polarion/tracker/fields/enumeration.xml", "a")));

        assertEquals(2, results.size());
        results.forEach(result -> {
            assertFalse(result.success());
            assertEquals("Not a custom fields configuration file of this project.", result.message());
        });
        verify(connection, never()).setContent(any(), any());
    }

    @Test
    void testRepairReportsWriteFailurePerField() {
        String path = PROJECT_ROOT + REQUIREMENT_FIELDS;
        files.put(path, DUPLICATED);
        doThrow(new IllegalStateException("no write access")).when(connection).setContent(any(), any());

        List<CustomFieldDuplicateRepairResult> results = service.repair(params(PROJECT_ID, false, new CustomFieldDuplicateRef(path, "a")));

        assertEquals(List.of(new CustomFieldDuplicateRepairResult(path, "a", false, 0, 0, "Error during repair: no write access")), results);
    }

    @Test
    void testFileInAnotherEncodingIsReportedAndNotWritten() {
        String path = PROJECT_ROOT + REQUIREMENT_FIELDS;
        files.put(path, DUPLICATED);
        doAnswer(invocation -> new ByteArrayInputStream(
                DUPLICATED.replace("Other", "Gr\u00f6\u00dfe").getBytes(StandardCharsets.ISO_8859_1)))
                .when(connection).getContent(any());

        CustomFieldDuplicatesScanResult result = service.scan(PROJECT_ID);
        assertTrue(result.duplicates().isEmpty());
        assertEquals(List.of(path + ": The file is not encoded in UTF-8"), result.warnings());

        List<CustomFieldDuplicateRepairResult> results = service.repair(params(PROJECT_ID, false, new CustomFieldDuplicateRef(path, "a")));
        assertEquals(List.of(new CustomFieldDuplicateRepairResult(path, "a", false, 0, 0, "Error during repair: The file is not encoded in UTF-8")), results);
        verify(connection, never()).setContent(any(), any());
    }

    @Test
    void testRepairNeedsAuthorization() {
        when(polarionService.userAuthorizedForRepair(PROJECT_ID)).thenReturn(false);

        CustomFieldDuplicatesRepairParams projectParams = params(PROJECT_ID, false);
        assertEquals(XmlRepairPolarionService.MSG_NOT_AUTHORIZED_BY_ADMIN, assertThrows(UnauthorizedException.class, () -> service.repair(projectParams)).getMessage());
        verify(connection, never()).setContent(any(), any());
    }

    @Test
    void testRepairNeedsPermissionToModifyTheConfiguration() {
        String path = PROJECT_ROOT + REQUIREMENT_FIELDS;
        files.put(path, DUPLICATED);
        when(polarionService.userCanModifyConfiguration(PROJECT_ID)).thenReturn(false);

        CustomFieldDuplicatesRepairParams params = params(PROJECT_ID, false, new CustomFieldDuplicateRef(path, "a"));
        assertEquals(CustomFieldDuplicatesService.MSG_NO_CONFIGURATION_PERMISSION, assertThrows(UnauthorizedException.class, () -> service.repair(params)).getMessage());
        verify(connection, never()).setContent(any(), any());
    }

    @Test
    void testScanNeedsPermissionToReadTheProject() {
        files.put(PROJECT_ROOT + REQUIREMENT_FIELDS, DUPLICATED);
        when(project.can().read()).thenReturn(false);

        assertEquals(CustomFieldDuplicatesService.MSG_NO_READ_PERMISSION, assertThrows(UnauthorizedException.class, () -> service.scan(PROJECT_ID)).getMessage());
        verify(connection, never()).getContent(any());
    }

    @Test
    void testRepairRefusesIncompleteReferences() {
        CustomFieldDuplicatesRepairParams withoutList = new CustomFieldDuplicatesRepairParams(PROJECT_ID, null, false);
        assertThrows(IllegalArgumentException.class, () -> service.repair(withoutList));
        CustomFieldDuplicatesRepairParams withoutFieldId = params(PROJECT_ID, false, new CustomFieldDuplicateRef("/file", null));
        assertThrows(IllegalArgumentException.class, () -> service.repair(withoutFieldId));
        CustomFieldDuplicatesRepairParams withoutLocation = params(PROJECT_ID, false, new CustomFieldDuplicateRef(null, "a"));
        assertThrows(IllegalArgumentException.class, () -> service.repair(withoutLocation));
        CustomFieldDuplicatesRepairParams withNull = params(PROJECT_ID, false, (CustomFieldDuplicateRef) null);
        assertThrows(IllegalArgumentException.class, () -> service.repair(withNull));
    }

}
