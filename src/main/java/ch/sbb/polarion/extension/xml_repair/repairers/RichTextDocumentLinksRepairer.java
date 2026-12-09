package ch.sbb.polarion.extension.xml_repair.repairers;

import ch.sbb.polarion.extension.generic.fields.FieldType;
import ch.sbb.polarion.extension.generic.fields.model.FieldMetadata;
import ch.sbb.polarion.extension.generic.regex.RegexMatcher;
import ch.sbb.polarion.extension.xml_repair.service.model.DocumentLocation;
import ch.sbb.polarion.extension.xml_repair.service.model.DocumentProbe;
import ch.sbb.polarion.extension.xml_repair.service.model.IContext;
import ch.sbb.polarion.extension.xml_repair.service.model.Issue;
import ch.sbb.polarion.extension.xml_repair.service.model.IssueMetaInfo;
import ch.sbb.polarion.extension.xml_repair.service.model.repair.RepairContext;
import ch.sbb.polarion.extension.xml_repair.service.model.repair.RepairResult;
import ch.sbb.polarion.extension.xml_repair.service.model.scan.ScanContext;
import com.polarion.alm.tracker.model.IModule;
import com.polarion.alm.tracker.model.IWorkflowObject;
import com.polarion.core.util.StringUtils;
import com.polarion.core.util.types.Text;
import org.apache.commons.lang3.StringEscapeUtils;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Checks the links to documents which rich text carries as 'polarion-rte-link' spans of the type 'document'.
 * Such a link addresses its target by space and name, so moving the document to another space breaks it.
 * The counterpart for links to work items is {@link BaseLinksRepairer}.
 */
public class RichTextDocumentLinksRepairer extends BaseRepairer {

    public static final String NAME = "Rich text: Broken Links to Documents";

    // the space of a link which names none; Polarion's getModuleFolder() returns the same for a document in it
    static final String DEFAULT_SPACE = "_default";
    private static final String LINK = "link";
    private static final String GROUP_NAME = "documentName";
    private static final String GROUP_SPACE = "spaceName";
    private static final String GROUP_PROJECT = "projectId";
    private static final String GROUP_REVISION = "revision";
    private static final String DATA_SPACE_NAME_TEMPLATE = "data-space-name=\"%s\"";
    private static final String DATA_ITEM_NAME_TEMPLATE = "data-item-name=\"%s\"";
    private static final String DATA_ITEM_NAME_ANCHOR = "data-item-name=";
    private static final String CACHE_SPACES_KEY = "DOCUMENT_SPACES";
    private static final String CACHE_PROBE_KEY = "DOCUMENT_PROBE";
    private static final String CANNOT_READ = "Polarion returns a document for this link which the current user cannot read, so the link cannot be checked or fixed. " +
            "Check the permissions of the document, or reindex if Polarion data may be out of sync with the repository.";
    // A character no project, space or document name carries, so that the parts of a key cannot run into each other:
    // joined by '_', the space 'Design_A' with the document 'Spec' would share a key with 'Design' and 'A_Spec'.
    private static final String CACHE_KEY_SEPARATOR = "\u0000";

    // Only the opening tag is matched: every attribute lives there, and it is the only part a repair rewrites.
    private static final String LINK_REGEX = "<span\\s+" +
            "(?=[^>]*class=\"polarion-rte-link\")" +
            "(?=[^>]*data-type=\"document\")" +
            "(?=[^>]*data-item-name=\"(?<documentName>[^\"]+)\")" +
            "(?=[^>]*data-space-name=\"(?<spaceName>[^\"]*)\")?" +
            "(?=[^>]*data-scope=\"(?<projectId>[^\"]+)\")?" +
            "(?=[^>]*data-revision=\"(?<revision>[^\"]+)\")?" +
            "[^>]*>";

    @Override
    public List<Issue> scan(IWorkflowObject entity, ScanContext context) {
        List<Issue> issues = new ArrayList<>();
        for (String fieldId : getTextFieldIds(entity, context)) {
            if (entity.getValue(fieldId) instanceof Text textValue) {
                RegexMatcher.get(LINK_REGEX).useJavaUtil().processEntry(textValue.getContent(), regexEngine -> {
                    DocumentLink link = DocumentLink.from(regexEngine.group(), regexEngine.group(GROUP_NAME), regexEngine.group(GROUP_SPACE),
                            regexEngine.group(GROUP_PROJECT), regexEngine.group(GROUP_REVISION), entity);
                    if (!documentExists(context, link, link.space())) {
                        issues.add(new Issue(IssueMetaInfo.create(entity).set(FIELD_ID, fieldId).set(LINK, link.markup()), this, describeIssue(context, link)));
                    }
                });
            }
        }
        return issues;
    }

