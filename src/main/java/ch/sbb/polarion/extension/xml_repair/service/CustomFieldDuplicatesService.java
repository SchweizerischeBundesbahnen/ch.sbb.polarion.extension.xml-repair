package ch.sbb.polarion.extension.xml_repair.service;

import ch.sbb.polarion.extension.generic.rest.exception.UnauthorizedException;
import ch.sbb.polarion.extension.xml_repair.repairers.CustomFieldDuplicatesRepairer;
import ch.sbb.polarion.extension.xml_repair.service.model.duplicates.CustomFieldDuplicate;
import ch.sbb.polarion.extension.xml_repair.service.model.duplicates.CustomFieldDuplicateRef;
import ch.sbb.polarion.extension.xml_repair.service.model.duplicates.CustomFieldDuplicateRepairResult;
import ch.sbb.polarion.extension.xml_repair.service.model.duplicates.CustomFieldDuplicatesRepairParams;
import ch.sbb.polarion.extension.xml_repair.service.model.duplicates.CustomFieldDuplicatesScanResult;
import com.polarion.core.util.logging.Logger;
import com.polarion.platform.core.PlatformContext;
import com.polarion.platform.persistence.ICustomFieldsService;
import com.polarion.platform.persistence.IPrototypeService;
import com.polarion.platform.persistence.model.IPrototype;
import com.polarion.platform.service.repository.IRepositoryReadOnlyConnection;
import com.polarion.subterra.base.data.model.IStructType;
import com.polarion.subterra.base.location.ILocation;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Checks the custom fields configuration files of a project for fields declared more than once, and
 * repairs them. The work on the content is {@link CustomFieldDuplicatesRepairer}'s; this class
 * finds the files and reads and writes them.
 * <p>
 * It is a service of its own, apart from the scan and repair of {@link XmlRepairPolarionService}, because those
 * walk the entities a query returns, and a configuration file is not one.
 */
public class CustomFieldDuplicatesService {

    static final String MSG_NO_CONFIGURATION_PERMISSION = "Current user is not allowed to modify the configuration of the project.";
    static final String MSG_NO_READ_PERMISSION = "Current user is not allowed to read the project.";

    private static final Logger logger = Logger.getLogger(CustomFieldDuplicatesService.class);

    private final XmlRepairPolarionService polarionService;
    private final IPrototypeService prototypeService;
    private final CustomFieldDuplicatesRepairer repairer = new CustomFieldDuplicatesRepairer();

    public CustomFieldDuplicatesService(@NotNull XmlRepairPolarionService polarionService) {
        this(polarionService, PlatformContext.getPlatform().lookupService(IPrototypeService.class));
    }

    @VisibleForTesting
    CustomFieldDuplicatesService(@NotNull XmlRepairPolarionService polarionService, @NotNull IPrototypeService prototypeService) {
        this.polarionService = polarionService;
        this.prototypeService = prototypeService;
    }

    /**
     * @param projectId the project whose own configuration is checked
     * @throws IllegalArgumentException if no project is given
     * @throws UnauthorizedException    if the user may not read the project
     */
    public @NotNull CustomFieldDuplicatesScanResult scan(@Nullable String projectId) {
        String checkedProjectId = requireProject(projectId);
        if (!polarionService.getProject(checkedProjectId).can().read()) {
            throw new UnauthorizedException(MSG_NO_READ_PERMISSION);
        }
        List<String> files = new ArrayList<>();
        List<CustomFieldDuplicate> duplicates = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        for (ILocation file : findDefinitionFiles(checkedProjectId).values()) {
            String path = file.getLocationPath();
            files.add(path);
            try {
                duplicates.addAll(repairer.scan(path, read(file)));
            } catch (Exception e) {
                logger.warn("Cannot check '%s': %s".formatted(path, e.getMessage()), e);
                warnings.add("%s: %s".formatted(path, e.getMessage()));
            }
        }
        return new CustomFieldDuplicatesScanResult(files, duplicates, warnings);
    }

