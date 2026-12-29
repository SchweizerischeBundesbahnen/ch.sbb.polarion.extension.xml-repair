package ch.sbb.polarion.extension.xml_repair.service;

import ch.sbb.polarion.extension.generic.exception.ObjectNotFoundException;
import ch.sbb.polarion.extension.generic.fields.model.FieldMetadata;
import ch.sbb.polarion.extension.generic.rest.exception.UnauthorizedException;
import ch.sbb.polarion.extension.generic.service.PolarionService;
import ch.sbb.polarion.extension.generic.util.LuceneUtils;
import ch.sbb.polarion.extension.generic.settings.AuthorizationModel;
import ch.sbb.polarion.extension.generic.settings.NamedSettings;
import ch.sbb.polarion.extension.generic.settings.NamedSettingsRegistry;
import ch.sbb.polarion.extension.generic.settings.SettingId;
import ch.sbb.polarion.extension.generic.util.ScopeUtils;
import ch.sbb.polarion.extension.xml_repair.repairers.*;
import ch.sbb.polarion.extension.xml_repair.service.model.*;
import ch.sbb.polarion.extension.xml_repair.service.model.repair.RepairContext;
import ch.sbb.polarion.extension.xml_repair.service.model.repair.RepairParams;
import ch.sbb.polarion.extension.xml_repair.service.model.repair.RepairResult;
import ch.sbb.polarion.extension.xml_repair.service.model.repair.RepairerMeta;
import ch.sbb.polarion.extension.xml_repair.service.model.scan.EntityRef;
import ch.sbb.polarion.extension.xml_repair.service.model.scan.ScanContext;
import ch.sbb.polarion.extension.xml_repair.service.model.scan.ScanControl;
import ch.sbb.polarion.extension.xml_repair.service.model.scan.ScanEntity;
import ch.sbb.polarion.extension.xml_repair.service.model.scan.ScanParams;
import ch.sbb.polarion.extension.xml_repair.service.model.scan.ScanResult;
import ch.sbb.polarion.extension.xml_repair.settings.AuthorizationSettings;
import ch.sbb.polarion.extension.xml_repair.util.Cache;
import ch.sbb.polarion.extension.xml_repair.util.Report;
import com.polarion.alm.projects.IProjectService;
import com.polarion.alm.projects.model.IUniqueObject;
import com.polarion.alm.server.api.transaction.TransactionalExecutorImpl;
import com.polarion.alm.shared.api.impl.ScopeFactoryImpl;
import com.polarion.alm.shared.api.model.ModelObject;
import com.polarion.alm.shared.api.model.ModelObjectsSearch;
import com.polarion.alm.shared.api.model.PrototypeEnum;
import com.polarion.alm.shared.api.model.document.Document;
import com.polarion.alm.shared.api.model.eo.Enumeration;
import com.polarion.alm.shared.api.transaction.ReadOnlyTransaction;
import com.polarion.alm.shared.api.utils.collections.IterableWithSize;
import com.polarion.alm.shared.api.utils.internal.InternalPolarionUtils;
import com.polarion.alm.tracker.ITrackerService;
import com.polarion.alm.tracker.internal.model.UniqueObject;
import com.polarion.alm.tracker.model.IBaseline;
import com.polarion.alm.tracker.model.IModule;
import com.polarion.alm.tracker.model.ITestRun;
import com.polarion.alm.tracker.model.IWorkflowObject;
import com.polarion.alm.tracker.model.baselinecollection.IBaselineCollection;
import com.polarion.alm.tracker.model.baselinecollection.IBaselineCollectionElement;
import com.polarion.alm.tracker.model.ipi.IInternalBaselinesManager;
import com.polarion.core.util.StringUtils;
import com.polarion.core.util.logging.Logger;
import com.polarion.platform.IPlatformService;
import com.polarion.platform.persistence.model.IPObject;
import com.polarion.platform.persistence.model.IPObjectList;
import com.polarion.platform.security.AdministrationPermission;
import com.polarion.platform.security.ISecurityService;
import com.polarion.platform.service.repository.IRepositoryService;
import com.polarion.subterra.base.data.identification.IContextId;
import com.polarion.subterra.base.data.identification.IObjectId;
import com.polarion.subterra.base.data.identification.LocalId;
import com.polarion.subterra.base.data.identification.ObjectId;
import com.polarion.subterra.base.SubterraURI;
import com.polarion.subterra.base.data.model.IType;
import com.polarion.subterra.base.location.Location;
import org.apache.commons.lang3.time.StopWatch;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;

import java.util.*;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@SuppressWarnings("java:S1200") // This service class necessarily couples many domain types
public class XmlRepairPolarionService extends PolarionService {