    @Override
    protected @NotNull RepairResult repair(IWorkflowObject entity, RepairContext context) {
        IssueMetaInfo issueMetaInfo = context.issueMetaInfo();
        String fieldId = issueMetaInfo.getString(FIELD_ID);
        if (!(entity.getValue(fieldId) instanceof Text text)) {
            return new RepairResult(issueMetaInfo, false, "Field '%s' is not of type Text.".formatted(fieldId));
        }
        String linkToFix = issueMetaInfo.getString(LINK);
        String html = StringUtils.getEmptyIfNull(text.getContent());
        if (!html.contains(linkToFix)) {
            return new RepairResult(issueMetaInfo, false, "The link to fix was not found in the content, possibly it was already fixed or the content was changed since the scan.");
        }

        RepairResult result = new RepairResult(issueMetaInfo, false);
        // The scan reports one issue per occurrence, so the same link used several times yields several issues
        // carrying identical markup. Repair only the first occurrence still broken: fixing all of them at once
        // would leave the remaining issues reporting a failure although the content is correct.
        AtomicBoolean occurrenceHandled = new AtomicBoolean(false);
        String fixedHtml = RegexMatcher.get(LINK_REGEX).useJavaUtil().replace(html, regexEngine -> {
            String markup = regexEngine.group();
            if (!Objects.equals(markup, linkToFix) || occurrenceHandled.getAndSet(true)) {
                return markup;
            }
            String rawSpace = regexEngine.group(GROUP_SPACE);
            String rawName = regexEngine.group(GROUP_NAME);
            DocumentLink link = DocumentLink.from(markup, rawName, rawSpace,
                    regexEngine.group(GROUP_PROJECT), regexEngine.group(GROUP_REVISION), entity);
            return fixLink(context, link, rawSpace, rawName, result);
        });
        if (result.isSuccess()) {
            entity.setValue(fieldId, text.isPlain() ? Text.plain(fixedHtml) : Text.html(fixedHtml));
        }
        return result;
    }

    /**
     * The markup the link gets: pointed to the repair target, or unchanged with a warning which says why.
     */
    private String fixLink(IContext context, DocumentLink link, @Nullable String rawSpace, String rawName, RepairResult result) {
        if (documentExists(context, link, link.space())) {
            result.addWarning("The link is not broken any more: document '%s' exists in the space '%s'.".formatted(link.name(), link.space()));
            return link.markup();
        }
        if (isUnreadable(context, link)) {
            result.addWarning(CANNOT_READ);
            return link.markup();
        }
        Optional.ofNullable(explainDataFailures(context, link)).ifPresent(result::addWarning);
        DocumentLocation target = findRepairTarget(context, link);
        if (target == null) {
            result.addWarning(describeRepairability(context, link));
            return link.markup();
        }
        result.setSuccess(true);
        return pointTo(link.markup(), rawSpace, rawName, link, target);
    }

    @Override
    public String getDisplayName() {
        return NAME;
    }

    @Override
    public String getDescription() {
        return "Finds links to documents in rich text (fields and the document body) and checks if the referenced document exists in the space the link names. " +
                "Such a link breaks when the document is moved to another space or renamed. " +
                "A link is also reported if the current user cannot read the document Polarion returns, or its content cannot be loaded " +
                "(Polarion data may be out of sync with the repository). " +
                "If Polarion knows the new location of the document, the link is pointed to it. " +
                "Otherwise, if the document is found in exactly one other space of the same project, the link is pointed to that space; " +
                "otherwise the link is reported as not repairable.";
    }

    private Set<String> getTextFieldIds(IWorkflowObject entity, ScanContext context) {
        Set<String> fieldIds = getAllFieldsUsingCache(context, entity.getPrototype().getName(), entity.getContextId(),
                Objects.requireNonNull(entity.getType()).getId(), false, FieldType.TEXT.getType(), FieldType.RICH.getType())
                .stream().map(FieldMetadata::getId).collect(Collectors.toCollection(TreeSet::new));
        if (entity instanceof IModule) {
            // The body of a document is where most of these links live, so it is scanned whether or not
            // the field listing above returns it.
            fieldIds.add(IModule.KEY_HOMEPAGECONTENT);
        }
        return fieldIds;
    }

