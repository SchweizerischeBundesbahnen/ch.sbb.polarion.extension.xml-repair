package ch.sbb.polarion.extension.xml_repair.service;

import ch.sbb.polarion.extension.generic.context.CurrentContextConfig;
import ch.sbb.polarion.extension.generic.exception.ObjectNotFoundException;
import ch.sbb.polarion.extension.generic.fields.FieldType;
import ch.sbb.polarion.extension.generic.fields.model.FieldMetadata;
import ch.sbb.polarion.extension.generic.rest.exception.UnauthorizedException;
import ch.sbb.polarion.extension.generic.settings.NamedSettings;
import ch.sbb.polarion.extension.generic.settings.NamedSettingsRegistry;
import ch.sbb.polarion.extension.generic.settings.SettingId;
import ch.sbb.polarion.extension.generic.test_extensions.CustomExtensionMock;
import ch.sbb.polarion.extension.generic.test_extensions.PlatformContextMockExtension;
import ch.sbb.polarion.extension.generic.test_extensions.TransactionalExecutorExtension;
import ch.sbb.polarion.extension.generic.util.ScopeUtils;
import ch.sbb.polarion.extension.xml_repair.service.model.*;
import ch.sbb.polarion.extension.xml_repair.repairers.BaseRepairer;
import ch.sbb.polarion.extension.xml_repair.repairers.BrokenLinkedWorkItemsRepairer;
import ch.sbb.polarion.extension.xml_repair.repairers.IRepairer;
import ch.sbb.polarion.extension.xml_repair.repairers.ModuleStructureLinkRoleRepairer;
import ch.sbb.polarion.extension.xml_repair.repairers.OutdatedCustomFieldsRepairer;
import ch.sbb.polarion.extension.xml_repair.repairers.TestRunBrokenLinksRepairer;
import ch.sbb.polarion.extension.xml_repair.repairers.config.UserConfigs;
import ch.sbb.polarion.extension.xml_repair.service.model.repair.RepairContext;
import ch.sbb.polarion.extension.xml_repair.service.model.repair.RepairParams;
import ch.sbb.polarion.extension.xml_repair.service.model.repair.RepairResult;
import ch.sbb.polarion.extension.xml_repair.service.model.scan.EntityRef;
import ch.sbb.polarion.extension.xml_repair.service.model.scan.ScanContext;
import ch.sbb.polarion.extension.xml_repair.service.model.scan.ScanControl;
import ch.sbb.polarion.extension.xml_repair.service.model.scan.ScanEntity;
import ch.sbb.polarion.extension.xml_repair.service.model.scan.ScanParams;
import ch.sbb.polarion.extension.xml_repair.service.model.scan.ScanResult;
import ch.sbb.polarion.extension.generic.settings.AuthorizationModel;
import ch.sbb.polarion.extension.xml_repair.settings.AuthorizationSettings;
import ch.sbb.polarion.extension.xml_repair.util.Cache;
import ch.sbb.polarion.extension.xml_repair.util.Report;
import com.polarion.alm.projects.IProjectService;
import com.polarion.alm.projects.model.IProject;
import com.polarion.alm.projects.model.IUniqueObject;
import com.polarion.alm.server.api.transaction.TransactionalExecutorImpl;
import com.polarion.alm.shared.api.ScopeWithTypeSelector;
import com.polarion.alm.shared.api.model.ModelObject;
import com.polarion.alm.shared.api.model.ModelObjectsSearch;
import com.polarion.alm.shared.api.model.PrototypeEnum;
import com.polarion.alm.shared.api.model.document.Document;
import com.polarion.alm.shared.api.model.document.DocumentSelector;
import com.polarion.alm.shared.api.model.eo.EnumOption;
import com.polarion.alm.shared.api.model.eo.Enumeration;
import com.polarion.alm.shared.api.model.eo.Enumerations;
import com.polarion.alm.shared.api.impl.ScopeFactoryImpl;
import com.polarion.alm.shared.api.transaction.ReadOnlyTransaction;
import com.polarion.alm.shared.api.transaction.internal.InternalReadOnlyTransaction;
import com.polarion.alm.shared.api.utils.collections.IterableWithSize;
import com.polarion.alm.shared.api.utils.internal.InternalPolarionUtils;
import com.polarion.alm.tracker.ITrackerService;
import com.polarion.platform.persistence.IDataService;
import com.polarion.alm.tracker.internal.model.UniqueObject;
import com.polarion.alm.tracker.model.IBaseline;
import com.polarion.alm.tracker.model.IModule;
import com.polarion.alm.tracker.model.ITestRun;
import com.polarion.alm.tracker.model.ITrackerProject;
import com.polarion.alm.tracker.model.IWorkItem;
import com.polarion.alm.tracker.model.ITypeOpt;
import com.polarion.alm.tracker.model.IWorkflowObject;
import com.polarion.alm.tracker.model.baselinecollection.IBaselineCollection;
import com.polarion.alm.tracker.model.baselinecollection.IBaselineCollectionElement;
import com.polarion.alm.tracker.model.ipi.IInternalBaselinesManager;
import com.polarion.platform.IPlatformService;
import com.polarion.platform.persistence.model.IPObjectList;
import com.polarion.platform.security.AdministrationPermission;
import com.polarion.platform.security.ISecurityService;
import com.polarion.platform.security.PermissionDeniedException;
import com.polarion.platform.service.repository.IRepositoryService;
import com.polarion.subterra.base.data.identification.IContextId;
import com.polarion.subterra.base.data.identification.IObjectId;
import com.polarion.subterra.base.data.model.IType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.*;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static ch.sbb.polarion.extension.xml_repair.testsupport.RepairerTestFixtures.mockFields;
import static ch.sbb.polarion.extension.xml_repair.service.XmlRepairPolarionService.MSG_NOT_AUTHORIZED_BY_ADMIN;
import static ch.sbb.polarion.extension.xml_repair.service.XmlRepairPolarionService.MSG_NO_PERMISSIONS;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith({MockitoExtension.class, PlatformContextMockExtension.class, TransactionalExecutorExtension.class})
@MockitoSettings(strictness = Strictness.LENIENT)
@CurrentContextConfig("xml-repair")
class XmlRepairPolarionServiceTest {

    @CustomExtensionMock
    protected ITrackerService trackerService;
    @CustomExtensionMock
    protected IProjectService projectService;
    @CustomExtensionMock
    protected ISecurityService securityService;
    @CustomExtensionMock
    protected IPlatformService platformService;
    @CustomExtensionMock
    protected IRepositoryService repositoryService;
    private XmlRepairPolarionService polarionService;

    @BeforeEach
    void beforeEach() {
        polarionService = spy(new XmlRepairPolarionService(trackerService, projectService, securityService, platformService, repositoryService));
    }

    // ---- repair(RepairParams) tests ----

    @Test
    void testRepairParamsWithWorkItem() {
        IWorkItem wi = mock(IWorkItem.class);
        when(wi.getProjectId()).thenReturn("proj");
        when(wi.getId()).thenReturn("WI-1");
        IssueMetaInfo metaInfo = IssueMetaInfo.create(wi);
        metaInfo.set(IssueMetaInfo.REPAIRER, "SomeRepairer");

        RepairParams params = new RepairParams();
        params.setIssueMetaInfos(List.of(metaInfo.serialize()));

        IWorkItem resolvedWi = mock(IWorkItem.class);
        doReturn(resolvedWi).when(polarionService).getWorkItem("proj", "WI-1", null);

        IssueMetaInfo resultMetaInfo = mock(IssueMetaInfo.class);
        when(resultMetaInfo.serialize()).thenReturn("serialized");
        RepairResult expectedResult = new RepairResult(resultMetaInfo, true);
        doReturn(expectedResult).when(polarionService).repairEntity(any(IUniqueObject.class), any(RepairContext.class));

        List<String> progress = new ArrayList<>();
        List<RepairResult> results = polarionService.repair(params, progress::add);

        assertEquals(1, results.size());
        assertTrue(results.getFirst().isSuccess());
        assertEquals(List.of("1 of 1"), progress);
        verify(polarionService).getWorkItem("proj", "WI-1", null);
    }

    @Test
    void testRepairParamsWithModule() {
        IModule mod = mock(IModule.class);
        when(mod.getProjectId()).thenReturn("proj");
        when(mod.getRelativePath()).thenReturn("Spec/MyDoc");
        IssueMetaInfo metaInfo = IssueMetaInfo.create(mod);
        metaInfo.set(IssueMetaInfo.REPAIRER, "SomeRepairer");

        RepairParams params = new RepairParams();
        params.setIssueMetaInfos(List.of(metaInfo.serialize()));

        IProject project = mock(IProject.class);
        doReturn(project).when(polarionService).getProject("proj");
        IModule resolvedModule = mock(IModule.class);
        doReturn(resolvedModule).when(polarionService).getModule(any(IProject.class), any());

        IssueMetaInfo resultMetaInfo = mock(IssueMetaInfo.class);
        when(resultMetaInfo.serialize()).thenReturn("serialized");
        RepairResult expectedResult = new RepairResult(resultMetaInfo, true);
        doReturn(expectedResult).when(polarionService).repairEntity(any(IUniqueObject.class), any(RepairContext.class));

        List<RepairResult> results = polarionService.repair(params, message -> {});

        assertEquals(1, results.size());
        verify(polarionService).getProject("proj");
    }

    @Test
    void testRepairParamsWithTestRun() {
        ITestRun testRun = mock(ITestRun.class);
        when(testRun.getProjectId()).thenReturn("proj");
        when(testRun.getId()).thenReturn("TR-1");
        IssueMetaInfo metaInfo = IssueMetaInfo.create(testRun);
        metaInfo.set(IssueMetaInfo.REPAIRER, "SomeRepairer");

        RepairParams params = new RepairParams();
        params.setIssueMetaInfos(List.of(metaInfo.serialize()));

        ITestRun resolvedTestRun = mock(ITestRun.class);
        doReturn(resolvedTestRun).when(polarionService).getTestRun("proj", "TR-1");
        IssueMetaInfo resultMetaInfo = mock(IssueMetaInfo.class);
        when(resultMetaInfo.serialize()).thenReturn("serialized");
        doReturn(new RepairResult(resultMetaInfo, true)).when(polarionService).repairEntity(eq(resolvedTestRun), any(RepairContext.class));

        List<RepairResult> results = polarionService.repair(params, message -> {});

        assertEquals(1, results.size());
        assertTrue(results.getFirst().isSuccess());
        verify(polarionService, never()).getWorkItem(anyString(), anyString(), any());
    }

    @Test
    void testGetTestRunResolvesByObjectId() {
        IProject project = mock(IProject.class);
        IContextId contextId = mock(IContextId.class);
        when(project.getContextId()).thenReturn(contextId);
        doReturn(project).when(polarionService).getProject("proj");
        IDataService dataService = mock(IDataService.class);
        when(trackerService.getDataService()).thenReturn(dataService);
        ITestRun testRun = mock(ITestRun.class);
        IObjectId objectId = mock(IObjectId.class);
        // the real ObjectId needs Guava at class init, which is not on the test classpath
        doReturn(objectId).when(polarionService).testRunObjectId(contextId, "TR-1");
        when(dataService.getInstance(objectId)).thenReturn(testRun);

        assertSame(testRun, polarionService.getTestRun("proj", "TR-1"));
    }

    @Test
    void testGetTestRunThrowsWhenUnresolvable() {
        IProject project = mock(IProject.class);
        doReturn(project).when(polarionService).getProject("proj");
        IDataService dataService = mock(IDataService.class);
        when(trackerService.getDataService()).thenReturn(dataService);
        ITestRun testRun = mock(ITestRun.class);
        when(testRun.isUnresolvable()).thenReturn(true);
        when(dataService.getInstance(any(IObjectId.class))).thenReturn(testRun);

        doReturn(mock(IObjectId.class)).when(polarionService).testRunObjectId(any(), eq("TR-1"));

        ObjectNotFoundException exception = assertThrows(ObjectNotFoundException.class, () -> polarionService.getTestRun("proj", "TR-1"));
        assertEquals("TestRun 'TR-1' not found in project 'proj'", exception.getMessage());
    }

    @Test
    void testRepairParamsMultipleItems() {
        IWorkItem wi1 = mock(IWorkItem.class);
        when(wi1.getProjectId()).thenReturn("proj");
        when(wi1.getId()).thenReturn("WI-1");
        IssueMetaInfo meta1 = IssueMetaInfo.create(wi1);

        IWorkItem wi2 = mock(IWorkItem.class);
        when(wi2.getProjectId()).thenReturn("proj");
        when(wi2.getId()).thenReturn("WI-2");
        IssueMetaInfo meta2 = IssueMetaInfo.create(wi2);

        RepairParams params = new RepairParams();
        params.setIssueMetaInfos(List.of(meta1.serialize(), meta2.serialize()));

        doReturn(mock(IWorkItem.class)).when(polarionService).getWorkItem(anyString(), anyString(), isNull());

        IssueMetaInfo resultMetaInfo = mock(IssueMetaInfo.class);
        when(resultMetaInfo.serialize()).thenReturn("serialized");
        doReturn(new RepairResult(resultMetaInfo, true)).when(polarionService).repairEntity(any(IUniqueObject.class), any(RepairContext.class));

        List<RepairResult> results = polarionService.repair(params, message -> {});

        assertEquals(2, results.size());
    }

    @Test
    void testRepairParamsFailedItemDoesNotStopOthers() {
        IWorkItem wi1 = mock(IWorkItem.class);
        when(wi1.getProjectId()).thenReturn("proj");
        when(wi1.getId()).thenReturn("WI-1");
        IssueMetaInfo meta1 = IssueMetaInfo.create(wi1);

        IWorkItem wi2 = mock(IWorkItem.class);
        when(wi2.getProjectId()).thenReturn("proj");
        when(wi2.getId()).thenReturn("WI-2");
        IssueMetaInfo meta2 = IssueMetaInfo.create(wi2);

        IWorkItem wi3 = mock(IWorkItem.class);
        when(wi3.getProjectId()).thenReturn("proj");
        when(wi3.getId()).thenReturn("WI-3");
        IssueMetaInfo meta3 = IssueMetaInfo.create(wi3);

        RepairParams params = new RepairParams();
        params.setIssueMetaInfos(List.of(meta1.serialize(), meta2.serialize(), meta3.serialize()));

        IWorkItem resolvedWi1 = mock(IWorkItem.class);
        IWorkItem resolvedWi3 = mock(IWorkItem.class);
        doReturn(resolvedWi1).when(polarionService).getWorkItem("proj", "WI-1", null);
        doThrow(new RuntimeException("Entity not found")).when(polarionService).getWorkItem("proj", "WI-2", null);
        doReturn(resolvedWi3).when(polarionService).getWorkItem("proj", "WI-3", null);

        IssueMetaInfo resultMetaInfo = mock(IssueMetaInfo.class);
        when(resultMetaInfo.serialize()).thenReturn("serialized");
        doReturn(new RepairResult(resultMetaInfo, true)).when(polarionService).repairEntity(any(IUniqueObject.class), any(RepairContext.class));

        List<RepairResult> results = polarionService.repair(params, message -> {});

        assertEquals(3, results.size());
        assertTrue(results.get(0).isSuccess());
        assertFalse(results.get(1).isSuccess());
        assertTrue(results.get(1).getWarnings().stream().anyMatch(w -> w.contains("Entity not found")));
        assertTrue(results.get(2).isSuccess());
    }