    // The two refusals checkAccess can raise: the administrator's role setting, then Polarion's own
    // permissions. They lived in RolesUtils, which the shared role code replaced.
    public static final String MSG_NOT_AUTHORIZED_BY_ADMIN = "Repair operation is restricted for current user by the Administrator.";
    public static final String MSG_NO_PERMISSIONS = "Current user is not allowed to modify the entity.";

    // Enumeration ids as resolved by Polarion's REST v1 enumerations endpoint (see EnumerationResourceReference#enumId)
    private static final String WORK_ITEM_TYPE_ENUM_ID = "work-item-type";
    private static final String DOCUMENT_TYPE_ENUM_ID = "documents/document-type";
    private static final String LINK_ROLE_ENUM_ID = ModuleStructureLinkRoleRepairer.LINK_ROLE_ENUM_ID;

    public static final Map<EntityType, List<IRepairer>> REPAIRERS = Map.of(
            EntityType.COLLECTION, List.of(
                    new ModuleContentLinksRepairer(),
                    new ModuleDuplicateLayoutDeclarationRepairer(),
                    new ModuleMissingTitleHeadingRepairer(),
                    new ModuleTablesAndFiguresCaptionRepairer(),
                    new ModuleWrongLayoutAssignmentsRepairer(),
                    new ModuleWrongTitleHeadingPositionRepairer(),
                    new ModuleNonExistentWorkItemsRepairer(),
                    new ModuleStandardStructureLinkRoleRepairer(),
                    new FieldsFormattingSymbolsRepairer(),
                    new FieldsInvalidEnumerationValueRepairer(),
                    new FieldsInvalidUserValueRepairer(),
                    new FieldsRichTextLinksRepairer(),
                    new RichTextDocumentLinksRepairer(),
                    new FieldsWrongTypeRepairer()
            ),
            EntityType.DOCUMENT, List.of(
                    new ModuleContentLinksRepairer(),
                    new ModuleDuplicateLayoutDeclarationRepairer(),
                    new ModuleMissingTitleHeadingRepairer(),
                    new ModuleTablesAndFiguresCaptionRepairer(),
                    new ModuleWrongLayoutAssignmentsRepairer(),
                    new ModuleWrongTitleHeadingPositionRepairer(),
                    new ModuleNonExistentWorkItemsRepairer(),
                    new ModuleStandardStructureLinkRoleRepairer(),
                    new FieldsFormattingSymbolsRepairer(),
                    new FieldsInvalidEnumerationValueRepairer(),
                    new FieldsInvalidUserValueRepairer(),
                    new FieldsRichTextLinksRepairer(),
                    new RichTextDocumentLinksRepairer(),
                    new FieldsWrongTypeRepairer()
            ),
            EntityType.TESTRUN, List.of(
                    new TestRunBrokenLinksRepairer()
            ),
            EntityType.WORKITEM, List.of(
                    new BrokenLinkedWorkItemsRepairer(),
                    new FieldsFormattingSymbolsRepairer(),
                    new FieldsInvalidEnumerationValueRepairer(),
                    new FieldsInvalidUserValueRepairer(),
                    new FieldsRichTextLinksRepairer(),
                    new RichTextDocumentLinksRepairer(),
                    new FieldsWrongTypeRepairer()
            )
    );

    /**
     * The repairers behind the "Purge outdated data" page. A second registry on purpose: they must be
     * resolvable by {@link #scan} and {@link #repair}, but must stay out of {@link #getRepairerMetas}, which
     * fills the "Repairers" block of the General checks page.
     */
    public static final Map<EntityType, List<IRepairer>> PURGE_REPAIRERS = Map.of(
            EntityType.COLLECTION, List.of(new OutdatedCustomFieldsRepairer()),
            EntityType.DOCUMENT, List.of(new OutdatedCustomFieldsRepairer()),
            EntityType.TESTRUN, List.of(),
            EntityType.WORKITEM, List.of(new OutdatedCustomFieldsRepairer())
    );

    /**
     * The repairers behind the "Structural link" page, kept apart from {@link #REPAIRERS} for the same reason
     * the purge ones are: the page drives them alone, and changing a document's structure link role must stay
     * out of the General checks run. Only documents carry a structure link role, so the other entity types
     * offer nothing here.
     */
    public static final Map<EntityType, List<IRepairer>> STRUCTURE_LINK_REPAIRERS = Map.of(
            EntityType.COLLECTION, List.of(),
            EntityType.DOCUMENT, List.of(new ModuleStructureLinkRoleRepairer()),
            EntityType.TESTRUN, List.of(),
            EntityType.WORKITEM, List.of()
    );
    private static final int DEFAULT_LIMIT = 100;
    // Upper bound for the selectable entity list of a project. Big enough for any real project, small
    // enough to keep the response and the client-side dropdown filtering fast. Same number as the bound
    // on a submitted selection, so what the picker offers and what a scan accepts cannot diverge.
    @VisibleForTesting
    static final int ENTITY_LIST_LIMIT = ScanParams.MAX_ENTITIES;