    /**
     * What Polarion returns for the link pointed to the given space. Asked once per location: it answers whether the
     * link is broken, where Polarion moved the document, and what is wrong with it.
     */
    private @Nullable DocumentProbe probe(IContext context, DocumentLink link, String space) {
        String key = String.join(CACHE_KEY_SEPARATOR, CACHE_PROBE_KEY, link.projectId(), space, link.name(), String.valueOf(link.revision()));
        return context.getAndCache(key, () -> context.polarionService().probeDocument(link.projectId(), space, link.name(), link.revision()));
    }

    private boolean documentExists(IContext context, DocumentLink link, String space) {
        DocumentProbe probe = probe(context, link, space);
        return probe != null && probe.confirms(space, link.name(), link.revision());
    }

    /**
     * True if Polarion returns a document for the link which the current user cannot read, while its data shows no failure.
     * Such a link can be neither checked nor fixed.
     */
    private boolean isUnreadable(IContext context, DocumentLink link) {
        DocumentProbe probe = probe(context, link, link.space());
        return probe != null && probe.unreadableOnly();
    }

    private String describeIssue(IContext context, DocumentLink link) {
        if (isUnreadable(context, link)) {
            return "Unreadable link found: document '%s' in the space '%s' of the project '%s'. %s".formatted(
                    nameWithRevision(link), link.space(), link.projectId(), CANNOT_READ);
        }
        return Stream.of(describeBrokenLink(link), explainDataFailures(context, link), describeRepairability(context, link))
                .filter(Objects::nonNull).collect(Collectors.joining(" "));
    }

    /**
     * The spaces of the link's project, other than the one the link names, where a document of that name can
     * be opened. For a link pinned to a revision, only those where it existed at that revision. A space where
     * Polarion returns a document with broken data does not count: the link would stay broken there. A space
     * where the current user cannot read the document counts, so that it keeps a match by name ambiguous, but
     * it is never a repair target, see {@link #isUnreadableIn}.
     */
    private List<String> findOtherSpaces(IContext context, DocumentLink link) {
        // the cache hands out null for a value it holds as absent, whatever the supplier promises
        List<String> spaces = Optional.ofNullable(context.getAndCache(String.join(CACHE_KEY_SEPARATOR, CACHE_SPACES_KEY, link.projectId(), link.name()),
                () -> context.polarionService().findDocumentSpaces(link.projectId(), link.name()))).orElseGet(List::of);
        return spaces.stream()
                .filter(space -> !space.equals(link.space()))
                .filter(space -> link.revision() == null
                        ? !hasBrokenData(probe(context, link, space))
                        : documentExists(context, link, space) || isUnreadableIn(context, link, space))
                .toList();
    }

    private boolean isUnreadableIn(IContext context, DocumentLink link, String space) {
        DocumentProbe probe = probe(context, link, space);
        return probe != null && probe.unreadableOnly();
    }

    private static boolean hasBrokenData(@Nullable DocumentProbe probe) {
        return probe != null && !probe.dataFailures().isEmpty();
    }

    private String describeBrokenLink(DocumentLink link) {
        return "Broken link found: document '%s' does not exist in the space '%s' of the project '%s'.".formatted(
                nameWithRevision(link), link.space(), link.projectId());
    }

    private static String nameWithRevision(DocumentLink link) {
        return link.name() + (link.revision() == null ? "" : (":" + link.revision()));
    }

    /**
     * The location a repair points the link to, or null if the link cannot be fixed. Polarion's own answer comes
     * first: it knows the new location of a document moved or renamed. Otherwise the only other space holding a
     * document of that name.
     */
    private @Nullable DocumentLocation findRepairTarget(IContext context, DocumentLink link) {
        DocumentLocation newLocation = findNewLocation(context, link);
        if (newLocation != null) {
            return newLocation;
        }
        List<String> otherSpaces = findOtherSpaces(context, link);
        return otherSpaces.size() == 1 && !isUnreadableIn(context, link, otherSpaces.getFirst())
                ? new DocumentLocation(otherSpaces.getFirst(), link.name()) : null;
    }