    @Test
    void testRepairParamsFailsFastForWorkItemWithRevision() {
        IWorkItem wi = mock(IWorkItem.class);
        when(wi.getProjectId()).thenReturn("proj");
        when(wi.getId()).thenReturn("WI-1");
        when(wi.getRevision()).thenReturn("42");
        IssueMetaInfo metaInfo = IssueMetaInfo.create(wi);

        RepairParams params = new RepairParams();
        params.setIssueMetaInfos(List.of(metaInfo.serialize()));

        List<RepairResult> results = polarionService.repair(params, message -> {});

        assertEquals(1, results.size());
        assertFalse(results.getFirst().isSuccess());
        assertTrue(results.getFirst().getWarnings().stream()
                .anyMatch(w -> w.contains("baseline/revision") && w.contains("switch to HEAD")));
        verify(polarionService, never()).getWorkItem(anyString(), anyString(), any());
        verify(polarionService, never()).getModule(any(), any());
        verify(polarionService, never()).repairEntity(any(IUniqueObject.class), any(RepairContext.class));
    }

    @Test
    void testRepairParamsFailsFastForModuleWithRevision() {
        IModule mod = mock(IModule.class);
        when(mod.getProjectId()).thenReturn("proj");
        when(mod.getRelativePath()).thenReturn("Spec/MyDoc");
        when(mod.getRevision()).thenReturn("100");
        IssueMetaInfo metaInfo = IssueMetaInfo.create(mod);

        RepairParams params = new RepairParams();
        params.setIssueMetaInfos(List.of(metaInfo.serialize()));

        List<RepairResult> results = polarionService.repair(params, message -> {});

        assertEquals(1, results.size());
        assertFalse(results.getFirst().isSuccess());
        assertTrue(results.getFirst().getWarnings().stream()
                .anyMatch(w -> w.contains("baseline/revision") && w.contains("switch to HEAD")));
        verify(polarionService, never()).getProject(anyString());
        verify(polarionService, never()).getModule(any(), any());
        verify(polarionService, never()).repairEntity(any(IUniqueObject.class), any(RepairContext.class));
    }

    @Test
    void testRepairParamsForwardsConfigs() {
        IWorkItem wi = mock(IWorkItem.class);
        when(wi.getProjectId()).thenReturn("proj");
        when(wi.getId()).thenReturn("WI-1");
        IssueMetaInfo metaInfo = IssueMetaInfo.create(wi);

        UserConfigs configs = new UserConfigs();
        configs.put("key", "value");

        RepairParams params = new RepairParams();
        params.setIssueMetaInfos(List.of(metaInfo.serialize()));
        params.setConfigs(configs);

        doReturn(mock(IWorkItem.class)).when(polarionService).getWorkItem(anyString(), anyString(), isNull());

        IssueMetaInfo resultMetaInfo = mock(IssueMetaInfo.class);
        when(resultMetaInfo.serialize()).thenReturn("serialized");
        doReturn(new RepairResult(resultMetaInfo, true)).when(polarionService).repairEntity(any(IUniqueObject.class), any(RepairContext.class));

        polarionService.repair(params, message -> {});

        verify(polarionService).repairEntity(any(IUniqueObject.class), argThat(ctx -> ctx.configs().containsKey("key")));
    }

    // ---- validateRepairParams tests ----

    @Test
    void testValidateRepairParamsAcceptsSerializedMetaInfos() {
        IWorkItem wi = mock(IWorkItem.class);
        when(wi.getProjectId()).thenReturn("proj");
        when(wi.getId()).thenReturn("WI-1");
        RepairParams params = new RepairParams();
        params.setIssueMetaInfos(List.of(IssueMetaInfo.create(wi).serialize()));

        assertDoesNotThrow(() -> polarionService.validateRepairParams(params));
    }

    @Test
    void testValidateRepairParamsAcceptsNoIssues() {
        RepairParams params = new RepairParams();
        params.setIssueMetaInfos(List.of());

        assertDoesNotThrow(() -> polarionService.validateRepairParams(params));
    }