    private final Logger logger = Logger.getLogger(XmlRepairPolarionService.class);

    public XmlRepairPolarionService() {
        super();
    }

    @VisibleForTesting
    XmlRepairPolarionService(@NotNull ITrackerService trackerService, @NotNull IProjectService projectService,
                             @NotNull ISecurityService securityService, @NotNull IPlatformService platformService,
                             @NotNull IRepositoryService repositoryService) {
        super(trackerService, projectService, securityService, platformService, repositoryService);
    }

    /**
     * @param progress receives "N of M" after each issue. Nothing is saved before the caller's transaction commits.
     */
    public List<RepairResult> repair(@NotNull RepairParams params, @NotNull Consumer<String> progress) {
        List<RepairResult> results = new ArrayList<>();
        Cache cache = new Cache();
        int total = params.getIssueMetaInfos().size();
        for (String issueMetaInfo : params.getIssueMetaInfos()) {
            IssueMetaInfo metaInfo = IssueMetaInfo.fromString(issueMetaInfo);
            try {
                RepairResult result;
                if (metaInfo.getString(IssueMetaInfo.REVISION) != null) {
                    result = new RepairResult(metaInfo, false, "Cannot repair items from a baseline/revision; switch to HEAD to repair.");
                } else {
                    String projectId = metaInfo.getString(IssueMetaInfo.PROJECT_ID);
                    String modulePath = metaInfo.getString(IssueMetaInfo.MODULE_PATH);
                    String id = metaInfo.getString(IssueMetaInfo.ID);
                    IUniqueObject entity;
                    if (modulePath != null) {
                        entity = getModule(getProject(projectId), Location.getLocation(modulePath));
                    } else if (Boolean.TRUE.equals(metaInfo.getBoolean(IssueMetaInfo.TEST_RUN))) {
                        entity = getTestRun(projectId, id);
                    } else {
                        entity = getWorkItem(projectId, id, null);
                    }
                    result = repairEntity(entity, new RepairContext(metaInfo, this, params.getConfigs(), cache));
                }
                results.add(result);
            } catch (Exception e) {
                logger.error("Error during item repair: %s".formatted(e.getMessage()), e);
                results.add(new RepairResult(metaInfo, false, "Error during item repair: %s".formatted(e.getMessage())));
            }
            progress.accept("%d of %d".formatted(results.size(), total));
        }
        return results;
    }

    /**
     * Drops from Polarion's caches whatever the given repairs left stale, in one call.
     * <p>
     * Must run after the write transaction is committed, never inside it: the repair becomes a single SVN
     * commit at the end of the transaction, so an earlier invalidation would let a concurrent read put the
     * pre-repair state straight back. One call rather than one per URI, because the invalidator walks every
     * persistence module and document storage each time it is called.
     */
    public void clearStaleCaches(@NotNull List<RepairResult> results) {
        Set<SubterraURI> uris = results.stream()
                .filter(RepairResult::isSuccess)
                .flatMap(result -> result.getStaleCacheUris().stream())
                .collect(Collectors.toSet());
        if (!uris.isEmpty()) {
            trackerService.getDataService().clearCaches(uris);
        }
    }