    /**
     * The new location of the document, if Polarion resolves the link to a document moved or renamed meanwhile.
     * Not for a link pinned to a revision: Polarion returns the document as it was then, not where it is now.
     */
    private @Nullable DocumentLocation findNewLocation(IContext context, DocumentLink link) {
        if (link.revision() != null) {
            return null;
        }
        DocumentProbe probe = probe(context, link, link.space());
        if (probe == null || !probe.passed()) {
            return null;
        }
        DocumentLocation location = probe.location();
        if (location.space() == null || location.name() == null || location.equals(new DocumentLocation(link.space(), link.name()))) {
            return null;
        }
        return location;
    }

    /**
     * What Polarion returns for the location of a broken link, if the data of that document shows a failure. The
     * location Polarion returns is named only if the current user can read the document and the location is known.
     */
    private @Nullable String explainDataFailures(IContext context, DocumentLink link) {
        DocumentProbe probe = probe(context, link, link.space());
        if (probe == null || probe.dataFailures().isEmpty()) {
            return null;
        }
        boolean showReturnedLocation = probe.readable() && probe.space() != null && probe.name() != null;
        return "Polarion returns document '%s' in the space '%s'%s, but %s. Polarion data may be out of sync with the repository. A reindex may help.".formatted(
                showReturnedLocation ? probe.name() : link.name(), showReturnedLocation ? probe.space() : link.space(),
                link.revision() == null ? "" : " (revision %s)".formatted(link.revision()), probe.describeFailures());
    }

    private String pointTo(String markup, @Nullable String rawSpace, String rawName, DocumentLink link, DocumentLocation target) {
        String result = markup;
        if (!target.name().equals(link.name())) {
            result = result.replace(DATA_ITEM_NAME_TEMPLATE.formatted(rawName), DATA_ITEM_NAME_TEMPLATE.formatted(escapeAttribute(target.name())));
        }
        String newSpaceAttribute = DATA_SPACE_NAME_TEMPLATE.formatted(escapeAttribute(target.space()));
        return rawSpace == null
                // there was no space provided - insert it before the attribute every such link has
                ? result.replace(DATA_ITEM_NAME_ANCHOR, "%s %s".formatted(newSpaceAttribute, DATA_ITEM_NAME_ANCHOR))
                : result.replace(DATA_SPACE_NAME_TEMPLATE.formatted(rawSpace), newSpaceAttribute);
    }

    private String describeRepairability(IContext context, DocumentLink link) {
        DocumentLocation newLocation = findNewLocation(context, link);
        if (newLocation != null) {
            if (newLocation.name().equals(link.name())) {
                return "The document was moved to the space '%s', the link can be fixed.".formatted(newLocation.space());
            }
            return newLocation.space().equals(link.space())
                    ? "The document was renamed to '%s', the link can be fixed.".formatted(newLocation.name())
                    : "The document was moved to the space '%s' and renamed to '%s', the link can be fixed.".formatted(newLocation.space(), newLocation.name());
        }
        List<String> otherSpaces = findOtherSpaces(context, link);
        return switch (otherSpaces.size()) {
            case 0 -> "The link cannot be fixed: document '%s' was not found in any other space of the project.".formatted(link.name());
            case 1 -> isUnreadableIn(context, link, otherSpaces.getFirst())
                    ? "The link cannot be fixed: the current user cannot read document '%s' in the other space where it was found.".formatted(link.name())
                    : "The document was found in the space '%s', the link can be fixed.".formatted(otherSpaces.getFirst());
            default -> "The link cannot be fixed: document '%s' exists in several spaces (%s).".formatted(link.name(),
                    otherSpaces.stream().map("'%s'"::formatted).collect(Collectors.joining(", ")));
        };
    }

    private static String escapeAttribute(String value) {
        return value.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /**
     * A link as it has to be looked up: the attribute values decoded, the space and the project defaulted the
     * way Polarion does when the link leaves them out.
     */
    private record DocumentLink(@NotNull String markup, @NotNull String name, @NotNull String space, @NotNull String projectId, @Nullable String revision) {

        @SuppressWarnings("deprecation") // commons-text, which took this class over, is not among Polarion's bundles
        static DocumentLink from(String markup, String rawName, @Nullable String rawSpace, @Nullable String rawProjectId, @Nullable String revision, IWorkflowObject entity) {
            String space = rawSpace == null || rawSpace.isBlank() ? DEFAULT_SPACE : StringEscapeUtils.unescapeHtml4(rawSpace);
            String projectId = rawProjectId == null || rawProjectId.isEmpty() ? Objects.requireNonNull(entity.getProjectId()) : rawProjectId;
            return new DocumentLink(markup, StringEscapeUtils.unescapeHtml4(rawName), space, projectId, revision);
        }
    }

}