    @Test
    void testValidateRepairParamsRefusesMissingList() {
        RepairParams params = new RepairParams();

        IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class, () -> polarionService.validateRepairParams(params));
        assertEquals("Issue meta infos are missing", thrown.getMessage());
    }

    @ParameterizedTest
    @MethodSource("emptyIssueMetaInfos")
    void testValidateRepairParamsRefusesEmptyEntry(String issueMetaInfo) {
        RepairParams params = new RepairParams();
        params.setIssueMetaInfos(Arrays.asList(Base64.getEncoder().encodeToString("{}".getBytes()), issueMetaInfo));

        IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class, () -> polarionService.validateRepairParams(params));
        assertEquals("Issue meta info at index 1 is empty", thrown.getMessage());
    }

    static Stream<String> emptyIssueMetaInfos() {
        return Stream.of(null, "", "  ");
    }

    @Test
    void testValidateRepairParamsRefusesInvalidBase64() {
        RepairParams params = new RepairParams();
        params.setIssueMetaInfos(List.of("eyJpZCI6 IldJLTEifQ=="));

        IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class, () -> polarionService.validateRepairParams(params));
        assertEquals("Invalid issue meta info at index 0: Illegal base64 character 20", thrown.getMessage());
    }

    @Test
    void testValidateRepairParamsRefusesBase64WhichIsNotJson() {
        RepairParams params = new RepairParams();
        params.setIssueMetaInfos(List.of(Base64.getEncoder().encodeToString("not json".getBytes())));

        IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class, () -> polarionService.validateRepairParams(params));
        assertTrue(thrown.getMessage().startsWith("Invalid issue meta info at index 0: "), thrown.getMessage());
    }

    // ---- repair(IUniqueObject, RepairContext) tests ----

    @Test
    void testRepairEntityFindsRepairerAndDelegates() {
        doNothing().when(polarionService).checkAccess(any());

        IssueMetaInfo metaInfo = mock(IssueMetaInfo.class);
        when(metaInfo.serialize()).thenReturn("serialized");
        when(metaInfo.getString(IssueMetaInfo.REPAIRER)).thenReturn("TestRepairer");

        RepairResult expectedResult = new RepairResult(metaInfo, true);
        TestRepairer repairer = new TestRepairer(expectedResult);
        doReturn(List.of(repairer)).when(polarionService).getRepairersForEntity(any());

        IWorkflowObject entity = mock(IWorkflowObject.class, RETURNS_DEEP_STUBS);
        RepairContext context = new RepairContext(metaInfo, polarionService, new UserConfigs(), new Cache());

        RepairResult result = polarionService.repairEntity(entity, context);

        assertSame(expectedResult, result);
        verify(polarionService).checkAccess(entity);
    }

    @Test
    void testRepairEntityWithNullType() {
        doNothing().when(polarionService).checkAccess(any());

        IssueMetaInfo metaInfo = mock(IssueMetaInfo.class);
        when(metaInfo.serialize()).thenReturn("serialized");

        var entity = mock(UniqueObject.class,
                withSettings().extraInterfaces(IWorkItem.class, IWorkflowObject.class).defaultAnswer(RETURNS_DEEP_STUBS));
        when(((IWorkflowObject) entity).getType()).thenReturn(null);
        when(entity.getReferencePath()).thenReturn("elibrary/WI-1");
        when(entity.getProjectId()).thenReturn("elibrary");
        when(entity.getId()).thenReturn("WI-1");

        RepairContext context = new RepairContext(metaInfo, polarionService, new UserConfigs(), new Cache());

        RepairResult result = polarionService.repairEntity(entity, context);

        assertFalse(result.isSuccess());
        assertTrue(result.getWarnings().stream().anyMatch(w -> w.contains("has no type")));
        verify(polarionService, never()).getRepairersForEntity(any());
    }

    @Test
    void testRepairEntityRepairerNotFound() {
        doNothing().when(polarionService).checkAccess(any());

        IssueMetaInfo metaInfo = mock(IssueMetaInfo.class);
        when(metaInfo.serialize()).thenReturn("serialized");
        when(metaInfo.getString(IssueMetaInfo.REPAIRER)).thenReturn("NonExistentRepairer");

        doReturn(List.of(new TestRepairer(null))).when(polarionService).getRepairersForEntity(any());

        IWorkflowObject entity = mock(IWorkflowObject.class, RETURNS_DEEP_STUBS);
        RepairContext context = new RepairContext(metaInfo, polarionService, new UserConfigs(), new Cache());

        assertThrows(IllegalArgumentException.class, () -> polarionService.repairEntity(entity, context));
    }

    // ---- isWorkItemExists tests ----

    @Test
    void testIsWorkItemExists() {
        IWorkItem workItemMock = mock(IWorkItem.class);
        when(polarionService.getWorkItem("elibrary", "EL-1", null)).thenReturn(workItemMock);
        when(polarionService.getWorkItem("elibrary", "EL-2", null)).thenThrow(ObjectNotFoundException.class);
        assertTrue(polarionService.isWorkItemExists("elibrary", "EL-1", null));
        assertFalse(polarionService.isWorkItemExists("elibrary", "EL-2", null));
    }

    @Test
    void testIsWorkItemExistsWithRevision() {
        doReturn(mock(IWorkItem.class)).when(polarionService).getWorkItem("elibrary", "EL-1", "42");
        assertTrue(polarionService.isWorkItemExists("elibrary", "EL-1", "42"));
    }

    // ---- document lookup tests ----

    @Test
    void testIsDocumentExists() {
        IModule design = mockModuleIn("Design", "Spec", false);
        doReturn(design).when(polarionService).getModule("elibrary", "Design", "Spec", null);
        doThrow(ObjectNotFoundException.class).when(polarionService).getModule("elibrary", "Archive", "Spec", "42");
        assertTrue(polarionService.isDocumentExists("elibrary", "Design", "Spec", null));
        assertFalse(polarionService.isDocumentExists("elibrary", "Archive", "Spec", "42"));
    }

    @Test
    void testIsDocumentExistsFalseForMovedDocument() {
        // Polarion resolves a location which no longer exists through its rename map: the module comes from the new space
        IModule moved = mockModuleIn("Archive", "Spec", false);
        doReturn(moved).when(polarionService).getModule("elibrary", "Design", "Spec", null);
        assertFalse(polarionService.isDocumentExists("elibrary", "Design", "Spec", null));
    }

    @Test
    void testIsDocumentExistsForALinkPinnedToARevisionBeforeTheMove() {
        // Polarion opens a pinned link from the history of the document, which sat in another space at that revision
        IModule historical = mockModuleIn("Design", "Spec", false);
        doReturn(historical).when(polarionService).getModule("elibrary", "Archive", "Spec", "42");
        assertTrue(polarionService.isDocumentExists("elibrary", "Archive", "Spec", "42"));
    }

    @Test
    void testFindDocumentLocation() {
        IModule moved = mockModuleIn("Archive", "Spec v2", false);
        doReturn(moved).when(polarionService).getModule("elibrary", "Design", "Spec", null);
        doThrow(ObjectNotFoundException.class).when(polarionService).getModule("elibrary", "Drafts", "Spec", "42");
        assertEquals(new DocumentLocation("Archive", "Spec v2"), polarionService.findDocumentLocation("elibrary", "Design", "Spec", null));
        assertNull(polarionService.findDocumentLocation("elibrary", "Drafts", "Spec", "42"));
    }

    @Test
    void testIsDocumentExistsFalseForRenamedDocument() {
        IModule renamed = mockModuleIn("Design", "Spec v2", false);
        doReturn(renamed).when(polarionService).getModule("elibrary", "Design", "Spec", null);
        assertFalse(polarionService.isDocumentExists("elibrary", "Design", "Spec", null));
    }

    @Test
    @SuppressWarnings("unchecked")
    void testFindDocumentSpaces() {
        IModule drafts = mockModuleIn("Drafts", "Spec", false);
        IModule archive = mockModuleIn("Archive", "Spec", false);
        IModule deleted = mockModuleIn("Deleted", "Spec", true);
        IModule looseMatch = mockModuleIn("Design", "Spec v2", false);
        IPObjectList<IModule> found = mock(IPObjectList.class);
        when(found.stream()).thenReturn(Stream.of(drafts, archive, deleted, looseMatch));
        IDataService dataService = mock(IDataService.class);
        when(trackerService.getDataService()).thenReturn(dataService);
        when(dataService.searchInstances(eq(IModule.PROTO), eq("(project.id:elibrary) AND (moduleName:Spec)"), isNull())).thenReturn(found);

        assertEquals(List.of("Archive", "Drafts"), polarionService.findDocumentSpaces("elibrary", "Spec"));
    }

    @Test
    void testProbeDocumentNullWhenPolarionFindsNoDocument() {
        doThrow(ObjectNotFoundException.class).when(polarionService).getModule("elibrary", "Design", "Spec", null);
        assertNull(polarionService.probeDocument("elibrary", "Design", "Spec", null));
    }

    @Test
    void testProbeDocumentOfAHealthyDocument() {
        IModule module = mockModuleIn("Design", "Spec", false);
        when(module.getRevision()).thenReturn("42");
        doReturn(module).when(polarionService).getModule("elibrary", "Design", "Spec", null);

        DocumentProbe probe = polarionService.probeDocument("elibrary", "Design", "Spec", null);

        assertNotNull(probe);
        assertEquals(new DocumentLocation("Design", "Spec"), probe.location());
        assertEquals("42", probe.revision());
        assertTrue(probe.readable());
        assertEquals(List.of(), probe.dataFailures());
        assertTrue(probe.passed());
    }

    @ParameterizedTest
    @MethodSource("modulesWithBrokenData")
    void testIsDocumentExistsFalseForAModuleWithBrokenData(String brokenProperty, Consumer<IModule> breakModule, String dataFailure) {
        // Polarion data out of sync with the repository: the module comes back from the requested location all the same
        IModule module = mockModuleIn("Design", "Spec", false);
        breakModule.accept(module);
        doReturn(module).when(polarionService).getModule("elibrary", "Design", "Spec", null);

        assertFalse(polarionService.isDocumentExists("elibrary", "Design", "Spec", null), brokenProperty);
        assertNull(polarionService.findDocumentLocation("elibrary", "Design", "Spec", null), brokenProperty);
        DocumentProbe probe = Objects.requireNonNull(polarionService.probeDocument("elibrary", "Design", "Spec", null));
        assertEquals(List.of(dataFailure), probe.dataFailures(), brokenProperty);
        assertTrue(probe.readable(), brokenProperty);
    }

    static Stream<Arguments> modulesWithBrokenData() {
        return Stream.of(
                Arguments.of("unresolvable", (Consumer<IModule>) module -> when(module.isUnresolvable()).thenReturn(true),
                        "it is unresolvable"),
                Arguments.of("unresolvable fails", (Consumer<IModule>) module -> when(module.isUnresolvable()).thenThrow(new IllegalStateException("stale")),
                        "it is unresolvable: IllegalStateException: stale"),
                Arguments.of("permissions fail", (Consumer<IModule>) module -> when(module.can()).thenThrow(new IllegalStateException("no permissions")),
                        "its permissions cannot be checked: IllegalStateException: no permissions"),
                Arguments.of("space fails", (Consumer<IModule>) module -> when(module.getModuleFolder()).thenThrow(new IllegalStateException("stale")),
                        "its location cannot be read: IllegalStateException: stale"),
                Arguments.of("name fails", (Consumer<IModule>) module -> when(module.getModuleName()).thenThrow(new IllegalStateException("stale")),
                        "its location cannot be read: IllegalStateException: stale"),
                Arguments.of("revision fails", (Consumer<IModule>) module -> when(module.getRevision()).thenThrow(new IllegalStateException()),
                        "its revision cannot be read: IllegalStateException"),
                Arguments.of("content fails", (Consumer<IModule>) module -> when(module.getHomePageContent()).thenThrow(new IllegalStateException("no such file")),
                        "its content cannot be loaded: IllegalStateException: no such file"),
                Arguments.of("created fails", (Consumer<IModule>) module -> when(module.getCreated()).thenThrow(new IllegalArgumentException("bad date\n\tat line 2")),
                        "its content cannot be loaded: IllegalArgumentException: bad date")
        );
    }

    @ParameterizedTest
    @MethodSource("modulesTheUserCannotRead")
    void testIsDocumentExistsFalseForAModuleTheUserCannotRead(String deniedProperty, Consumer<IModule> denyModule) {
        IModule module = mockModuleIn("Design", "Spec", false);
        denyModule.accept(module);
        doReturn(module).when(polarionService).getModule("elibrary", "Design", "Spec", null);

        assertFalse(polarionService.isDocumentExists("elibrary", "Design", "Spec", null), deniedProperty);
        assertNull(polarionService.findDocumentLocation("elibrary", "Design", "Spec", null), deniedProperty);
        DocumentProbe probe = Objects.requireNonNull(polarionService.probeDocument("elibrary", "Design", "Spec", null));
        assertFalse(probe.readable(), deniedProperty);
        assertEquals(List.of(), probe.dataFailures(), deniedProperty);
    }

    static Stream<Arguments> modulesTheUserCannotRead() {
        return Stream.of(
                Arguments.of("not readable", (Consumer<IModule>) module -> when(module.can().read()).thenReturn(false)),
                Arguments.of("permissions denied", (Consumer<IModule>) module -> {
                    PermissionDeniedException denied = permissionDenied();
                    when(module.can()).thenThrow(denied);
                }),
                Arguments.of("content denied", (Consumer<IModule>) module -> {
                    PermissionDeniedException denied = permissionDenied();
                    when(module.getHomePageContent()).thenThrow(denied);
                })
        );
    }

    private static PermissionDeniedException permissionDenied() {
        // its constructor needs the permission registry of a running Polarion
        return mock(PermissionDeniedException.class);
    }

    @Test
    void testProbeDocumentTruncatesALongExceptionMessage() {
        IModule module = mockModuleIn("Design", "Spec", false);
        when(module.getHomePageContent()).thenThrow(new IllegalStateException("x".repeat(300)));
        doReturn(module).when(polarionService).getModule("elibrary", "Design", "Spec", null);

        DocumentProbe probe = Objects.requireNonNull(polarionService.probeDocument("elibrary", "Design", "Spec", null));

        assertEquals(List.of("its content cannot be loaded: IllegalStateException: " + "x".repeat(200) + "..."), probe.dataFailures());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "File not found.|its content cannot be loaded: IllegalStateException: File not found",
            "...|its content cannot be loaded: IllegalStateException",
            "'\n  next line'|its content cannot be loaded: IllegalStateException: next line",
    })
    void testProbeDocumentTidiesTheExceptionMessage(String message, String expected) {
        IModule module = mockModuleIn("Design", "Spec", false);
        when(module.getHomePageContent()).thenThrow(new IllegalStateException(message.replace("\\n", "\n")));
        doReturn(module).when(polarionService).getModule("elibrary", "Design", "Spec", null);

        DocumentProbe probe = Objects.requireNonNull(polarionService.probeDocument("elibrary", "Design", "Spec", null));

        assertEquals(List.of(expected), probe.dataFailures());
    }

    @Test
    void testFindDocumentLocationNullForAMovedDocumentWithBrokenData() {
        // the rename map points to the new location, but the document there cannot be loaded
        IModule moved = mockModuleIn("Archive", "Spec v2", false);
        when(moved.getHomePageContent()).thenThrow(new IllegalStateException("no such file"));
        doReturn(moved).when(polarionService).getModule("elibrary", "Design", "Spec", null);

        assertNull(polarionService.findDocumentLocation("elibrary", "Design", "Spec", null));
    }

    @Test
    void testIsDocumentExistsFalseForAPinnedRevisionWhichFailsAProbe() {
        IModule historical = mockModuleIn("Design", "Spec", false);
        when(historical.getHomePageContent()).thenThrow(new IllegalStateException("no such file"));
        doReturn(historical).when(polarionService).getModule("elibrary", "Archive", "Spec", "42");
        assertFalse(polarionService.isDocumentExists("elibrary", "Archive", "Spec", "42"));
    }

    private static IModule mockModuleIn(String space, String name, boolean unresolvable) {
        IModule module = mock(IModule.class, RETURNS_DEEP_STUBS);
        when(module.getModuleFolder()).thenReturn(space);
        when(module.getModuleName()).thenReturn(name);
        when(module.isUnresolvable()).thenReturn(unresolvable);
        when(module.can().read()).thenReturn(true);
        return module;
    }

    // ---- Authorization tests ----

    @Test
    void testUserNotAuthorizedForRepair() {
        try {
            AuthorizationSettings settingsMock = mock(AuthorizationSettings.class);
            when(settingsMock.getFeatureName()).thenReturn(AuthorizationSettings.FEATURE_NAME);
            AuthorizationModel authorizationModel = new AuthorizationModel();
            authorizationModel.setGlobalRoles("repairer");
            authorizationModel.setProjectRoles("project_repairer");
            when(settingsMock.read(ScopeUtils.getScopeFromProject("projectId"), SettingId.fromName(NamedSettings.DEFAULT_NAME), null)).thenReturn(authorizationModel);
            NamedSettingsRegistry.INSTANCE.register(List.of(settingsMock));

            when(securityService.getCurrentUser()).thenReturn("user");
            when(securityService.getRolesForUser("user")).thenReturn(List.of("role1", "role2"));

            IProject projectMock = mock(IProject.class);
            when(projectService.getProject("projectId")).thenReturn(projectMock);

            ITrackerProject trackerProjectMock = mock(ITrackerProject.class);
            when(trackerService.getTrackerProject((IProject) any())).thenReturn(trackerProjectMock);
            IContextId contextIdMock = mock(IContextId.class);
            when(trackerProjectMock.getContextId()).thenReturn(contextIdMock);
            when(securityService.getRolesForUser("user", contextIdMock)).thenReturn(List.of("role3", "role4"));

            assertFalse(polarionService.userAuthorizedForRepair("projectId"));
        } finally {
            NamedSettingsRegistry.INSTANCE.clear();
        }
    }

    @Test
    void testUserAuthorizedForRepairByGlobalRole() {
        try {
            AuthorizationSettings settingsMock = mock(AuthorizationSettings.class);
            when(settingsMock.getFeatureName()).thenReturn(AuthorizationSettings.FEATURE_NAME);
            AuthorizationModel authorizationModel = new AuthorizationModel();
            authorizationModel.setGlobalRoles("repairer");
            authorizationModel.setProjectRoles("project_repairer");
            when(settingsMock.read(ScopeUtils.getScopeFromProject("projectId"), SettingId.fromName(NamedSettings.DEFAULT_NAME), null)).thenReturn(authorizationModel);
            NamedSettingsRegistry.INSTANCE.register(List.of(settingsMock));

            when(securityService.getCurrentUser()).thenReturn("user");
            when(securityService.getRolesForUser("user")).thenReturn(List.of("repairer", "role2"));

            assertTrue(polarionService.userAuthorizedForRepair("projectId"));
        } finally {
            NamedSettingsRegistry.INSTANCE.clear();
        }
    }

    @Test
    void testUserAuthorizedForRepairByProjectRole() {
        try {
            AuthorizationSettings settingsMock = mock(AuthorizationSettings.class);
            when(settingsMock.getFeatureName()).thenReturn(AuthorizationSettings.FEATURE_NAME);
            AuthorizationModel authorizationModel = new AuthorizationModel();
            authorizationModel.setGlobalRoles("repairer");
            authorizationModel.setProjectRoles("project_repairer");
            when(settingsMock.read(ScopeUtils.getScopeFromProject("projectId"), SettingId.fromName(NamedSettings.DEFAULT_NAME), null)).thenReturn(authorizationModel);
            NamedSettingsRegistry.INSTANCE.register(List.of(settingsMock));

            when(securityService.getCurrentUser()).thenReturn("user");
            when(securityService.getRolesForUser("user")).thenReturn(List.of("role1", "role2"));

            IProject projectMock = mock(IProject.class);
            when(projectService.getProject("projectId")).thenReturn(projectMock);

            ITrackerProject trackerProjectMock = mock(ITrackerProject.class);
            when(trackerService.getTrackerProject((IProject) any())).thenReturn(trackerProjectMock);
            IContextId contextIdMock = mock(IContextId.class);
            when(trackerProjectMock.getContextId()).thenReturn(contextIdMock);
            when(securityService.getRolesForUser("user", contextIdMock)).thenReturn(List.of("role3", "project_repairer"));

            assertTrue(polarionService.userAuthorizedForRepair("projectId"));
        } finally {
            NamedSettingsRegistry.INSTANCE.clear();
        }
    }

    @Test
    void testUserCanModifyConfigurationAsksPolarionForTheProject() {
        IProject projectMock = mock(IProject.class);
        when(projectService.getProject("projectId")).thenReturn(projectMock);
        ITrackerProject trackerProjectMock = mock(ITrackerProject.class);
        when(trackerService.getTrackerProject((IProject) any())).thenReturn(trackerProjectMock);
        IContextId contextIdMock = mock(IContextId.class);
        when(trackerProjectMock.getContextId()).thenReturn(contextIdMock);

        assertFalse(polarionService.userCanModifyConfiguration("projectId"));

        when(securityService.hasPermission(AdministrationPermission.forAction(AdministrationPermission.ACTION_MODIFY), contextIdMock)).thenReturn(true);
        assertTrue(polarionService.userCanModifyConfiguration("projectId"));
    }

    @Test
    void testCheckAccessNotAuthorizedByAdmin() {
        IWorkflowObject entity = mock(IWorkflowObject.class);
        when(entity.getProjectId()).thenReturn("projectId");
        doReturn(false).when(polarionService).userAuthorizedForRepair("projectId");

        UnauthorizedException exception = assertThrows(UnauthorizedException.class,
                () -> polarionService.checkAccess(entity));
        assertEquals(MSG_NOT_AUTHORIZED_BY_ADMIN, exception.getMessage());
    }

    @Test
    void testCheckAccessNoModifyPermission() {
        IWorkflowObject entity = mock(IWorkflowObject.class, RETURNS_DEEP_STUBS);
        when(entity.getProjectId()).thenReturn("projectId");
        doReturn(true).when(polarionService).userAuthorizedForRepair("projectId");
        when(entity.can().modify()).thenReturn(false);

        UnauthorizedException exception = assertThrows(UnauthorizedException.class,
                () -> polarionService.checkAccess(entity));
        assertEquals(MSG_NO_PERMISSIONS, exception.getMessage());
    }

    @Test
    void testCheckAccessAllowed() {
        IWorkflowObject entity = mock(IWorkflowObject.class, RETURNS_DEEP_STUBS);
        when(entity.getProjectId()).thenReturn("projectId");
        doReturn(true).when(polarionService).userAuthorizedForRepair("projectId");
        when(entity.can().modify()).thenReturn(true);

        assertDoesNotThrow(() -> polarionService.checkAccess(entity));
    }

    // ---- Repairer metadata tests ----

    @Test
    void testGetRepairerMetas() {
        assertEquals(14, polarionService.getRepairerMetas(EntityType.COLLECTION).size());
        assertEquals(14, polarionService.getRepairerMetas(EntityType.DOCUMENT).size());
        assertEquals(7, polarionService.getRepairerMetas(EntityType.WORKITEM).size());
        assertEquals(1, polarionService.getRepairerMetas(EntityType.TESTRUN).size());
    }

    /** The purge repairer backs its own page, so the "Repairers" block of General checks must not offer it. */
    @Test
    void testGetRepairerMetasExcludesPurgeRepairers() {
        for (EntityType entityType : EntityType.values()) {
            assertTrue(polarionService.getRepairerMetas(entityType).stream()
                    .noneMatch(meta -> meta.getId().equals(OutdatedCustomFieldsRepairer.class.getSimpleName())));
        }
    }

    @Test
    void testGetRepairersForEntityCollection() {
        var entity = mock(IBaselineCollection.class, RETURNS_DEEP_STUBS);
        when(entity.getPrototype().getName()).thenReturn(IBaselineCollection.PROTO);

        List<IRepairer> repairers = polarionService.getRepairersForEntity(entity);

        assertEquals(15, repairers.size());
        assertTrue(containsPurgeRepairer(repairers));
    }

    @Test
    void testGetRepairersForEntityDocument() {
        var entity = mock(IWorkflowObject.class, RETURNS_DEEP_STUBS);
        when(entity.getPrototype().getName()).thenReturn(IModule.PROTO);

        List<IRepairer> repairers = polarionService.getRepairersForEntity(entity);

        // One more than a collection: only a document carries a structure link role.
        assertEquals(16, repairers.size());
        assertTrue(containsPurgeRepairer(repairers));
        assertTrue(repairers.stream().anyMatch(ModuleStructureLinkRoleRepairer.class::isInstance));
    }

    // ---- clearStaleCaches ----

    @Test
    void testClearStaleCachesDoesNothingWhenNothingIsStale() {
        IDataService dataService = mock(IDataService.class);
        lenient().when(trackerService.getDataService()).thenReturn(dataService);

        // A failed repair, and a successful one that reported nothing stale.
        polarionService.clearStaleCaches(List.of(repairResult(false), repairResult(true)));

        verify(dataService, never()).clearCaches(anyCollection());
    }

    @Test
    void testClearStaleCachesSkipsFailedRepairs() {
        IDataService dataService = mock(IDataService.class);
        lenient().when(trackerService.getDataService()).thenReturn(dataService);

        // Whatever a failed repair collected before it gave up must not be acted on.
        RepairResult failed = repairResult(false);
        failed.addStaleCacheUris(Collections.singleton(null));

        polarionService.clearStaleCaches(List.of(failed));

        verify(dataService, never()).clearCaches(anyCollection());
    }

    private static RepairResult repairResult(boolean success) {
        IssueMetaInfo metaInfo = mock(IssueMetaInfo.class);
        when(metaInfo.serialize()).thenReturn("meta");
        return new RepairResult(metaInfo, success);
    }

    @Test
    void testGetRepairersForEntityWorkItem() {
        var entity = mock(IWorkflowObject.class, RETURNS_DEEP_STUBS);
        when(entity.getPrototype().getName()).thenReturn(IWorkItem.PROTO);

        List<IRepairer> repairers = polarionService.getRepairersForEntity(entity);

        assertEquals(8, repairers.size());
        assertTrue(containsPurgeRepairer(repairers));
    }

    @Test
    void testGetRepairersForEntityTestRun() {
        var entity = mock(IWorkflowObject.class, RETURNS_DEEP_STUBS);
        when(entity.getPrototype().getName()).thenReturn(ITestRun.PROTO);

        List<IRepairer> repairers = polarionService.getRepairersForEntity(entity);

        assertEquals(1, repairers.size());
        assertInstanceOf(TestRunBrokenLinksRepairer.class, repairers.getFirst());
    }

    /** /repair and /scan resolve a repairer through this list, so the purge one has to be reachable there. */
    private boolean containsPurgeRepairer(List<IRepairer> repairers) {
        return repairers.stream().anyMatch(OutdatedCustomFieldsRepairer.class::isInstance);
    }

    // ---- scanEntity validation tests ----

    @Test
    void testScanEntityThrowsWhenNoRepairersMatch() {
        var entity = mock(UniqueObject.class, withSettings()
                .extraInterfaces(IWorkItem.class, IWorkflowObject.class)
                .defaultAnswer(RETURNS_DEEP_STUBS));
        when(entity.getPrototype().getName()).thenReturn(IWorkItem.PROTO);
        when(entity.getReferencePath()).thenReturn("proj/WI-1");
        when(entity.getProjectId()).thenReturn("proj");
        when(entity.getId()).thenReturn("WI-1");

        ScanEntity scanEntity = ScanEntity.from(entity);
        ScanContext context = createTestScanContext(List.of("NonExistentRepairer"));

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> polarionService.scanEntity(scanEntity, context));
        assertTrue(exception.getMessage().contains("No repairers selected"));
        assertTrue(exception.getMessage().contains("WORKITEM"));
    }

    @Test
    void testScanEntityThrowsWhenRepairersListIsEmpty() {
        var entity = mock(UniqueObject.class, withSettings()
                .extraInterfaces(IWorkItem.class, IWorkflowObject.class)
                .defaultAnswer(RETURNS_DEEP_STUBS));
        when(entity.getPrototype().getName()).thenReturn(IWorkItem.PROTO);
        when(entity.getReferencePath()).thenReturn("proj/WI-1");
        when(entity.getProjectId()).thenReturn("proj");
        when(entity.getId()).thenReturn("WI-1");

        ScanEntity scanEntity = ScanEntity.from(entity);
        ScanContext context = createTestScanContext(List.of());

        assertThrows(IllegalArgumentException.class,
                () -> polarionService.scanEntity(scanEntity, context));
    }

    // ---- getAllFields tests ----

    @Test
    void testGetAllFieldsWithoutTypeFilter() {
        IContextId contextId = mock(IContextId.class);
        Set<FieldMetadata> generalFields = mockFields(FieldType.STRING, "id", "title");
        Set<FieldMetadata> customFields = mockFields(FieldType.INTEGER, "custom1", "custom2");

        doReturn(generalFields).when(polarionService).getGeneralFields("TestProto", contextId, "TestType");
        doReturn(customFields).when(polarionService).getCustomFields("TestProto", contextId, "TestType");

        Set<FieldMetadata> result = polarionService.getAllFields("TestProto", contextId, "TestType", false);

        assertEquals(4, result.size());
        assertTrue(result.containsAll(generalFields));
        assertTrue(result.containsAll(customFields));
    }

    @Test
    void testGetAllFieldsWithSingleTypeFilter() {
        IContextId contextId = mock(IContextId.class);
        IType stringType = FieldType.STRING.getType();

        Set<FieldMetadata> generalFields = mockFields(FieldType.STRING, "id", "title");
        Set<FieldMetadata> customFields = Set.of(
                mockFieldWithType("custom1", FieldType.STRING),
                mockFieldWithType("custom2", FieldType.INTEGER)
        );

        doReturn(generalFields).when(polarionService).getGeneralFields("TestProto", contextId, "TestType");
        doReturn(customFields).when(polarionService).getCustomFields("TestProto", contextId, "TestType");

        Set<FieldMetadata> result = polarionService.getAllFields("TestProto", contextId, "TestType", false, stringType);

        assertEquals(3, result.size());
        assertTrue(result.stream().allMatch(f -> f.getType().equals(stringType)));
    }

    @Test
    void testGetAllFieldsWithNonMatchingTypeFilter() {
        IContextId contextId = mock(IContextId.class);
        IType richTextType = FieldType.RICH.getType();

        Set<FieldMetadata> generalFields = mockFields(FieldType.STRING, "id", "title");
        Set<FieldMetadata> customFields = mockFields(FieldType.INTEGER, "custom1");

        doReturn(generalFields).when(polarionService).getGeneralFields("TestProto", contextId, "TestType");
        doReturn(customFields).when(polarionService).getCustomFields("TestProto", contextId, "TestType");

        Set<FieldMetadata> result = polarionService.getAllFields("TestProto", contextId, "TestType", false, richTextType);

        assertEquals(0, result.size());
    }

    @Test
    void testGetAllFieldsCompareTypeClassTrue() {
        IContextId contextId = mock(IContextId.class);
        IType filterType = mock(IType.class);
        IType sameClassType = mock(IType.class);

        FieldMetadata matchingField = mock(FieldMetadata.class);
        when(matchingField.getType()).thenReturn(sameClassType);

        doReturn(Set.of(matchingField)).when(polarionService).getGeneralFields("TestProto", contextId, "TestType");
        doReturn(Set.of()).when(polarionService).getCustomFields("TestProto", contextId, "TestType");

        Set<FieldMetadata> result = polarionService.getAllFields("TestProto", contextId, "TestType", true, filterType);

        // Both filterType and sameClassType are mocks of IType, so their classes match
        assertEquals(1, result.size());
    }

    @Test
    void testGetAllFieldsCompareTypeClassFalse() {
        IContextId contextId = mock(IContextId.class);
        IType filterType = mock(IType.class);
        IType differentType = mock(IType.class);

        FieldMetadata field = mock(FieldMetadata.class);
        when(field.getType()).thenReturn(differentType);

        doReturn(Set.of(field)).when(polarionService).getGeneralFields("TestProto", contextId, "TestType");
        doReturn(Set.of()).when(polarionService).getCustomFields("TestProto", contextId, "TestType");

        Set<FieldMetadata> result = polarionService.getAllFields("TestProto", contextId, "TestType", false, filterType);

        // Different mock instances, equals() returns false
        assertEquals(0, result.size());
    }

    // ---- scanEntity tests (null type, non-collection, collection) ----

    @Test
    void testScanEntityWithNullTypeAddsWarning() {
        var entity = mock(UniqueObject.class, withSettings()
                .extraInterfaces(IWorkItem.class, IWorkflowObject.class)
                .defaultAnswer(RETURNS_DEEP_STUBS));
        when(entity.getPrototype().getName()).thenReturn(IWorkItem.PROTO);
        when(entity.getReferencePath()).thenReturn("proj/WI-1");
        when(entity.getProjectId()).thenReturn("proj");
        when(entity.getId()).thenReturn("WI-1");
        when(((IWorkflowObject) entity).getType()).thenReturn(null);

        ScanEntity scanEntity = ScanEntity.from(entity);
        ScanContext context = createTestScanContext(List.of("TestRepairer"));

        polarionService.scanEntity(scanEntity, context);

        assertTrue(scanEntity.getWarnings().stream().anyMatch(w -> w.contains("has no type")));
        assertTrue(scanEntity.getIssues().isEmpty());
    }

    @Test
    void testScanEntityNonCollectionScansWithRepairers() {
        InternalReadOnlyTransaction transaction = mock(InternalReadOnlyTransaction.class, RETURNS_DEEP_STUBS);
        try (MockedStatic<TransactionalExecutorImpl> txMock = mockStatic(TransactionalExecutorImpl.class);
             MockedConstruction<EntityRenderer> ignored = mockConstruction(EntityRenderer.class)) {
            txMock.when(TransactionalExecutorImpl::currentTransaction).thenReturn(transaction);

            var entity = mock(UniqueObject.class, withSettings()
                    .extraInterfaces(IWorkItem.class, IWorkflowObject.class)
                    .defaultAnswer(RETURNS_DEEP_STUBS));
            when(entity.getPrototype().getName()).thenReturn(IWorkItem.PROTO);
            when(entity.getReferencePath()).thenReturn("proj/WI-1");
            when(entity.getProjectId()).thenReturn("proj");
            when(entity.getId()).thenReturn("WI-1");
            ITypeOpt typeOptMock = mock(ITypeOpt.class);
            when(((IWorkflowObject) entity).getType()).thenReturn(typeOptMock);

            ScanEntity scanEntity = ScanEntity.from(entity);
            ScanContext context = new ScanContext(polarionService, List.of("TestRepairer"), new UserConfigs(), new Report(), new Cache());

            doReturn(List.of(new TestRepairer(null))).when(polarionService).getRepairersForEntity(any());

            polarionService.scanEntity(scanEntity, context);

            assertTrue(scanEntity.getIssues().isEmpty()); // TestRepairer returns empty list
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void testScanEntityCollectionScansSubitems() {
        InternalReadOnlyTransaction transaction = mock(InternalReadOnlyTransaction.class, RETURNS_DEEP_STUBS);
        try (MockedStatic<TransactionalExecutorImpl> txMock = mockStatic(TransactionalExecutorImpl.class);
             MockedConstruction<EntityRenderer> ignored = mockConstruction(EntityRenderer.class, (mock, ctx) ->
                     when(mock.renderEntity(any())).thenReturn(new LinkedHashMap<>()))) {
            txMock.when(TransactionalExecutorImpl::currentTransaction).thenReturn(transaction);

            var collection = mock(UniqueObject.class, withSettings()
                    .extraInterfaces(IBaselineCollection.class)
                    .defaultAnswer(RETURNS_DEEP_STUBS));
            when(collection.getPrototype().getName()).thenReturn(IBaselineCollection.PROTO);
            when(collection.getProjectId()).thenReturn("proj");
            when(collection.getId()).thenReturn("COL-1");

            var module = mock(UniqueObject.class, withSettings()
                    .extraInterfaces(IModule.class, IWorkflowObject.class)
                    .defaultAnswer(RETURNS_DEEP_STUBS));
            when(module.getProjectId()).thenReturn("proj");
            when(((IModule) module).getModuleFolder()).thenReturn("Spec");
            when(((IModule) module).getModuleName()).thenReturn("MyDoc");
            when(module.getId()).thenReturn("MyDoc");
            when(module.getPrototype().getName()).thenReturn(IModule.PROTO);
            when(module.getReferencePath()).thenReturn("proj/Spec/MyDoc");

            IBaselineCollectionElement element = mock(IBaselineCollectionElement.class);
            when(element.getObjectWithRevision()).thenReturn(module);
            when(((IBaselineCollection) collection).getElements()).thenReturn(List.of(element));

            ScanEntity scanEntity = ScanEntity.from(collection);
            ScanContext context = new ScanContext(polarionService, List.of("TestRepairer"), new UserConfigs(), new Report(), new Cache());

            // submodule will trigger scanEntity recursively, which will hit the non-collection branch
            doReturn(List.of(new TestRepairer(null))).when(polarionService).getRepairersForEntity(any());
            ITypeOpt typeOptMock = mock(ITypeOpt.class);
            when(((IWorkflowObject) module).getType()).thenReturn(typeOptMock);

            // DocumentSelector inherits revision() from ModelObjectSelector<T, S, R>; Mockito's deep-stub
            // cannot resolve S, so revision() returns a ModelObjectSelector mock and the bytecode cast
            // to DocumentSelector fails. Override the chain explicitly.
            DocumentSelector<Document> documentSelector = mock(DocumentSelector.class);
            Document documentMock = mock(Document.class);
            when(documentSelector.projectSpaceAndName(any(), any(), any())).thenReturn(documentMock);
            DocumentSelector<? extends Document> getBySelector = transaction.documents().getBy();
            doReturn(documentSelector).when(getBySelector).revision(any());

            polarionService.scanEntity(scanEntity, context);

            assertEquals(1, scanEntity.getSubitems().size());
            assertEquals("proj", scanEntity.getSubitems().getFirst().getProjectId());
        }
    }

    // ---- scan() method tests ----

    @Test
    void testScanEmptyQueryReturnsEmptyResult() {
        ScanParams params = new ScanParams();
        params.setProjectId("proj");
        params.setEntityType(EntityType.WORKITEM);
        params.setLimit(10);
        params.setRepairers(List.of("TestRepairer"));

        doReturn(List.of()).when(polarionService).queryEntities(anyString(), any(PrototypeEnum.class), isNull(), isNull(), isNull(), isNull(), anyInt(), anyInt());

        ScanResult result = polarionService.scan(params, ScanControl.NONE);

        assertTrue(result.getItems().isEmpty());
        assertNotNull(result.getReport());
    }

    @Test
    void testScanBasicFlow() {
        InternalReadOnlyTransaction transaction = mock(InternalReadOnlyTransaction.class, RETURNS_DEEP_STUBS);
        try (MockedStatic<TransactionalExecutorImpl> txMock = mockStatic(TransactionalExecutorImpl.class);
             MockedConstruction<EntityRenderer> ignored2 = mockConstruction(EntityRenderer.class, (mock, ctx) ->
                     when(mock.renderEntity(any())).thenReturn(new LinkedHashMap<>()))) {
            txMock.when(TransactionalExecutorImpl::currentTransaction).thenReturn(transaction);

            ModelObject modelObject = createMockModelObject("WI-1");

            ScanParams params = new ScanParams();
            params.setProjectId("proj");
            params.setEntityType(EntityType.WORKITEM);
            params.setLimit(10);
            params.setRepairers(List.of("TestRepairer"));

            doReturn(List.of(modelObject)).doReturn(List.of())
                    .when(polarionService).queryEntities(anyString(), any(PrototypeEnum.class), isNull(), isNull(), isNull(), isNull(), anyInt(), anyInt());
            doReturn(List.of(new TestRepairer(null))).when(polarionService).getRepairersForEntity(any());

            ScanResult result = polarionService.scan(params, ScanControl.NONE);

            assertEquals(1, result.getItems().size());
            assertNotNull(result.getReport());
        }
    }

    @Test
    void testScanStopsAtNextEntityAndKeepsWhatItFound() {
        InternalReadOnlyTransaction transaction = mock(InternalReadOnlyTransaction.class, RETURNS_DEEP_STUBS);
        try (MockedStatic<TransactionalExecutorImpl> txMock = mockStatic(TransactionalExecutorImpl.class);
             MockedConstruction<EntityRenderer> ignored2 = mockConstruction(EntityRenderer.class, (mock, ctx) ->
                     when(mock.renderEntity(any())).thenReturn(new LinkedHashMap<>()))) {
            txMock.when(TransactionalExecutorImpl::currentTransaction).thenReturn(transaction);

            ScanParams params = new ScanParams();
            params.setProjectId("proj");
            params.setEntityType(EntityType.WORKITEM);
            params.setLimit(10);
            params.setRepairers(List.of("TestRepairer"));

            doReturn(List.of(createMockModelObject("WI-1"), createMockModelObject("WI-2")))
                    .when(polarionService).queryEntities(anyString(), any(PrototypeEnum.class), isNull(), isNull(), isNull(), isNull(), anyInt(), anyInt());
            doReturn(List.of(new TestRepairer(null))).when(polarionService).getRepairersForEntity(any());

            List<String> progress = new ArrayList<>();
            ScanControl control = new ScanControl() {
                @Override
                public String stopReason() {
                    // asked before each entity: the second one is never scanned
                    return progress.isEmpty() ? null : "Stopped by test";
                }

                @Override
                public void reportProgress(String message) {
                    progress.add(message);
                }
            };

            ScanResult result = polarionService.scan(params, control);

            assertEquals(1, result.getItems().size());
            assertEquals(List.of("1 item scanned, 0 with issues"), progress);
            assertTrue(result.getReport().contains("WARN: Stopped by test"));
        }
    }

    @Test
    void testScanReportsAStopWhichCameDuringTheLastEntity() {
        InternalReadOnlyTransaction transaction = mock(InternalReadOnlyTransaction.class, RETURNS_DEEP_STUBS);
        try (MockedStatic<TransactionalExecutorImpl> txMock = mockStatic(TransactionalExecutorImpl.class);
             MockedConstruction<EntityRenderer> ignored = mockConstruction(EntityRenderer.class, (mock, ctx) ->
                     when(mock.renderEntity(any())).thenReturn(new LinkedHashMap<>()))) {
            txMock.when(TransactionalExecutorImpl::currentTransaction).thenReturn(transaction);

            ScanParams params = new ScanParams();
            params.setProjectId("proj");
            params.setEntityType(EntityType.WORKITEM);
            params.setLimit(10);
            params.setRepairers(List.of("TestRepairer"));

            doReturn(List.of(createMockModelObject("WI-1")))
                    .when(polarionService).queryEntities(anyString(), any(PrototypeEnum.class), isNull(), isNull(), isNull(), isNull(), anyInt(), anyInt());
            doReturn(List.of(new TestRepairer(null))).when(polarionService).getRepairersForEntity(any());
            ScanControl control = mock(ScanControl.class);
            // asked before the only entity, then once more after it
            when(control.stopReason()).thenReturn(null, "Stopped by test");

            ScanResult result = polarionService.scan(params, control);

            assertEquals(1, result.getItems().size());
            assertTrue(result.getReport().contains("WARN: Stopped by test"));
        }
    }

    @Test
    void testScanWithHideValidDoesNotQueryFurtherBatchesOnceStopped() {
        InternalReadOnlyTransaction transaction = mock(InternalReadOnlyTransaction.class, RETURNS_DEEP_STUBS);
        try (MockedStatic<TransactionalExecutorImpl> txMock = mockStatic(TransactionalExecutorImpl.class);
             MockedConstruction<EntityRenderer> ignored = mockConstruction(EntityRenderer.class, (mock, ctx) ->
                     when(mock.renderEntity(any())).thenReturn(new LinkedHashMap<>()))) {
            txMock.when(TransactionalExecutorImpl::currentTransaction).thenReturn(transaction);

            ScanParams params = new ScanParams();
            params.setProjectId("proj");
            params.setEntityType(EntityType.WORKITEM);
            params.setLimit(10);
            params.setHideValid(true);
            params.setRepairers(List.of("TestRepairer"));

            // every batch is clean, so without the stop the scan would query batch after batch
            doReturn(List.of(createMockModelObject("WI-1"), createMockModelObject("WI-2")))
                    .when(polarionService).queryEntities(anyString(), any(PrototypeEnum.class), isNull(), isNull(), isNull(), isNull(), anyInt(), anyInt());
            doReturn(List.of(new TestRepairer(null))).when(polarionService).getRepairersForEntity(any());
            ScanControl control = mock(ScanControl.class);
            when(control.stopReason()).thenReturn(null, "Stopped by test");

            ScanResult result = polarionService.scan(params, control);

            assertTrue(result.getItems().isEmpty());
            verify(polarionService).queryEntities(anyString(), any(PrototypeEnum.class), isNull(), isNull(), isNull(), isNull(), anyInt(), anyInt());
        }
    }

    @Test
    void testScanEntityStopsBeforeTheNextCollectionDocument() {
        InternalReadOnlyTransaction transaction = mock(InternalReadOnlyTransaction.class, RETURNS_DEEP_STUBS);
        try (MockedStatic<TransactionalExecutorImpl> txMock = mockStatic(TransactionalExecutorImpl.class);
             MockedConstruction<EntityRenderer> ignored = mockConstruction(EntityRenderer.class)) {
            txMock.when(TransactionalExecutorImpl::currentTransaction).thenReturn(transaction);

            var collection = mock(UniqueObject.class, withSettings()
                    .extraInterfaces(IBaselineCollection.class)
                    .defaultAnswer(RETURNS_DEEP_STUBS));
            when(collection.getPrototype().getName()).thenReturn(IBaselineCollection.PROTO);
            IBaselineCollectionElement element = mock(IBaselineCollectionElement.class);
            when(((IBaselineCollection) collection).getElements()).thenReturn(List.of(element));
            doReturn(List.of(new TestRepairer(null))).when(polarionService).getRepairersForEntity(any());

            ScanEntity scanEntity = ScanEntity.from(collection);
            ScanControl control = mock(ScanControl.class);
            when(control.stopReason()).thenReturn("Stopped by test");
            ScanContext context = new ScanContext(polarionService, List.of("TestRepairer"), new UserConfigs(), new Report(), new Cache())
                    .control(control);

            polarionService.scanEntity(scanEntity, context);

            assertTrue(scanEntity.getSubitems().isEmpty());
            assertEquals(Set.of("Stopped by test"), scanEntity.getWarnings());
            verify(element, never()).getObjectWithRevision();
        }
    }

    @Test
    void testScanHideValidFiltersCleanItems() {
        InternalReadOnlyTransaction transaction = mock(InternalReadOnlyTransaction.class, RETURNS_DEEP_STUBS);
        try (MockedStatic<TransactionalExecutorImpl> txMock = mockStatic(TransactionalExecutorImpl.class);
             MockedConstruction<EntityRenderer> ignored2 = mockConstruction(EntityRenderer.class, (mock, ctx) ->
                     when(mock.renderEntity(any())).thenReturn(new LinkedHashMap<>()))) {
            txMock.when(TransactionalExecutorImpl::currentTransaction).thenReturn(transaction);

            // Create two entities - both clean (no issues)
            ModelObject modelObject1 = createMockModelObject("WI-1");
            ModelObject modelObject2 = createMockModelObject("WI-2");

            ScanParams params = new ScanParams();
            params.setProjectId("proj");
            params.setEntityType(EntityType.WORKITEM);
            params.setLimit(10);
            params.setHideValid(true);
            params.setRepairers(List.of("TestRepairer"));

            doReturn(List.of(modelObject1, modelObject2)).doReturn(List.of())
                    .when(polarionService).queryEntities(anyString(), any(PrototypeEnum.class), isNull(), isNull(), isNull(), isNull(), anyInt(), anyInt());
            doReturn(List.of(new TestRepairer(null))).when(polarionService).getRepairersForEntity(any());

            ScanResult result = polarionService.scan(params, ScanControl.NONE);

            // Both items are clean, hideValid=true, so they should be filtered out
            assertTrue(result.getItems().isEmpty());
        }
    }

    @Test
    void testScanErrorDuringItemScanAddsWarning() {
        InternalReadOnlyTransaction transaction = mock(InternalReadOnlyTransaction.class, RETURNS_DEEP_STUBS);
        try (MockedStatic<TransactionalExecutorImpl> txMock = mockStatic(TransactionalExecutorImpl.class);
             MockedConstruction<EntityRenderer> ignored2 = mockConstruction(EntityRenderer.class, (mock, ctx) ->
                     when(mock.renderEntity(any())).thenReturn(new LinkedHashMap<>()))) {
            txMock.when(TransactionalExecutorImpl::currentTransaction).thenReturn(transaction);

            ModelObject modelObject = createMockModelObject("WI-1");

            ScanParams params = new ScanParams();
            params.setProjectId("proj");
            params.setEntityType(EntityType.WORKITEM);
            params.setLimit(10);
            params.setRepairers(List.of("TestRepairer"));

            doReturn(List.of(modelObject))
                    .when(polarionService).queryEntities(anyString(), any(PrototypeEnum.class), isNull(), isNull(), isNull(), isNull(), anyInt(), anyInt());

            // Make scanEntity throw
            doThrow(new RuntimeException("scan failed")).when(polarionService).scanEntity(any(ScanEntity.class), any(ScanContext.class));

            ScanResult result = polarionService.scan(params, ScanControl.NONE);

            assertEquals(1, result.getItems().size());
            assertTrue(result.getItems().getFirst().getWarnings().stream().anyMatch(w -> w.contains("scan failed")));
        }
    }

    @Test
    void testScanHideValidWithLimitStopsProcessing() {
        InternalReadOnlyTransaction transaction = mock(InternalReadOnlyTransaction.class, RETURNS_DEEP_STUBS);
        try (MockedStatic<TransactionalExecutorImpl> txMock = mockStatic(TransactionalExecutorImpl.class);
             MockedConstruction<EntityRenderer> ignored2 = mockConstruction(EntityRenderer.class, (mock, ctx) ->
                     when(mock.renderEntity(any())).thenReturn(new LinkedHashMap<>()))) {
            txMock.when(TransactionalExecutorImpl::currentTransaction).thenReturn(transaction);

            // Create items that will have errors (so they won't be hidden)
            ModelObject modelObject1 = createMockModelObject("WI-1");
            ModelObject modelObject2 = createMockModelObject("WI-2");

            ScanParams params = new ScanParams();
            params.setProjectId("proj");
            params.setEntityType(EntityType.WORKITEM);
            params.setLimit(1); // Only allow 1 item
            params.setHideValid(true);
            params.setRepairers(List.of("TestRepairer"));

            doReturn(List.of(modelObject1, modelObject2))
                    .when(polarionService).queryEntities(anyString(), any(PrototypeEnum.class), isNull(), isNull(), isNull(), isNull(), anyInt(), anyInt());

            // Make scanEntity throw so items are not considered "valid" (error != null means they're shown)
            doThrow(new RuntimeException("scan error")).when(polarionService).scanEntity(any(ScanEntity.class), any(ScanContext.class));

            ScanResult result = polarionService.scan(params, ScanControl.NONE);

            // With limit=1 and hideValid=true, should stop after collecting 1 item with error
            assertEquals(1, result.getItems().size());
            assertTrue(result.getReport().contains("Top items limit reached"));
        }
    }

    @Test
    void testScanHideValidKeepsCollectionWithSubitemIssues() {
        InternalReadOnlyTransaction transaction = mock(InternalReadOnlyTransaction.class, RETURNS_DEEP_STUBS);
        try (MockedStatic<TransactionalExecutorImpl> txMock = mockStatic(TransactionalExecutorImpl.class);
             MockedConstruction<EntityRenderer> ignored2 = mockConstruction(EntityRenderer.class, (mock, ctx) ->
                     when(mock.renderEntity(any())).thenReturn(new LinkedHashMap<>()))) {
            txMock.when(TransactionalExecutorImpl::currentTransaction).thenReturn(transaction);

            ModelObject modelObject = createMockCollectionModelObject();

            ScanParams params = new ScanParams();
            params.setProjectId("proj");
            params.setEntityType(EntityType.COLLECTION);
            params.setLimit(10);
            params.setHideValid(true);
            params.setRepairers(List.of("TestRepairer"));

            doReturn(List.of(modelObject)).doReturn(List.of())
                    .when(polarionService).queryEntities(anyString(), any(PrototypeEnum.class), isNull(), isNull(), isNull(), isNull(), anyInt(), anyInt());

            // Simulate the collection scan populating a subitem with issues
            doAnswer(inv -> {
                ScanEntity entity = inv.getArgument(0);
                ScanEntity sub = createScanEntity("DOC-1");
                sub.addIssues(List.of(createIssueForRepairer("RepairerA")));
                entity.addSubitem(sub);
                return null;
            }).when(polarionService).scanEntity(any(ScanEntity.class), any(ScanContext.class));

            ScanResult result = polarionService.scan(params, ScanControl.NONE);

            assertEquals(1, result.getItems().size(), "Collection with subitem issues must remain visible");
            assertEquals(1, result.getItems().getFirst().getSubitems().size());
            assertEquals(1, result.getItems().getFirst().getSubitems().getFirst().getIssues().size());
        }
    }

    @Test
    void testScanHideValidHidesCollectionWithoutSubitemIssues() {
        InternalReadOnlyTransaction transaction = mock(InternalReadOnlyTransaction.class, RETURNS_DEEP_STUBS);
        try (MockedStatic<TransactionalExecutorImpl> txMock = mockStatic(TransactionalExecutorImpl.class);
             MockedConstruction<EntityRenderer> ignored2 = mockConstruction(EntityRenderer.class, (mock, ctx) ->
                     when(mock.renderEntity(any())).thenReturn(new LinkedHashMap<>()))) {
            txMock.when(TransactionalExecutorImpl::currentTransaction).thenReturn(transaction);

            ModelObject modelObject = createMockCollectionModelObject();

            ScanParams params = new ScanParams();
            params.setProjectId("proj");
            params.setEntityType(EntityType.COLLECTION);
            params.setLimit(10);
            params.setHideValid(true);
            params.setRepairers(List.of("TestRepairer"));

            doReturn(List.of(modelObject)).doReturn(List.of())
                    .when(polarionService).queryEntities(anyString(), any(PrototypeEnum.class), isNull(), isNull(), isNull(), isNull(), anyInt(), anyInt());

            // Collection populated with subitems that have no issues
            doAnswer(inv -> {
                ScanEntity entity = inv.getArgument(0);
                entity.addSubitem(createScanEntity("DOC-1"));
                entity.addSubitem(createScanEntity("DOC-2"));
                return null;
            }).when(polarionService).scanEntity(any(ScanEntity.class), any(ScanContext.class));

            ScanResult result = polarionService.scan(params, ScanControl.NONE);

            assertTrue(result.getItems().isEmpty(), "Collection with no subitem issues must be hidden when hideValid=true");
        }
    }

    @Test
    void testScanHideValidKeepsCollectionWithMixedSubitems() {
        InternalReadOnlyTransaction transaction = mock(InternalReadOnlyTransaction.class, RETURNS_DEEP_STUBS);
        try (MockedStatic<TransactionalExecutorImpl> txMock = mockStatic(TransactionalExecutorImpl.class);
             MockedConstruction<EntityRenderer> ignored2 = mockConstruction(EntityRenderer.class, (mock, ctx) ->
                     when(mock.renderEntity(any())).thenReturn(new LinkedHashMap<>()))) {
            txMock.when(TransactionalExecutorImpl::currentTransaction).thenReturn(transaction);

            ModelObject modelObject = createMockCollectionModelObject();

            ScanParams params = new ScanParams();
            params.setProjectId("proj");
            params.setEntityType(EntityType.COLLECTION);
            params.setLimit(10);
            params.setHideValid(true);
            params.setRepairers(List.of("TestRepairer"));

            doReturn(List.of(modelObject)).doReturn(List.of())
                    .when(polarionService).queryEntities(anyString(), any(PrototypeEnum.class), isNull(), isNull(), isNull(), isNull(), anyInt(), anyInt());

            // Mix: one subitem with issues, one without
            doAnswer(inv -> {
                ScanEntity entity = inv.getArgument(0);
                ScanEntity sub1 = createScanEntity("DOC-1");
                sub1.addIssues(List.of(createIssueForRepairer("RepairerA")));
                ScanEntity sub2 = createScanEntity("DOC-2");
                entity.addSubitem(sub1);
                entity.addSubitem(sub2);
                return null;
            }).when(polarionService).scanEntity(any(ScanEntity.class), any(ScanContext.class));

            ScanResult result = polarionService.scan(params, ScanControl.NONE);

            assertEquals(1, result.getItems().size(), "Collection with at least one issue-bearing subitem must remain visible");
            assertEquals(2, result.getItems().getFirst().getSubitems().size());
        }
    }

    @Test
    void testScanHideValidKeepsItemWithOwnIssues() {
        InternalReadOnlyTransaction transaction = mock(InternalReadOnlyTransaction.class, RETURNS_DEEP_STUBS);
        try (MockedStatic<TransactionalExecutorImpl> txMock = mockStatic(TransactionalExecutorImpl.class);
             MockedConstruction<EntityRenderer> ignored2 = mockConstruction(EntityRenderer.class, (mock, ctx) ->
                     when(mock.renderEntity(any())).thenReturn(new LinkedHashMap<>()))) {
            txMock.when(TransactionalExecutorImpl::currentTransaction).thenReturn(transaction);

            ModelObject modelObject = createMockModelObject("WI-1");

            ScanParams params = new ScanParams();
            params.setProjectId("proj");
            params.setEntityType(EntityType.WORKITEM);
            params.setLimit(10);
            params.setHideValid(true);
            params.setRepairers(List.of("TestRepairer"));

            doReturn(List.of(modelObject)).doReturn(List.of())
                    .when(polarionService).queryEntities(anyString(), any(PrototypeEnum.class), isNull(), isNull(), isNull(), isNull(), anyInt(), anyInt());

            // Item carries its own issues (no subitems). The first conjunct (getIssues().isEmpty()) is false
            // and short-circuits the allMatch on subitems.
            doAnswer(inv -> {
                ScanEntity entity = inv.getArgument(0);
                entity.addIssues(List.of(createIssueForRepairer("RepairerA")));
                return null;
            }).when(polarionService).scanEntity(any(ScanEntity.class), any(ScanContext.class));

            ScanControl control = mock(ScanControl.class);
            ScanResult result = polarionService.scan(params, control);

            assertEquals(1, result.getItems().size(), "Item with its own issues must remain visible when hideValid=true");
            assertEquals(1, result.getItems().getFirst().getIssues().size());
            verify(control).reportProgress("1 item scanned, 1 with issues");
        }
    }

    @Test
    void testScanHideValidDisabledKeepsCollectionWithoutSubitemIssues() {
        InternalReadOnlyTransaction transaction = mock(InternalReadOnlyTransaction.class, RETURNS_DEEP_STUBS);
        try (MockedStatic<TransactionalExecutorImpl> txMock = mockStatic(TransactionalExecutorImpl.class);
             MockedConstruction<EntityRenderer> ignored2 = mockConstruction(EntityRenderer.class, (mock, ctx) ->
                     when(mock.renderEntity(any())).thenReturn(new LinkedHashMap<>()))) {
            txMock.when(TransactionalExecutorImpl::currentTransaction).thenReturn(transaction);

            ModelObject modelObject = createMockCollectionModelObject();

            ScanParams params = new ScanParams();
            params.setProjectId("proj");
            params.setEntityType(EntityType.COLLECTION);
            params.setLimit(10);
            params.setHideValid(false);
            params.setRepairers(List.of("TestRepairer"));

            doReturn(List.of(modelObject)).doReturn(List.of())
                    .when(polarionService).queryEntities(anyString(), any(PrototypeEnum.class), isNull(), isNull(), isNull(), isNull(), anyInt(), anyInt());

            doAnswer(inv -> {
                ScanEntity entity = inv.getArgument(0);
                entity.addSubitem(createScanEntity("DOC-1"));
                return null;
            }).when(polarionService).scanEntity(any(ScanEntity.class), any(ScanContext.class));

            ScanResult result = polarionService.scan(params, ScanControl.NONE);

            assertEquals(1, result.getItems().size(), "hideValid=false must short-circuit the hide check");
        }
    }

    private ModelObject createMockCollectionModelObject() {
        ModelObject modelObject = mock(ModelObject.class);
        var entity = mock(UniqueObject.class, withSettings()
                .extraInterfaces(IBaselineCollection.class)
                .defaultAnswer(RETURNS_DEEP_STUBS));
        when(entity.getPrototype().getName()).thenReturn(IBaselineCollection.PROTO);
        when(entity.getProjectId()).thenReturn("proj");
        when(entity.getId()).thenReturn("COL-1");
        when(modelObject.getOldApi()).thenReturn(entity);
        return modelObject;
    }

    // ---- appendRepairerBreakdown tests ----

    @Test
    void testAppendRepairerBreakdownEmptyResultAppendsNothing() {
        ScanResult result = new ScanResult();
        Report report = new Report();

        polarionService.appendRepairerBreakdown(report, result);

        assertFalse(report.toString().contains("Issues by repairer"));
    }

    @Test
    void testAppendRepairerBreakdownItemsWithoutIssuesAppendNothing() {
        ScanResult result = new ScanResult();
        result.addItem(createScanEntity("WI-1"));
        result.addItem(createScanEntity("WI-2"));
        Report report = new Report();

        polarionService.appendRepairerBreakdown(report, result);

        assertFalse(report.toString().contains("Issues by repairer"));
    }

    @Test
    void testAppendRepairerBreakdownSingleRepairerCountsAllIssues() {
        ScanResult result = new ScanResult();
        ScanEntity entity = createScanEntity("WI-1");
        entity.addIssues(List.of(createIssueForRepairer("RepairerA")));
        entity.addIssues(List.of(createIssueForRepairer("RepairerA")));
        entity.addIssues(List.of(createIssueForRepairer("RepairerA")));
        result.addItem(entity);
        Report report = new Report();

        polarionService.appendRepairerBreakdown(report, result);

        String text = report.toString();
        assertTrue(text.contains("Issues by repairer:"));
        assertTrue(text.contains("RepairerA: 3"));
    }

    @Test
    void testAppendRepairerBreakdownSortsRepairersByCountDescending() {
        ScanResult result = new ScanResult();
        ScanEntity entity = createScanEntity("WI-1");
        entity.addIssues(List.of(createIssueForRepairer("RepairerLow")));
        entity.addIssues(List.of(createIssueForRepairer("RepairerHigh")));
        entity.addIssues(List.of(createIssueForRepairer("RepairerHigh")));
        entity.addIssues(List.of(createIssueForRepairer("RepairerHigh")));
        entity.addIssues(List.of(createIssueForRepairer("RepairerMid")));
        entity.addIssues(List.of(createIssueForRepairer("RepairerMid")));
        result.addItem(entity);
        Report report = new Report();

        polarionService.appendRepairerBreakdown(report, result);

        String text = report.toString();
        int highIdx = text.indexOf("RepairerHigh: 3");
        int midIdx = text.indexOf("RepairerMid: 2");
        int lowIdx = text.indexOf("RepairerLow: 1");
        assertTrue(highIdx >= 0 && midIdx >= 0 && lowIdx >= 0, "All three repairers must appear in the report");
        assertTrue(highIdx < midIdx, "Higher count must appear before mid count");
        assertTrue(midIdx < lowIdx, "Mid count must appear before lower count");
    }

    @Test
    void testAppendRepairerBreakdownUsesDisplayNameWhenRepairerIsKnown() {
        ScanResult result = new ScanResult();
        ScanEntity entity = createScanEntity("WI-1");
        entity.addIssues(List.of(createIssueWithRealRepairer(new BrokenLinkedWorkItemsRepairer())));
        result.addItem(entity);
        Report report = new Report();

        polarionService.appendRepairerBreakdown(report, result);

        String text = report.toString();
        assertTrue(text.contains(BrokenLinkedWorkItemsRepairer.NAME + ": 1"));
        assertFalse(text.contains("BrokenLinkedWorkItemsRepairer:"));
    }

    @Test
    void testAppendRepairerBreakdownFallsBackToIdWhenRepairerIsUnknown() {
        ScanResult result = new ScanResult();
        ScanEntity entity = createScanEntity("WI-1");
        entity.addIssues(List.of(createIssueForRepairer("NotInRepairersMap")));
        result.addItem(entity);
        Report report = new Report();

        polarionService.appendRepairerBreakdown(report, result);

        assertTrue(report.toString().contains("NotInRepairersMap: 1"));
    }

    @Test
    void testAppendRepairerBreakdownAggregatesIssuesFromSubitems() {
        ScanResult result = new ScanResult();
        ScanEntity collection = createScanEntity("COL-1");
        ScanEntity sub1 = createScanEntity("WI-1");
        sub1.addIssues(List.of(createIssueForRepairer("RepairerA")));
        sub1.addIssues(List.of(createIssueForRepairer("RepairerB")));
        ScanEntity sub2 = createScanEntity("WI-2");
        sub2.addIssues(List.of(createIssueForRepairer("RepairerA")));
        collection.addSubitem(sub1);
        collection.addSubitem(sub2);
        result.addItem(collection);
        Report report = new Report();

        polarionService.appendRepairerBreakdown(report, result);

        String text = report.toString();
        assertTrue(text.contains("RepairerA: 2"));
        assertTrue(text.contains("RepairerB: 1"));
    }

    @Test
    void testAppendRepairerBreakdownMergesItemAndSubitemIssuesUnderSameRepairer() {
        ScanResult result = new ScanResult();
        ScanEntity item = createScanEntity("DOC-1");
        item.addIssues(List.of(createIssueForRepairer("RepairerA")));
        ScanEntity sub = createScanEntity("WI-1");
        sub.addIssues(List.of(createIssueForRepairer("RepairerA")));
        item.addSubitem(sub);
        result.addItem(item);
        Report report = new Report();

        polarionService.appendRepairerBreakdown(report, result);

        assertTrue(report.toString().contains("RepairerA: 2"));
    }

    private ScanEntity createScanEntity(String entityId) {
        var wi = mock(UniqueObject.class, withSettings()
                .extraInterfaces(IWorkItem.class, IWorkflowObject.class)
                .defaultAnswer(RETURNS_DEEP_STUBS));
        when(wi.getPrototype().getName()).thenReturn(IWorkItem.PROTO);
        when(wi.getProjectId()).thenReturn("proj");
        when(wi.getId()).thenReturn(entityId);
        return ScanEntity.from(wi);
    }

    private Issue createIssueForRepairer(String repairerId) {
        BaseRepairer repairer = mock(BaseRepairer.class);
        when(repairer.getRepairerId()).thenReturn(repairerId);
        return createIssueWithRealRepairer(repairer);
    }

    private <T extends BaseRepairer> Issue createIssueWithRealRepairer(T repairer) {
        IWorkItem wi = mock(IWorkItem.class);
        when(wi.getProjectId()).thenReturn("proj");
        when(wi.getId()).thenReturn("WI-1");
        return new Issue(IssueMetaInfo.create(wi), repairer, "test issue");
    }

    // ---- queryEntities tests ----

    @Test
    void testQueryEntitiesNoTransactionThrows() {
        try (MockedStatic<TransactionalExecutorImpl> txMock = mockStatic(TransactionalExecutorImpl.class)) {
            txMock.when(TransactionalExecutorImpl::currentTransaction).thenReturn(null);

            assertThrows(IllegalStateException.class, () ->
                    polarionService.queryEntities("proj", PrototypeEnum.WorkItem, null, null, null, null, null, null));
        }
    }

    @Test
    @SuppressWarnings("rawtypes")
    void testQueryEntitiesAppliesBaselineRevision() {
        InternalReadOnlyTransaction transaction = mock(InternalReadOnlyTransaction.class, RETURNS_DEEP_STUBS);
        InternalPolarionUtils utils = mock(InternalPolarionUtils.class);
        when(transaction.utils()).thenReturn(utils);
        when(utils.addScopeToLuceneQuery(any(), anyString())).thenReturn("scoped-query");

        ModelObjectsSearch search = transaction.byEnum(PrototypeEnum.WorkItem).search();
        when(search.query(anyString())).thenReturn(search);
        when(search.baseline(any())).thenReturn(search);
        when(search.sort(anyString())).thenReturn(search);
        when(search.limit(anyInt())).thenReturn(search);
        when(search.offset(anyInt())).thenReturn(search);
        when(search.toArrayList()).thenReturn(new ArrayList<>());

        try (MockedStatic<TransactionalExecutorImpl> txMock = mockStatic(TransactionalExecutorImpl.class);
             MockedConstruction<ScopeFactoryImpl> ignored = mockConstruction(ScopeFactoryImpl.class)) {
            txMock.when(TransactionalExecutorImpl::currentTransaction).thenReturn(transaction);

            List<? extends ModelObject> result = polarionService.queryEntities(
                    "proj", PrototypeEnum.WorkItem, "requirement", "id:PRJ-1", "rev-42", "~updated", 5, 50);

            assertTrue(result.isEmpty());
            // The assembled query is this method's own contract: the subtype escaped as a value, the
            // caller's query left free-form, and both parts bracketed by LuceneUtils.and.
            verify(utils).addScopeToLuceneQuery(any(), eq("(type:requirement) AND (id:PRJ-1)"));
            verify(search).baseline("rev-42");
            verify(search).sort("~updated");
            verify(search).limit(50);
            verify(search).offset(5);
        }
    }

    @Test
    @SuppressWarnings("rawtypes")
    void testQueryEntitiesEscapesTheSubtypeAndLeavesALoneQueryUnbracketed() {
        InternalReadOnlyTransaction transaction = mock(InternalReadOnlyTransaction.class, RETURNS_DEEP_STUBS);
        InternalPolarionUtils utils = mock(InternalPolarionUtils.class);
        when(transaction.utils()).thenReturn(utils);
        when(utils.addScopeToLuceneQuery(any(), anyString())).thenReturn("scoped-query");

        ModelObjectsSearch search = transaction.byEnum(PrototypeEnum.WorkItem).search();
        when(search.query(anyString())).thenReturn(search);
        when(search.sort(anyString())).thenReturn(search);
        when(search.limit(anyInt())).thenReturn(search);
        when(search.offset(anyInt())).thenReturn(search);
        when(search.toArrayList()).thenReturn(new ArrayList<>());

        try (MockedStatic<TransactionalExecutorImpl> txMock = mockStatic(TransactionalExecutorImpl.class);
             MockedConstruction<ScopeFactoryImpl> ignored = mockConstruction(ScopeFactoryImpl.class)) {
            txMock.when(TransactionalExecutorImpl::currentTransaction).thenReturn(transaction);

            // The subtype is a value, so a colon in it is escaped rather than starting a second field.
            polarionService.queryEntities("proj", PrototypeEnum.WorkItem, "odd:type", null, null, null, null, null);
            verify(utils).addScopeToLuceneQuery(any(), eq("type:odd\\:type"));

            // With no subtype the query is the only part, so it reaches Polarion unbracketed and
            // addScopeToLuceneQuery is what groups it.
            polarionService.queryEntities("proj", PrototypeEnum.WorkItem, null, "id:1 OR id:2", null, null, null, null);
            verify(utils).addScopeToLuceneQuery(any(), eq("id:1 OR id:2"));
        }
    }

    @Test
    @SuppressWarnings("rawtypes")
    void testQueryEntitiesDefaultsAndNullRevisionPassedThrough() {
        InternalReadOnlyTransaction transaction = mock(InternalReadOnlyTransaction.class, RETURNS_DEEP_STUBS);
        InternalPolarionUtils utils = mock(InternalPolarionUtils.class);
        when(transaction.utils()).thenReturn(utils);
        when(utils.addScopeToLuceneQuery(any(), anyString())).thenReturn("scoped-query");

        ModelObjectsSearch search = transaction.byEnum(PrototypeEnum.WorkItem).search();
        when(search.query(anyString())).thenReturn(search);
        when(search.baseline(any())).thenReturn(search);
        when(search.sort(anyString())).thenReturn(search);
        when(search.limit(anyInt())).thenReturn(search);
        when(search.offset(anyInt())).thenReturn(search);
        when(search.toArrayList()).thenReturn(new ArrayList<>());

        try (MockedStatic<TransactionalExecutorImpl> txMock = mockStatic(TransactionalExecutorImpl.class);
             MockedConstruction<ScopeFactoryImpl> ignored = mockConstruction(ScopeFactoryImpl.class)) {
            txMock.when(TransactionalExecutorImpl::currentTransaction).thenReturn(transaction);

            polarionService.queryEntities("proj", PrototypeEnum.WorkItem, null, null, null, null, null, null);

            verify(search).baseline(null);
            verify(search).sort("created");
            verify(search).limit(100);
            verify(search).offset(0);
        }
    }

    @Test
    @SuppressWarnings("rawtypes")
    void testQueryEntitiesNormalizesSortWithExtraSpaces() {
        // Leading, trailing and repeated inner spaces would make Polarion's createSort throw
        // StringIndexOutOfBoundsException; they must be collapsed before reaching search.sort().
        InternalReadOnlyTransaction transaction = mock(InternalReadOnlyTransaction.class, RETURNS_DEEP_STUBS);
        ModelObjectsSearch search = mockSearchForQueryEntities(transaction);

        try (MockedStatic<TransactionalExecutorImpl> txMock = mockStatic(TransactionalExecutorImpl.class);
             MockedConstruction<ScopeFactoryImpl> ignored = mockConstruction(ScopeFactoryImpl.class)) {
            txMock.when(TransactionalExecutorImpl::currentTransaction).thenReturn(transaction);

            polarionService.queryEntities("proj", PrototypeEnum.WorkItem, null, null, null, " created  ~updated ", null, null);

            verify(search).sort("created ~updated");
        }
    }

    @Test
    @SuppressWarnings("rawtypes")
    void testQueryEntitiesBlankSortFallsBackToCreated() {
        // A whitespace-only sort normalizes to "" and must fall back to the "created" default
        // instead of being passed through (which previously crashed Polarion).
        InternalReadOnlyTransaction transaction = mock(InternalReadOnlyTransaction.class, RETURNS_DEEP_STUBS);
        ModelObjectsSearch search = mockSearchForQueryEntities(transaction);

        try (MockedStatic<TransactionalExecutorImpl> txMock = mockStatic(TransactionalExecutorImpl.class);
             MockedConstruction<ScopeFactoryImpl> ignored = mockConstruction(ScopeFactoryImpl.class)) {
            txMock.when(TransactionalExecutorImpl::currentTransaction).thenReturn(transaction);

            polarionService.queryEntities("proj", PrototypeEnum.WorkItem, null, null, null, "   ", null, null);

            verify(search).sort("created");
        }
    }

    @SuppressWarnings("rawtypes")
    private ModelObjectsSearch mockSearchForQueryEntities(InternalReadOnlyTransaction transaction) {
        InternalPolarionUtils utils = mock(InternalPolarionUtils.class);
        when(transaction.utils()).thenReturn(utils);
        when(utils.addScopeToLuceneQuery(any(), anyString())).thenReturn("scoped-query");

        ModelObjectsSearch search = transaction.byEnum(PrototypeEnum.WorkItem).search();
        when(search.query(anyString())).thenReturn(search);
        when(search.baseline(any())).thenReturn(search);
        when(search.sort(anyString())).thenReturn(search);
        when(search.limit(anyInt())).thenReturn(search);
        when(search.offset(anyInt())).thenReturn(search);
        when(search.toArrayList()).thenReturn(new ArrayList<>());
        return search;
    }

    // ---- normalizeSort tests ----

    @ParameterizedTest
    @MethodSource("normalizeSortCases")
    void testNormalizeSort(String input, String expected) {
        assertEquals(expected, polarionService.normalizeSort(input));
    }

    private static Stream<Arguments> normalizeSortCases() {
        return Stream.of(
                Arguments.of(null, ""),                              // null guard
                Arguments.of("", ""),                                // empty stays empty
                Arguments.of("   ", ""),                             // spaces only -> empty after trim
                Arguments.of("\t\n ", ""),                           // mixed whitespace only -> empty after trim
                Arguments.of("created", "created"),                  // already normal, unchanged
                Arguments.of("~updated", "~updated"),                // revert prefix preserved
                Arguments.of(" created", "created"),                 // leading space (the original crash trigger)
                Arguments.of("created ", "created"),                 // trailing space (crash trigger for baseline scans)
                Arguments.of("  created  ", "created"),              // leading + trailing
                Arguments.of("created  updated", "created updated"), // double inner space (crash trigger)
                Arguments.of("~created   ~updated", "~created ~updated"), // triple inner space collapsed
                Arguments.of("a\tb", "a b"),                         // tab collapsed to single space
                Arguments.of("created\nupdated", "created updated")  // newline collapsed to single space
        );
    }

    // ---- entity selection tests ----

    @Test
    void testBuildEntitiesQueryWithoutSelectionReturnsNull() {
        assertNull(polarionService.buildEntitiesQuery(EntityType.DOCUMENT, null));
        assertNull(polarionService.buildEntitiesQuery(EntityType.DOCUMENT, List.of()));
        // Refs without an id carry no information, so a list of them is the same as no selection.
        assertNull(polarionService.buildEntitiesQuery(EntityType.DOCUMENT, List.of(new EntityRef("space", ""))));
    }

    @Test
    void testBuildEntitiesQuerySkipsRefsWithoutAnId() {
        // The REST model accepts any JSON array, so a null element or one without an id is dropped rather
        // than failing the whole scan or producing a clause that matches everything.
        String query = polarionService.buildEntitiesQuery(EntityType.COLLECTION,
                Arrays.asList(null, new EntityRef(null, "1"), new EntityRef(null, "")));

        assertEquals("id:1", query);
    }

    @Test
    void testBuildEntitiesQueryForDocumentsAddressesSpaceAndModuleName() {
        // Documents are addressed the way Polarion itself does it: space.id + moduleName.
        String query = polarionService.buildEntitiesQuery(EntityType.DOCUMENT,
                List.of(new EntityRef("_default", "spec"), new EntityRef("My Space", "other doc")));

        assertEquals("(space.id:_default AND moduleName:spec) OR (space.id:\"My Space\" AND moduleName:\"other doc\")", query);
    }

    @Test
    void testBuildEntitiesQueryForDocumentWithoutSpaceFallsBackToModuleName() {
        assertEquals("(moduleName:spec)", polarionService.buildEntitiesQuery(EntityType.DOCUMENT, List.of(new EntityRef(null, "spec"))));
    }

    @Test
    void testBuildEntitiesQueryForCollectionsAddressesId() {
        String query = polarionService.buildEntitiesQuery(EntityType.COLLECTION,
                List.of(new EntityRef(null, "1"), new EntityRef(null, "2")));

        assertEquals("id:1 OR id:2", query);
    }

    @ParameterizedTest
    @MethodSource("combineQueriesCases")
    void testCombineQueries(String userQuery, String entitiesQuery, String expected) {
        assertEquals(expected, polarionService.combineQueries(userQuery, entitiesQuery));
    }

    private static Stream<Arguments> combineQueriesCases() {
        return Stream.of(
                Arguments.of(null, null, null),                                  // no filter at all
                Arguments.of("", "", null),                                      // empty behaves like null
                Arguments.of("id:WI-1", null, "id:WI-1"),                        // query mode
                Arguments.of(null, "id:1", "id:1"),                              // selection mode
                Arguments.of("status:open", "id:1", "(status:open) AND (id:1)")  // both are parenthesized before AND
        );
    }

    @Test
    void testScanPassesSelectionAsQuery() {
        ScanParams params = new ScanParams();
        params.setProjectId("proj");
        params.setEntityType(EntityType.DOCUMENT);
        params.setLimit(10);
        params.setRepairers(List.of("TestRepairer"));
        params.setEntities(List.of(new EntityRef("_default", "spec")));

        doReturn(List.of()).when(polarionService).queryEntities(anyString(), any(PrototypeEnum.class), isNull(), anyString(), isNull(), isNull(), anyInt(), anyInt());

        polarionService.scan(params, ScanControl.NONE);

        verify(polarionService).queryEntities("proj", PrototypeEnum.Document, null,
                "(space.id:_default AND moduleName:spec)", null, null, 0, 10);
    }

    @Test
    void testScanRaisesBatchSizeToSelectionSize() {
        // The user picked more entities than the "show top rows" limit: the selection wins, otherwise
        // the query would silently drop what was explicitly selected.
        ScanParams params = new ScanParams();
        params.setProjectId("proj");
        params.setEntityType(EntityType.COLLECTION);
        params.setLimit(2);
        params.setRepairers(List.of("TestRepairer"));
        params.setEntities(List.of(new EntityRef(null, "1"), new EntityRef(null, "2"), new EntityRef(null, "3")));

        doReturn(List.of()).when(polarionService).queryEntities(anyString(), any(PrototypeEnum.class), isNull(), anyString(), isNull(), isNull(), anyInt(), anyInt());

        polarionService.scan(params, ScanControl.NONE);

        verify(polarionService).queryEntities("proj", PrototypeEnum.BaselineCollection, null,
                "id:1 OR id:2 OR id:3", null, null, 0, 3);
    }

    @Test
    void testScanRejectsASelectionWithoutAnyUsableReference() {
        // The refs are dropped when the query is built, so accepting this would silently turn a selection
        // into "scan the whole project" - and still inflate the batch to the size of the useless list.
        ScanParams params = new ScanParams();
        params.setProjectId("proj");
        params.setEntityType(EntityType.DOCUMENT);
        params.setLimit(10);
        params.setRepairers(List.of("TestRepairer"));
        params.setEntities(Arrays.asList(null, new EntityRef("_default", ""), new EntityRef(null, null)));

        assertThrows(IllegalArgumentException.class, () -> polarionService.scan(params, ScanControl.NONE));

        verify(polarionService, never()).queryEntities(anyString(), any(PrototypeEnum.class), any(), any(), any(), any(), anyInt(), anyInt());
    }

    @Test
    void testScanRejectsASelectionBeyondTheSupportedMaximum() {
        // Every reference becomes a clause of the query and raises the batch size, so an oversized list is
        // refused before any of that is built. IllegalArgumentException maps to 400 (generic's mapper).
        ScanParams params = new ScanParams();
        params.setProjectId("proj");
        params.setEntityType(EntityType.DOCUMENT);
        params.setLimit(10);
        params.setRepairers(List.of("TestRepairer"));
        params.setEntities(IntStream.rangeClosed(0, ScanParams.MAX_ENTITIES)
                .mapToObj(i -> new EntityRef("_default", "doc-" + i)).toList());

        IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class, () -> polarionService.scan(params, ScanControl.NONE));

        assertTrue(thrown.getMessage().contains(String.valueOf(ScanParams.MAX_ENTITIES)));
        verify(polarionService, never()).queryEntities(anyString(), any(PrototypeEnum.class), any(), any(), any(), any(), anyInt(), anyInt());
    }

    @Test
    void testScanAcceptsASelectionAtTheSupportedMaximum() {
        ScanParams params = new ScanParams();
        params.setProjectId("proj");
        params.setEntityType(EntityType.COLLECTION);
        params.setLimit(10);
        params.setRepairers(List.of("TestRepairer"));
        params.setEntities(IntStream.range(0, ScanParams.MAX_ENTITIES).mapToObj(i -> new EntityRef(null, String.valueOf(i))).toList());

        doReturn(List.of()).when(polarionService).queryEntities(anyString(), any(PrototypeEnum.class), isNull(), anyString(), isNull(), isNull(), anyInt(), anyInt());

        assertNotNull(polarionService.scan(params, ScanControl.NONE));
    }

    @Test
    void testGetEntitiesReturnsDocumentsSortedBySpaceAndName() {
        ModelObject first = mockDocumentModelObject("Zebra Space", "doc-z", "Zebra doc", "specification");
        ModelObject second = mockDocumentModelObject("Alpha Space", "doc-b", "b doc", null);
        ModelObject third = mockDocumentModelObject("Alpha Space", "doc-a", "A doc", "generic");

        doReturn(List.of(first, second, third)).when(polarionService)
                .queryEntities("proj", PrototypeEnum.Document, "specification", null, null, null, 0, XmlRepairPolarionService.ENTITY_LIST_LIMIT);

        List<EntityInfo> result = polarionService.getEntities("proj", EntityType.DOCUMENT, "specification");

        assertEquals(List.of(
                new EntityInfo("Alpha Space", "doc-a", "A doc", "generic"),
                new EntityInfo("Alpha Space", "doc-b", "b doc", null),
                new EntityInfo("Zebra Space", "doc-z", "Zebra doc", "specification")
        ), result);
    }

    @Test
    void testGetEntitiesWarnsWhenTheListHitsItsLimit() {
        // The cap truncates rather than fails, so the warning is the only trace that a project holds more
        // entities than the picker can offer. nCopies keeps this cheap: one mock, ENTITY_LIST_LIMIT slots.
        ModelObject document = mockDocumentModelObject("_default", "spec", "Specification", null);
        doReturn(Collections.nCopies(XmlRepairPolarionService.ENTITY_LIST_LIMIT, document)).when(polarionService)
                .queryEntities(anyString(), any(PrototypeEnum.class), isNull(), isNull(), isNull(), isNull(), anyInt(), anyInt());

        assertEquals(XmlRepairPolarionService.ENTITY_LIST_LIMIT, polarionService.getEntities("proj", EntityType.DOCUMENT, null).size());
    }

    @Test
    void testGetEntitiesFallsBackToModuleNameWhenTitleIsMissing() {
        ModelObject document = mockDocumentModelObject("_default", "spec", null, null);

        doReturn(List.of(document)).when(polarionService)
                .queryEntities(anyString(), any(PrototypeEnum.class), isNull(), isNull(), isNull(), isNull(), anyInt(), anyInt());

        assertEquals(new EntityInfo("_default", "spec", "spec", null),
                polarionService.getEntities("proj", EntityType.DOCUMENT, null).getFirst());
    }

    @Test
    void testGetEntitiesReturnsCollections() {
        ModelObject collection = mockCollectionModelObject("42", "Release 1.0");
        ModelObject unnamed = mockCollectionModelObject("43", null);

        doReturn(List.of(collection, unnamed)).when(polarionService)
                .queryEntities(anyString(), any(PrototypeEnum.class), isNull(), isNull(), isNull(), isNull(), anyInt(), anyInt());

        assertEquals(List.of(
                new EntityInfo(null, "43", "43", null),
                new EntityInfo(null, "42", "Release 1.0", null)
        ), polarionService.getEntities("proj", EntityType.COLLECTION, null));
    }

    @Test
    void testGetEntitiesSkipsUnresolvableDocuments() {
        ModelObject resolvable = mockDocumentModelObject("_default", "spec", "Specification", null);
        ModelObject unresolvable = mock(ModelObject.class);
        IModule unresolvableModule = mock(IModule.class);
        when(unresolvableModule.isUnresolvable()).thenReturn(true);
        when(unresolvableModule.getModuleFolder()).thenReturn("Moved Space");
        when(unresolvableModule.getModuleName()).thenReturn("gone");
        when(unresolvable.getOldApi()).thenReturn(unresolvableModule);

        doReturn(List.of(unresolvable, resolvable)).when(polarionService)
                .queryEntities(anyString(), any(PrototypeEnum.class), isNull(), isNull(), isNull(), isNull(), anyInt(), anyInt());

        assertEquals(List.of(new EntityInfo("_default", "spec", "Specification", null)),
                polarionService.getEntities("proj", EntityType.DOCUMENT, null));
        verify(unresolvableModule, never()).getType();
    }

    @Test
    void testGetEntitiesSkipsUnresolvableCollections() {
        ModelObject resolvable = mockCollectionModelObject("42", "Release 1.0");
        ModelObject unresolvable = mock(ModelObject.class);
        IBaselineCollection unresolvableCollection = mock(IBaselineCollection.class);
        when(unresolvableCollection.isUnresolvable()).thenReturn(true);
        when(unresolvableCollection.getId()).thenReturn("43");
        when(unresolvable.getOldApi()).thenReturn(unresolvableCollection);

        doReturn(List.of(unresolvable, resolvable)).when(polarionService)
                .queryEntities(anyString(), any(PrototypeEnum.class), isNull(), isNull(), isNull(), isNull(), anyInt(), anyInt());

        assertEquals(List.of(new EntityInfo(null, "42", "Release 1.0", null)),
                polarionService.getEntities("proj", EntityType.COLLECTION, null));
        verify(unresolvableCollection, never()).getName();
    }

    @Test
    void testGetEntitiesSkipsUnsupportedEntities() {
        // A work item can only appear here if the prototype and the entity type disagree; it maps to no
        // EntityInfo and must be dropped rather than break the whole list.
        doReturn(List.of(createMockModelObject("WI-1"))).when(polarionService)
                .queryEntities(anyString(), any(PrototypeEnum.class), isNull(), isNull(), isNull(), isNull(), anyInt(), anyInt());

        assertTrue(polarionService.getEntities("proj", EntityType.DOCUMENT, null).isEmpty());
    }

    @Test
    void testGetEntitiesRejectsWorkItems() {
        assertThrows(IllegalArgumentException.class, () -> polarionService.getEntities("proj", EntityType.WORKITEM, null));
    }

    private ModelObject mockDocumentModelObject(String space, String moduleName, String title, String type) {
        ModelObject modelObject = mock(ModelObject.class);
        IModule module = mock(IModule.class);
        when(module.getModuleFolder()).thenReturn(space);
        when(module.getModuleName()).thenReturn(moduleName);
        when(module.getTitleOrName()).thenReturn(title);
        if (type == null) {
            when(module.getType()).thenReturn(null);
        } else {
            ITypeOpt typeOpt = mock(ITypeOpt.class);
            when(typeOpt.getId()).thenReturn(type);
            when(module.getType()).thenReturn(typeOpt);
        }
        when(modelObject.getOldApi()).thenReturn(module);
        return modelObject;
    }

    private ModelObject mockCollectionModelObject(String id, String name) {
        ModelObject modelObject = mock(ModelObject.class);
        IBaselineCollection collection = mock(IBaselineCollection.class);
        when(collection.getId()).thenReturn(id);
        when(collection.getName()).thenReturn(name);
        when(modelObject.getOldApi()).thenReturn(collection);
        return modelObject;
    }

    // ---- getBaselines tests ----

    @Test
    @SuppressWarnings("unchecked")
    void testGetBaselinesReturnsListSortedByRevisionDescending() {
        IProject project = mock(IProject.class);
        doReturn(project).when(polarionService).getProject("proj");
        ITrackerProject trackerProject = mock(ITrackerProject.class);
        when(trackerService.getTrackerProject(project)).thenReturn(trackerProject);

        IInternalBaselinesManager baselinesManager = mock(IInternalBaselinesManager.class);
        when(trackerProject.getBaselinesManager()).thenReturn(baselinesManager);

        IBaseline older = mock(IBaseline.class);
        when(older.getBaseRevision()).thenReturn("100");
        when(older.getName()).thenReturn("Older");
        IBaseline newer = mock(IBaseline.class);
        when(newer.getBaseRevision()).thenReturn("200");
        when(newer.getName()).thenReturn("Newer");

        IPObjectList<IBaseline> baselineList = mock(IPObjectList.class);
        when(baselineList.stream()).thenReturn(Stream.of(older, newer));
        when(baselinesManager.getBaselines()).thenReturn(baselineList);

        List<BaselineInfo> result = polarionService.getBaselines("proj");

        assertEquals(2, result.size());
        assertEquals("200", result.get(0).revision());
        assertEquals("Newer", result.get(0).name());
        assertEquals("100", result.get(1).revision());
        assertEquals("Older", result.get(1).name());
    }

    // ---- getWorkItemTypes / getDocumentTypes tests ----

    @Test
    void testGetWorkItemTypesMapsOptionsToTypeInfoPreservingOrder() {
        ReadOnlyTransaction transaction = mock(ReadOnlyTransaction.class);
        try (MockedStatic<TransactionalExecutorImpl> txMock = mockStatic(TransactionalExecutorImpl.class)) {
            txMock.when(TransactionalExecutorImpl::currentTransaction).thenReturn(transaction);
            doReturn(mock(IProject.class)).when(polarionService).getProject("proj");

            List<EnumOption> options = List.of(
                    mockEnumOption("requirement", "Requirement", "/icons/req.gif"),
                    mockEnumOption("task", "Task", "/icons/task.gif"));
            Enumerations enumerations = mockEnumerationChain(transaction, "work-item-type", options);

            List<TypeInfo> result = polarionService.getWorkItemTypes("proj");

            assertEquals(List.of(
                    new TypeInfo("requirement", "Requirement", "/icons/req.gif"),
                    new TypeInfo("task", "Task", "/icons/task.gif")), result);
            verify(enumerations).getEnumeration("work-item-type");
        }
    }

    @Test
    void testGetWorkItemTypesKeepsNullIconUrl() {
        ReadOnlyTransaction transaction = mock(ReadOnlyTransaction.class);
        try (MockedStatic<TransactionalExecutorImpl> txMock = mockStatic(TransactionalExecutorImpl.class)) {
            txMock.when(TransactionalExecutorImpl::currentTransaction).thenReturn(transaction);

            doReturn(mock(IProject.class)).when(polarionService).getProject("proj");

            mockEnumerationChain(transaction, "work-item-type",
                    List.of(mockEnumOption("requirement", "Requirement", null)));

            List<TypeInfo> result = polarionService.getWorkItemTypes("proj");

            assertEquals(1, result.size());
            assertEquals(new TypeInfo("requirement", "Requirement", null), result.getFirst());
            assertNull(result.getFirst().iconURL());
        }
    }

    @Test
    void testGetDocumentTypesUsesDocumentEnumId() {
        ReadOnlyTransaction transaction = mock(ReadOnlyTransaction.class);
        try (MockedStatic<TransactionalExecutorImpl> txMock = mockStatic(TransactionalExecutorImpl.class)) {
            txMock.when(TransactionalExecutorImpl::currentTransaction).thenReturn(transaction);

            doReturn(mock(IProject.class)).when(polarionService).getProject("proj");

            Enumerations enumerations = mockEnumerationChain(transaction, "documents/document-type",
                    List.of(mockEnumOption("req_specification", "Requirements Specification", "/icons/doc.gif")));

            List<TypeInfo> result = polarionService.getDocumentTypes("proj");

            assertEquals(List.of(new TypeInfo("req_specification", "Requirements Specification", "/icons/doc.gif")), result);
            verify(enumerations).getEnumeration("documents/document-type");
        }
    }

    @Test
    void testGetWorkItemTypesEmptyOptionsReturnsEmptyList() {
        ReadOnlyTransaction transaction = mock(ReadOnlyTransaction.class);
        try (MockedStatic<TransactionalExecutorImpl> txMock = mockStatic(TransactionalExecutorImpl.class)) {
            txMock.when(TransactionalExecutorImpl::currentTransaction).thenReturn(transaction);

            doReturn(mock(IProject.class)).when(polarionService).getProject("proj");

            mockEnumerationChain(transaction, "work-item-type", List.of());

            assertTrue(polarionService.getWorkItemTypes("proj").isEmpty());
        }
    }

    @Test
    void testGetTypesThrowsNotFoundWhenProjectDoesNotExist() {
        ReadOnlyTransaction transaction = mock(ReadOnlyTransaction.class);
        try (MockedStatic<TransactionalExecutorImpl> txMock = mockStatic(TransactionalExecutorImpl.class)) {
            txMock.when(TransactionalExecutorImpl::currentTransaction).thenReturn(transaction);
            doThrow(new ObjectNotFoundException("Project 'proj' not found")).when(polarionService).getProject("proj");

            assertThrows(ObjectNotFoundException.class, () -> polarionService.getWorkItemTypes("proj"));
            assertThrows(ObjectNotFoundException.class, () -> polarionService.getDocumentTypes("proj"));
            assertThrows(ObjectNotFoundException.class, () -> polarionService.getLinkRoles("proj"));
            verifyNoInteractions(transaction);
        }
    }

    @Test
    void testGetTypesThrowsWhenNoTransaction() {
        try (MockedStatic<TransactionalExecutorImpl> txMock = mockStatic(TransactionalExecutorImpl.class)) {
            txMock.when(TransactionalExecutorImpl::currentTransaction).thenReturn(null);

            assertThrows(IllegalStateException.class, () -> polarionService.getWorkItemTypes("proj"));
            assertThrows(IllegalStateException.class, () -> polarionService.getDocumentTypes("proj"));
        }
    }

    private EnumOption mockEnumOption(String id, String name, String iconUrl) {
        EnumOption option = mock(EnumOption.class, RETURNS_DEEP_STUBS);
        when(option.id()).thenReturn(id);
        when(option.fields().name().get()).thenReturn(name);
        when(option.fields().iconURL().url()).thenReturn(iconUrl);
        return option;
    }

    @SuppressWarnings("unchecked")
    private Enumerations mockEnumerationChain(ReadOnlyTransaction transaction, String enumId, List<EnumOption> options) {
        Enumerations enumerations = mock(Enumerations.class);
        when(transaction.enumerations()).thenReturn(enumerations);
        ScopeWithTypeSelector<Enumeration> selector = mock(ScopeWithTypeSelector.class);
        when(enumerations.getEnumeration(enumId)).thenReturn(selector);
        Enumeration enumeration = mock(Enumeration.class);
        when(selector.forProject("proj")).thenReturn(enumeration);
        IterableWithSize<EnumOption> iterable = mock(IterableWithSize.class);
        when(iterable.toArrayList()).thenReturn(new ArrayList<>(options));
        when(enumeration.options()).thenReturn(iterable);
        return enumerations;
    }

    // ---- Helper methods ----

    private ModelObject createMockModelObject(String id) {
        ModelObject modelObject = mock(ModelObject.class);
        var entity = mock(UniqueObject.class, withSettings()
                .extraInterfaces(IWorkItem.class, IWorkflowObject.class)
                .defaultAnswer(RETURNS_DEEP_STUBS));
        when(entity.getPrototype().getName()).thenReturn(IWorkItem.PROTO);
        when(entity.getReferencePath()).thenReturn("proj/" + id);
        when(entity.getProjectId()).thenReturn("proj");
        when(entity.getId()).thenReturn(id);
        ITypeOpt typeOptMock = mock(ITypeOpt.class);
        when(((IWorkflowObject) entity).getType()).thenReturn(typeOptMock);
        when(modelObject.getOldApi()).thenReturn(entity);
        return modelObject;
    }

    private ScanContext createTestScanContext(List<String> repairers) {
        InternalReadOnlyTransaction transaction = mock(InternalReadOnlyTransaction.class);
        try (MockedStatic<TransactionalExecutorImpl> txMock = mockStatic(TransactionalExecutorImpl.class);
             MockedConstruction<EntityRenderer> ignored = mockConstruction(EntityRenderer.class)) {
            txMock.when(TransactionalExecutorImpl::currentTransaction).thenReturn(transaction);
            return new ScanContext(polarionService, repairers, new UserConfigs(), new Report(), new Cache());
        }
    }

    // ---- Helper classes ----

    private FieldMetadata mockFieldWithType(String id, FieldType fieldType) {
        FieldMetadata meta = mock(FieldMetadata.class, id);
        lenient().when(meta.getId()).thenReturn(id);
        lenient().when(meta.getType()).thenReturn(fieldType.getType());
        return meta;
    }

    private record TestRepairer(RepairResult resultToReturn) implements IRepairer {

        @Override
            public List<Issue> scan(IUniqueObject entity, ScanContext context) {
                return List.of();
            }

            @Override
            public RepairResult repair(IUniqueObject entity, RepairContext context) {
                return resultToReturn;
            }

            @Override
            public String getDisplayName() {
                return "Test Repairer";
            }

            @Override
            public String getDescription() {
                return "Test Repairer";
            }
        }
}