    public RepairResult repairEntity(@NotNull IUniqueObject entity, @NotNull RepairContext context) {
        checkAccess(entity);
        if (entity instanceof IWorkflowObject workflowObject && workflowObject.getType() == null) {
            String errorText = "Entity '%s' has no type.".formatted(((UniqueObject) entity).getReferencePath());
            return new RepairResult(IssueMetaInfo.create(workflowObject), false, errorText);
        }

        String repairerName = context.issueMetaInfo().getString(IssueMetaInfo.REPAIRER);
        IRepairer repairer = getRepairersForEntity(entity).stream()
                .filter(r -> r.getClass().getSimpleName().equals(repairerName)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Repairer '%s' not found".formatted(repairerName)));
        return repairer.repair(entity, context);
    }

    /**
     * Refuses scan parameters that no scan can run with. Callers that start a scan job call it first: a job loses the
     * exception type of its failure, so a refusal from inside the job could no longer be told apart as a bad request.
     */
    public void validateScanParams(@NotNull ScanParams params) {
        // The selection is bounded because it sizes both the query and the batch, and the UI can only ever pick
        // from a list of at most MAX_ENTITIES.
        int selectionSize = params.getEntities() == null ? 0 : params.getEntities().size();
        if (selectionSize > ScanParams.MAX_ENTITIES) {
            throw new IllegalArgumentException("Too many entities to scan: %d, at most %d are supported".formatted(selectionSize, ScanParams.MAX_ENTITIES));
        }
        if (selectionSize > 0 && buildEntitiesQuery(params.getEntityType(), params.getEntities()) == null) {
            // Every reference was unusable (null, or without an id). Treating that as "no selection" would
            // silently widen the scan to the whole project, which is the opposite of what the caller asked.
            throw new IllegalArgumentException("Entity selection contains no usable entity reference");
        }
    }

    /**
     * Refuses repair parameters with an issue meta info that no repair can read. Callers that start a repair job call
     * it first, for the same reason as {@link #validateScanParams}: one unreadable entry would otherwise fail the job.
     */
    public void validateRepairParams(@NotNull RepairParams params) {
        List<String> issueMetaInfos = params.getIssueMetaInfos();
        if (issueMetaInfos == null) {
            throw new IllegalArgumentException("Issue meta infos are missing");
        }
        for (int i = 0; i < issueMetaInfos.size(); i++) {
            String issueMetaInfo = issueMetaInfos.get(i);
            if (issueMetaInfo == null || issueMetaInfo.isBlank()) {
                throw new IllegalArgumentException("Issue meta info at index %d is empty".formatted(i));
            }
            try {
                IssueMetaInfo.fromString(issueMetaInfo);
            } catch (Exception e) {
                throw new IllegalArgumentException("Invalid issue meta info at index %d: %s".formatted(i, e.getMessage()), e);
            }
        }
    }

    @SuppressWarnings({"java:S3776", "java:S6541"}) // Ignore cognitive complexity/"brain"-method warning, refactoring would make the code less readable
    public ScanResult scan(@NotNull ScanParams params, @NotNull ScanControl control) {
        StopWatch stopWatch = StopWatch.createStarted();
        Report report = new Report();
        Cache cache =  new Cache();
        ScanResult result = new ScanResult();

        String stopReason = null;
        long processedItemsCount = 0;
        long itemsWithIssuesCount = 0;
        int queryOffset = 0;
        validateScanParams(params);
        // An explicit selection is what the user asked to scan, so it must not be cut by the "show top
        // rows" limit: the batch is at least as big as the selection.
        int selectionSize = params.getEntities() == null ? 0 : params.getEntities().size();
        String entitiesQuery = buildEntitiesQuery(params.getEntityType(), params.getEntities());
        int batchSize = Math.max(params.isHideValid() ? Math.max(params.getLimit(), DEFAULT_LIMIT) : params.getLimit(), selectionSize);
        String customQuery = combineQueries(params.getUserQuery(), entitiesQuery);

        do {
            report.info("Query started (offset=%d)...".formatted(queryOffset));
            List<? extends ModelObject> entities = queryEntities(params.getProjectId(), params.getEntityType().proto(), params.getEntitySubtype(),
                    customQuery, params.getRevision(), params.getSort(), queryOffset, batchSize);
            report.info("Query finished. %d items retrieved.".formatted(entities.size()));

            if (entities.isEmpty()) {
                break;
            }
            queryOffset += entities.size();

            boolean topItemsLimitReached = false;
            for (ModelObject object : entities) {
                stopReason = control.stopReason();
                if (stopReason != null || topItemsLimitReached) {
                    break;
                }
                IUniqueObject entity = (IUniqueObject) object.getOldApi();
                ScanEntity scanEntity = ScanEntity.from(entity);

                String scanError = null;
                try {
                    ScanContext context = new ScanContext(this, params.getRepairers(), params.getConfigs(), report, cache);
                    scanEntity(scanEntity, context.control(control));
                    scanEntity.putFields(context.entityRenderer().renderEntity(object));
                    processedItemsCount++;
                } catch (Exception e) {
                    scanError = "Error during item scan: %s".formatted(e.getMessage());
                    report.warn(scanError);
                    scanEntity.addWarning(scanError);
                    logger.error(scanError, e);
                }

                boolean noIssues = scanEntity.getIssues().isEmpty()
                        && scanEntity.getSubitems().stream().allMatch(sub -> sub.getIssues().isEmpty());
                if (!noIssues) {
                    itemsWithIssuesCount++;
                }
                if (params.isHideValid() && noIssues && scanError == null) {
                    report.info("Item '%s' will be hidden".formatted(entity.getId()));
                } else {
                    result.addItem(scanEntity);
                    report.info("Item '%s' added to list".formatted(entity.getId()));
                }

                if (params.isHideValid() && result.getItems().size() >= params.getLimit()) {
                    report.warn("Top items limit reached, stopping processing further items.");
                    topItemsLimitReached = true;
                }

                control.reportProgress("%d %s scanned, %d with issues".formatted(
                        processedItemsCount, processedItemsCount == 1 ? "item" : "items", itemsWithIssuesCount));
            }
        } while (params.isHideValid() && result.getItems().size() < params.getLimit() && stopReason == null);
        if (stopReason == null) {
            // a stop which cut the last entity short is not seen by the loop above
            stopReason = control.stopReason();
        }

        report.info("Scan process finished. %d items processed, %d items shown.".formatted(processedItemsCount, result.getItems().size()));
        report.info("Total execution time: %s".formatted(stopWatch.formatTime()));
        appendRepairerBreakdown(report, result);
        if (stopReason != null) {
            report.warn(stopReason);
        }
        result.setReport(report.toString());
        return result;
    }

    @VisibleForTesting
    void scanEntity(@NotNull ScanEntity entity, @NotNull ScanContext context) {
        if (entity.getEntity() instanceof IWorkflowObject workflowObject && workflowObject.getType() == null) {
            String errorText = "Entity '%s' has no type.".formatted(((UniqueObject) entity.getEntity()).getReferencePath());
            context.report().warn(errorText);
            entity.addWarning(errorText);
            return;
        }

        StringBuilder reportEntryBuilder = new StringBuilder();

        List<IRepairer> selectedRepairers = getRepairersForEntity(entity.getEntity()).stream()
                .filter(r -> context.repairers().contains(r.getClass().getSimpleName())).toList();
        if (selectedRepairers.isEmpty()) {
            throw new IllegalArgumentException("No repairers selected for entity '%s' of type '%s'".formatted(((UniqueObject) entity.getEntity()).getReferencePath(), entity.getEntityType()));
        }

        if (entity.getEntityType().equals(EntityType.COLLECTION)) {
            for (IBaselineCollectionElement element : ((IBaselineCollection) entity.getEntity()).getElements()) {
                String stopReason = context.stopReason();
                if (stopReason != null) {
                    // the collection itself says that some of its documents were not scanned
                    entity.addWarning(stopReason);
                    break;
                }
                if (element.getObjectWithRevision() instanceof IModule module) {
                    @SuppressWarnings("java:S1905") // Cast to ReadOnlyTransaction is required to access .documents()
                    Document document = Objects.requireNonNull((ReadOnlyTransaction) TransactionalExecutorImpl.currentTransaction())
                            .documents().getBy().revision(module.getRevision()).projectSpaceAndName(module.getProjectId(), module.getModuleFolder(), module.getModuleName());

                    ScanEntity docScanEntity = ScanEntity.from(module);
                    entity.addSubitem(docScanEntity);
                    scanEntity(docScanEntity, context);
                    docScanEntity.putFields(context.entityRenderer().renderEntity(document));
                }
            }
        } else {
            StopWatch stopWatch = StopWatch.createStarted();
            for (IRepairer selectedRepairer : selectedRepairers) {
                List<Issue> issues = selectedRepairer.scan(entity.getEntity(), context);
                reportEntryBuilder.append(selectedRepairer.getClass().getSimpleName()).append(":").append(stopWatch.formatTime()).append(" ");
                entity.addIssues(issues);
            }

            String itemPath = ((UniqueObject) entity.getEntity()).getReferencePath();
            context.report().info("Item '%s': %d issues found; %s".formatted(itemPath, entity.getIssues().size(), reportEntryBuilder.toString()));
        }
    }

    @SuppressWarnings("java:S1166") // We do not log or rethrow exception by design.
    public boolean isWorkItemExists(@NotNull String projectId, @NotNull String workItemId, @Nullable String revision) {
        try {
            getWorkItem(projectId, workItemId, revision);
            return true;
        } catch (ObjectNotFoundException e) {
            return false;
        }
    }

    public boolean isDocumentExists(@NotNull String projectId, @NotNull String spaceId, @NotNull String documentName, @Nullable String revision) {
        DocumentProbe probe = probeDocument(projectId, spaceId, documentName, revision);
        return probe != null && probe.confirms(spaceId, documentName, revision);
    }

    /**
     * Where Polarion resolves the given location to. Polarion looks up a location which no longer exists in its
     * rename map, so for a document moved or renamed meanwhile this is its new location. Null if no document is
     * found, or if the document found fails a check of {@link DocumentProbe}.
     */
    public @Nullable DocumentLocation findDocumentLocation(@NotNull String projectId, @NotNull String spaceId, @NotNull String documentName, @Nullable String revision) {
        DocumentProbe probe = probeDocument(projectId, spaceId, documentName, revision);
        return probe != null && probe.passed() ? probe.location() : null;
    }

    /**
     * What Polarion returns for the given location, with the checks it fails. Null if Polarion finds no document.
     */
    @SuppressWarnings("java:S1166") // We do not log or rethrow exception by design.
    public @Nullable DocumentProbe probeDocument(@NotNull String projectId, @NotNull String spaceId, @NotNull String documentName, @Nullable String revision) {
        try {
            return DocumentProbe.of(getModule(projectId, spaceId, documentName, revision));
        } catch (ObjectNotFoundException e) {
            return null;
        }
    }

    /**
     * The spaces of the project which hold a document of the given name, sorted. A name is unique within a
     * space only, so a document moved elsewhere is found here under the same name.
     */
    public @NotNull List<String> findDocumentSpaces(@NotNull String projectId, @NotNull String documentName) {
        String query = LuceneUtils.and(LuceneUtils.projectTerm(projectId), LuceneUtils.term("moduleName", documentName));
        IPObjectList<IModule> modules = getTrackerService().getDataService().searchInstances(IModule.PROTO, query, null);
        return modules.stream()
                // the index may match the name loosely, and may still list a document deleted meanwhile
                .filter(module -> !module.isUnresolvable() && documentName.equals(module.getModuleName()))
                .map(IModule::getModuleFolder)
                .distinct()
                .sorted()
                .toList();
    }

    /**
     * Resolves the test run the way Polarion's own test management service does. That service is reachable
     * only through Guice, which this bundle does not depend on.
     */
    public @NotNull ITestRun getTestRun(@NotNull String projectId, @NotNull String testRunId) {
        IPObject testRun = trackerService.getDataService().getInstance(testRunObjectId(getProject(projectId).getContextId(), testRunId));
        return getResolvableObjectOrThrow(testRun, null, "TestRun '%s' not found in project '%s'".formatted(testRunId, projectId));
    }

    @VisibleForTesting
    @NotNull IObjectId testRunObjectId(@NotNull IContextId contextId, @NotNull String testRunId) {
        return ObjectId.getCrossContextObjectId(contextId, LocalId.getLocalId(ITestRun.PROTO, testRunId));
    }

    public boolean userAuthorizedForRepair(@NotNull String projectId) {
        AuthorizationModel authorizationModel = (AuthorizationModel)
                NamedSettingsRegistry.INSTANCE.getByFeatureName(AuthorizationSettings.FEATURE_NAME).read(
                        ScopeUtils.getScopeFromProject(projectId), SettingId.fromName(NamedSettings.DEFAULT_NAME), null);
        List<String> allowedRoles = authorizationModel.getAllRoles();

        String currentUser = securityService.getCurrentUser();
        Collection<String> globalRoles = securityService.getRolesForUser(currentUser);
        if (globalRoles.stream().anyMatch(allowedRoles::contains)) {
            return true;
        } else {
            IContextId projectContext = getTrackerProject(projectId).getContextId();
            Collection<String> projectRoles = securityService.getRolesForUser(currentUser, projectContext);
            return projectRoles.stream().anyMatch(allowedRoles::contains);
        }
    }

    /**
     * Whether Polarion itself lets the current user change the configuration of the project, which is what the
     * project's administration asks for: the counterpart of {@code can().modify()} for files that are no entity.
     */
    public boolean userCanModifyConfiguration(@NotNull String projectId) {
        return securityService.hasPermission(AdministrationPermission.forAction(AdministrationPermission.ACTION_MODIFY), getTrackerProject(projectId).getContextId());
    }

    public List<RepairerMeta> getRepairerMetas(EntityType entityType) {
        return REPAIRERS.get(entityType).stream()
                .map(r -> new RepairerMeta(r.getClass().getSimpleName(), r.getDisplayName(), r.getDescription(), r.getConfigs())).toList();
    }

    @SuppressWarnings({"rawtypes", "unchecked", "java:S1452", "java:S107"}) // Wildcard comes from Polarion API return type, 8 params is a lot but all of them are required
    public List<? extends ModelObject> queryEntities(@NotNull String projectId, @NotNull PrototypeEnum entityPrototype,
                                                     @Nullable String subtype, @Nullable String customQuery,
                                                     @Nullable String revision, @Nullable String sort,
                                                     @Nullable Integer offset, @Nullable Integer limit) {
        ReadOnlyTransaction transaction = TransactionalExecutorImpl.currentTransaction();
        if (transaction == null) {
            throw new IllegalStateException("This method must be called within a transaction");
        }
        ModelObjectsSearch search = transaction.byEnum(entityPrototype).search();
        // The subtype arrives from a request and is a value, so it is escaped. The custom query is
        // free-form Lucene by design and is never escaped. With both parts present LuceneUtils.and
        // brackets each one. With only the query, addScopeToLuceneQuery wraps it before adding the scope.
        String query = LuceneUtils.and(subtype == null ? null : LuceneUtils.term("type", subtype), customQuery);
        String scopedQuery = ((InternalPolarionUtils) transaction.utils())
                .addScopeToLuceneQuery(new ScopeFactoryImpl().fromPath(projectId), query);
        String sortNormalized = normalizeSort(sort);

        IterableWithSize<? extends ModelObject> results = search
                .query(scopedQuery)
                .baseline(revision)
                .sort(StringUtils.isEmpty(sortNormalized) ? "created" : sortNormalized)
                .limit(limit == null ? DEFAULT_LIMIT : limit)
                .offset(offset == null ? 0 : offset);

        return results.toArrayList();
    }

    /**
     * Lists the entities of a project the user can select for scanning. Not supported for work items:
     * a project holds far too many of them for a dropdown, they are selected by query instead.
     */
    public List<EntityInfo> getEntities(@NotNull String projectId, @NotNull EntityType entityType, @Nullable String entitySubtype) {
        if (entityType == EntityType.WORKITEM) {
            throw new IllegalArgumentException("Entity list is not supported for work items, use a query instead");
        }
        List<? extends ModelObject> entities = queryEntities(projectId, entityType.proto(), StringUtils.getNullIfEmpty(entitySubtype),
                null, null, null, 0, ENTITY_LIST_LIMIT);
        if (entities.size() >= ENTITY_LIST_LIMIT) {
            logger.warn("Entity list of project '%s' hit the limit of %d items, it may be incomplete.".formatted(projectId, ENTITY_LIST_LIMIT));
        }
        return entities.stream()
                .map(object -> toEntityInfo((IUniqueObject) object.getOldApi()))
                .filter(Objects::nonNull)
                .sorted(Comparator.comparing((EntityInfo info) -> info.space() == null ? "" : info.space(), String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(EntityInfo::name, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    @VisibleForTesting
    @Nullable
    EntityInfo toEntityInfo(@NotNull IUniqueObject entity) {
        if (entity instanceof IModule module) {
            // The index can still hold a document the repository no longer resolves: reading its data throws.
            if (module.isUnresolvable()) {
                logger.warn("Skipping unresolvable document '%s/%s'".formatted(module.getModuleFolder(), module.getModuleName()));
                return null;
            }
            return new EntityInfo(module.getModuleFolder(), module.getModuleName(),
                    Objects.requireNonNullElse(module.getTitleOrName(), module.getModuleName()),
                    module.getType() == null ? null : module.getType().getId());
        }
        if (entity instanceof IBaselineCollection collection) {
            if (collection.isUnresolvable()) {
                logger.warn("Skipping unresolvable collection '%s'".formatted(collection.getId()));
                return null;
            }
            return new EntityInfo(null, entity.getId(), Objects.requireNonNullElse(collection.getName(), entity.getId()), null);
        }
        return null;
    }

    /**
     * Builds the query fragment selecting exactly the given entities. Documents are addressed the way
     * Polarion itself addresses them in Lucene (space.id + moduleName), everything else by id.
     */
    @VisibleForTesting
    @Nullable
    String buildEntitiesQuery(@NotNull EntityType entityType, @Nullable List<EntityRef> entities) {
        if (entities == null || entities.isEmpty()) {
            return null;
        }
        Stream<String> fragments = entities.stream()
                .filter(ref -> ref != null && !StringUtils.isEmpty(ref.getId()))
                .map(ref -> entityType == EntityType.DOCUMENT ? documentFragment(ref) : LuceneUtils.term("id", ref.getId()));
        String query = fragments.collect(Collectors.joining(" OR "));
        return StringUtils.getNullIfEmpty(query);
    }

    private @NotNull String documentFragment(@NotNull EntityRef ref) {
        String moduleName = LuceneUtils.term("moduleName", ref.getId());
        return StringUtils.isEmpty(ref.getSpace())
                ? "(%s)".formatted(moduleName)
                // Both parts are single terms built here, so they need no protective brackets of their
                // own: only the fragment as a whole does, because the fragments are joined with OR.
                : "(%s AND %s)".formatted(LuceneUtils.term("space.id", ref.getSpace()), moduleName);
    }

    @VisibleForTesting
    @Nullable
    String combineQueries(@Nullable String userQuery, @Nullable String entitiesQuery) {
        return StringUtils.getNullIfEmpty(LuceneUtils.and(userQuery, entitiesQuery));
    }

    /**
     * Polarion has a bug: a leading space like " created" or two or more consecutive spaces between fields (e.g. "created  updated")
     * lead to StringIndexOutOfBoundsException. This method normalizes the sort parameter to prevent such exceptions.
     */
    @VisibleForTesting
    String normalizeSort(@Nullable String sort) {
        return sort == null ? "" : sort.trim().replaceAll("\\s+", " ");
    }

    @VisibleForTesting
    void checkAccess(IUniqueObject entity) {
        if (!userAuthorizedForRepair(Objects.requireNonNull(entity.getProjectId()))) {
            throw new UnauthorizedException(MSG_NOT_AUTHORIZED_BY_ADMIN);
        } else if (!entity.can().modify()) {
            throw new UnauthorizedException(MSG_NO_PERMISSIONS);
        }
    }

    @VisibleForTesting
    List<IRepairer> getRepairersForEntity(IUniqueObject entity) {
        EntityType entityType = EntityType.fromPrototype(entity.getPrototype());
        return Stream.of(REPAIRERS, PURGE_REPAIRERS, STRUCTURE_LINK_REPAIRERS)
                .flatMap(registry -> registry.get(entityType).stream()).toList();
    }

    @VisibleForTesting
    void appendRepairerBreakdown(@NotNull Report report, @NotNull ScanResult result) {
        Map<String, Integer> countByRepairer = new HashMap<>();
        for (ScanEntity item : result.getItems()) {
            countIssuesRecursive(item, countByRepairer);
        }
        if (countByRepairer.isEmpty()) {
            return;
        }
        Map<String, String> repairerNames = Stream.of(REPAIRERS, PURGE_REPAIRERS, STRUCTURE_LINK_REPAIRERS)
                .flatMap(registry -> registry.values().stream())
                .flatMap(List::stream)
                .collect(Collectors.toMap(IRepairer::getRepairerId, IRepairer::getDisplayName, (a, b) -> a));
        StringBuilder sb = new StringBuilder("Issues by repairer:");
        countByRepairer.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .forEach(e -> sb.append("\n  ")
                        .append(repairerNames.getOrDefault(e.getKey(), e.getKey()))
                        .append(": ")
                        .append(e.getValue()));
        report.info(sb.toString());
    }

    private void countIssuesRecursive(@NotNull ScanEntity entity, @NotNull Map<String, Integer> acc) {
        for (Issue issue : entity.getIssues()) {
            acc.merge(issue.getRepairer(), 1, Integer::sum);
        }
        for (ScanEntity sub : entity.getSubitems()) {
            countIssuesRecursive(sub, acc);
        }
    }

    public Set<FieldMetadata> getAllFields(String proto, IContextId contextId, String typeId, boolean compareTypeClass, IType... fieldTypes) {
        Set<FieldMetadata> generalFields = getGeneralFields(proto, contextId, typeId);
        Set<FieldMetadata> customFields = getCustomFields(proto, contextId, typeId);
        return Stream.of(generalFields, customFields).flatMap(Collection::stream)
                .filter(f -> {
                    Predicate<IType> typePredicate = t -> compareTypeClass ? t.getClass().equals(f.getType().getClass()) : t.equals(f.getType());
                    return fieldTypes.length == 0 || Stream.of(fieldTypes).anyMatch(typePredicate);
                })
                .collect(Collectors.toSet());
    }

    public List<BaselineInfo> getBaselines(String projectId) {
        IInternalBaselinesManager baselinesManager = (IInternalBaselinesManager) getTrackerProject(projectId).getBaselinesManager();
        IPObjectList<IBaseline> projectBaselines = baselinesManager.getBaselines();
        return projectBaselines.stream()
                .map(b -> new BaselineInfo(b.getBaseRevision(), b.getName()))
                .sorted().toList();
    }

    public List<TypeInfo> getWorkItemTypes(@NotNull String projectId) {
        return getEnumerationTypes(projectId, WORK_ITEM_TYPE_ENUM_ID);
    }

    public List<TypeInfo> getDocumentTypes(@NotNull String projectId) {
        return getEnumerationTypes(projectId, DOCUMENT_TYPE_ENUM_ID);
    }

    /** The work item link roles of a project, which is what the "Structural link" page offers as target role. */
    public List<TypeInfo> getLinkRoles(@NotNull String projectId) {
        return getEnumerationTypes(projectId, LINK_ROLE_ENUM_ID);
    }

    private List<TypeInfo> getEnumerationTypes(@NotNull String projectId, @NotNull String enumId) {
        ReadOnlyTransaction transaction = TransactionalExecutorImpl.currentTransaction();
        if (transaction == null) {
            throw new IllegalStateException("This method must be called within a transaction");
        }
        getProject(projectId); // without this Polarion reports a missing project as "permission denied" on the enumeration, mapped to HTTP 500
        Enumeration enumeration = transaction.enumerations().getEnumeration(enumId).forProject(projectId);
        return enumeration.options().toArrayList().stream()
                .map(option -> new TypeInfo(option.id(), option.fields().name().get(), option.fields().iconURL().url()))
                .toList();
    }

}