    /**
     * Removes the subsequent declarations of the given fields. Must run in a write transaction; each changed
     * file is written once, however many of its fields are repaired.
     *
     * @return one result per requested field, in the order of the request
     * @throws UnauthorizedException    if the administrator did not allow the user to repair in this project, or
     *                                  Polarion does not let the user change its configuration
     * @throws IllegalArgumentException if no project is given, or a duplicate lacks its location or field id
     */
    public @NotNull List<CustomFieldDuplicateRepairResult> repair(@NotNull CustomFieldDuplicatesRepairParams params) {
        String projectId = requireProject(params.getProjectId());
        checkAccess(projectId);
        if (params.getDuplicates() == null || params.getDuplicates().stream().anyMatch(ref -> ref == null || ref.getLocation() == null || ref.getFieldId() == null)) {
            throw new IllegalArgumentException("Each duplicate to repair needs a location and a field id");
        }

        // Only a file the scan of this project would read is ever written, whatever the request names.
        Map<String, ILocation> knownFiles = findDefinitionFiles(projectId);
        // Per file: the fields to repair, each with whether its differing declarations are removed too.
        Map<String, Map<String, Boolean>> fieldsByFile = new LinkedHashMap<>();
        for (CustomFieldDuplicateRef ref : params.getDuplicates()) {
            boolean removeDiffering = ref.getRemoveDiffering() != null ? ref.getRemoveDiffering() : params.isRemoveDiffering();
            // A field named twice loses its differing declarations only if every mention asks for it.
            fieldsByFile.computeIfAbsent(ref.getLocation(), location -> new LinkedHashMap<>()).merge(ref.getFieldId(), removeDiffering, Boolean::logicalAnd);
        }

        Map<CustomFieldDuplicateRef, CustomFieldDuplicateRepairResult> results = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, Boolean>> entry : fieldsByFile.entrySet()) {
            String path = entry.getKey();
            repairFile(path, knownFiles.get(path), entry.getValue())
                    .forEach(result -> results.put(new CustomFieldDuplicateRef(result.location(), result.fieldId()), result));
        }
        return params.getDuplicates().stream().map(ref -> results.get(new CustomFieldDuplicateRef(ref.getLocation(), ref.getFieldId()))).toList();
    }

    private @NotNull List<CustomFieldDuplicateRepairResult> repairFile(@NotNull String path, @Nullable ILocation file, @NotNull Map<String, Boolean> removeDifferingByFieldId) {
        List<String> fieldIds = List.copyOf(removeDifferingByFieldId.keySet());
        if (file == null) {
            return failed(path, fieldIds, "Not a custom fields configuration file of this project.");
        }
        try {
            String xml = read(file);
            CustomFieldDuplicatesRepairer.Outcome outcome = repairer.repair(path, xml, removeDifferingByFieldId);
            if (outcome.changed(xml)) {
                polarionService.getConnection(file).setContent(file, new ByteArrayInputStream(outcome.xml().getBytes(StandardCharsets.UTF_8)));
            }
            return outcome.results();
        } catch (Exception e) {
            logger.error("Error during repair of '%s': %s".formatted(path, e.getMessage()), e);
            return failed(path, fieldIds, "Error during repair: %s".formatted(e.getMessage()));
        }
    }

    /**
     * Where Polarion keeps custom field definitions, relative to the root of a project:
     * what its own data model says, so a kind of object which gets custom fields in a later Polarion version is
     * covered without a change here. Every prototype which allows custom fields names its definition file in
     * the annotation {@link ICustomFieldsService#ANNOTATION_KEY_DEFINITION_FILE}; so do the structures, which is
     * what a test record is.
     */
    @VisibleForTesting
    @NotNull Set<String> getDefinitionPaths() {
        Set<String> paths = new TreeSet<>();
        for (Object name : prototypeService.getPrototypeNames()) {
            IPrototype prototype = prototypeService.getPrototype((String) name);
            if (prototype != null && prototype.allowsCustomFields()) {
                addDefinitionPath(paths, prototype.getAnnotationValue(ICustomFieldsService.ANNOTATION_KEY_DEFINITION_FILE));
            }
        }
        for (String name : prototypeService.getStructPrototypeNames()) {
            IStructType structure = prototypeService.getStructPrototype(name);
            if (structure != null && structure.allowsCustomFields()) {
                addDefinitionPath(paths, structure.getAnnotation(ICustomFieldsService.ANNOTATION_KEY_DEFINITION_FILE));
            }
        }
        return paths;
    }

    private void addDefinitionPath(@NotNull Set<String> paths, @Nullable String path) {
        if (path != null && !path.isEmpty()) {
            paths.add(path.startsWith("/") ? path.substring(1) : path);
        }
    }

    private @NotNull List<CustomFieldDuplicateRepairResult> failed(@NotNull String path, @NotNull List<String> fieldIds, @NotNull String message) {
        return fieldIds.stream().distinct().map(fieldId -> new CustomFieldDuplicateRepairResult(path, fieldId, false, 0, 0, message)).toList();
    }

    /**
     * The global configuration, and that of a project group, is inherited by other projects, so it is neither
     * checked nor repaired. Without this an empty id would have to mean one of them.
     */
    private @NotNull String requireProject(@Nullable String projectId) {
        if (projectId == null || projectId.isBlank()) {
            throw new IllegalArgumentException("Parameter 'projectId' should be provided");
        }
        return projectId;
    }

    private void checkAccess(@NotNull String projectId) {
        if (!polarionService.userAuthorizedForRepair(projectId)) {
            throw new UnauthorizedException(XmlRepairPolarionService.MSG_NOT_AUTHORIZED_BY_ADMIN);
        } else if (!polarionService.userCanModifyConfiguration(projectId)) {
            throw new UnauthorizedException(MSG_NO_CONFIGURATION_PERMISSION);
        }
    }

    /**
     * The project's own custom fields configuration files by repository path, sorted by it. The files it
     * inherits from its project group or from the global configuration are not among them.
     */
    @VisibleForTesting
    @NotNull Map<String, ILocation> findDefinitionFiles(@NotNull String projectId) {
        ILocation root = polarionService.getProject(projectId).getLocation();
        IRepositoryReadOnlyConnection connection = polarionService.getReadOnlyConnection(root);
        List<ILocation> files = new ArrayList<>();
        for (String definitionPath : getDefinitionPaths()) {
            int separator = definitionPath.lastIndexOf('/');
            ILocation folder = separator < 0 ? root : root.append(definitionPath.substring(0, separator));
            String fileName = definitionPath.substring(separator + 1);
            // The file of a type is the generic one with the type in front: requirement-custom-fields.xml
            String typeFileSuffix = "-" + fileName;
            if (connection.exists(folder) && connection.isFolder(folder)) {
                connection.getSubLocations(folder, false).stream()
                        .filter(location -> location.getLastComponent().equals(fileName) || location.getLastComponent().endsWith(typeFileSuffix))
                        .filter(connection::isFile)
                        .forEach(files::add);
            }
        }
        Map<String, ILocation> byPath = new LinkedHashMap<>();
        files.stream().sorted(Comparator.comparing(ILocation::getLocationPath)).forEach(file -> byPath.put(file.getLocationPath(), file));
        return byPath;
    }

    /**
     * Polarion reads these files as UTF-8 whatever their XML declaration says, so the same is done here. Other
     * content is refused rather than read with replacement characters, which a repair would write back.
     */
    private @NotNull String read(@NotNull ILocation file) throws IOException {
        try (InputStream content = polarionService.getReadOnlyConnection(file).getContent(file)) {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(content.readAllBytes())).toString();
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("The file is not encoded in UTF-8", e);
        }
    }

}
