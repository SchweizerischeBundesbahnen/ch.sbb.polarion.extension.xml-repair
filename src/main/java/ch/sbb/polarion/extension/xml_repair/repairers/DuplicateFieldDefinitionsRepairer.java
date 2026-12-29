package ch.sbb.polarion.extension.xml_repair.repairers;

import ch.sbb.polarion.extension.xml_repair.service.model.definitions.DeclarationDifference;
import ch.sbb.polarion.extension.xml_repair.service.model.definitions.DuplicateFieldDefinition;
import ch.sbb.polarion.extension.xml_repair.service.model.definitions.DuplicateFieldRepairResult;
import ch.sbb.polarion.extension.xml_repair.service.model.definitions.FieldDeclaration;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * Finds custom fields which a custom fields configuration file ({@code custom-fields.xml} and its per type
 * variants) declares more than once, and removes the declarations after the first one.
 * <p>
 * Polarion reports such a field at startup, and whenever it reads the file again, as
 * {@code For '<prototype> <type> <context>' there are duplicate fields with id '<id>'}. Only a repeat within one
 * file counts: the same id in the global and in the project file, or in the generic and in the per type file,
 * is how a definition is overridden.
 * <p>
 * Unlike the other repairers this one does not implement {@link IRepairer}: it works on a configuration file
 * rather than on a work item, document or test run, so there is no entity to scan. It backs the
 * "Attribute duplicates" page through {@code FieldDefinitionsService}, which reads and writes the files.
 * <p>
 * The repair cuts the declarations out of the text and leaves every other character of the file as it was, so
 * the revision it makes shows nothing but the removed lines. The result is parsed again before it is returned,
 * and anything but exactly the expected declarations left is refused.
 */
public class DuplicateFieldDefinitionsRepairer {

    public static final String NAME = "Duplicate Custom Field Definitions";

    private static final String TAG_FIELDS = "fields";
    private static final String TAG_FIELD = "field";
    private static final String ATTR_ID = "id";
    private static final String BYTE_ORDER_MARK = "\uFEFF";

    /** The file content after a repair, and what was done per requested field. */
    public record Outcome(@NotNull String xml, @NotNull List<DuplicateFieldRepairResult> results) {

        public boolean changed(@NotNull String originalXml) {
            return !xml.equals(originalXml);
        }
    }

    /** One {@code field} element: its place in the text, and a form that is equal for equal declarations. */
    private record Declaration(@NotNull Element element, int position, int start, int end, @Nullable String id, @NotNull Canonical canonical) {
    }

    /**
     * What an element says, however it is written: equal for two elements with the same attributes and the same
     * nested content. The content holds the nested elements as {@code Canonical} and the text between them as
     * {@code String}.
     */
    private record Canonical(@NotNull String tag, @NotNull Map<String, String> attributes, @NotNull List<Object> content) {
    }

    public String getDisplayName() {
        return NAME;
    }

    public String getDescription() {
        return "Finds attributes which a custom fields configuration file declares more than once, and removes the subsequent declarations.";
    }

    /**
     * @param location repository path of the file, repeated in every finding
     * @param xml      content of the file
     * @return one entry per field id declared more than once, in the order the ids first appear in the file
     * @throws IllegalArgumentException if the content is not well-formed XML
     */
    public @NotNull List<DuplicateFieldDefinition> scan(@NotNull String location, @NotNull String xml) {
        List<DuplicateFieldDefinition> duplicates = new ArrayList<>();
        for (Map.Entry<String, List<Declaration>> entry : findDuplicates(readDeclarations(xml)).entrySet()) {
            List<Declaration> declarations = entry.getValue();
            Declaration first = declarations.get(0);
            List<FieldDeclaration> fieldDeclarations = declarations.stream()
                    .map(declaration -> new FieldDeclaration(declaration.position(), lineOf(xml, declaration.start()),
                            attributesOf(declaration.element()), xml.substring(declaration.start(), declaration.end()),
                            declaration.canonical().equals(first.canonical())))
                    .toList();
            List<DeclarationDifference> differences = findDifferences(xml, declarations);
            duplicates.add(new DuplicateFieldDefinition(location, entry.getKey(), differences.isEmpty(), fieldDeclarations, differences));
        }
        return duplicates;
    }

    /**
     * Removes the declarations after the first one for each given field.
     *
     * @param removeDiffering false keeps a subsequent declaration which differs from the first one, and reports
     *                        the field as not repaired; true removes it too
     * @throws IllegalArgumentException if the content is not well-formed XML
     * @throws IllegalStateException    if the declarations cannot be located in the text, or the result is not
     *                                  the expected one. Nothing may be written then
     */
    public @NotNull Outcome repair(@NotNull String location, @NotNull String xml, @NotNull Collection<String> fieldIds, boolean removeDiffering) {
        Map<String, Boolean> removeDifferingByFieldId = new LinkedHashMap<>();
        fieldIds.forEach(fieldId -> removeDifferingByFieldId.put(fieldId, removeDiffering));
        return repair(location, xml, removeDifferingByFieldId);
    }

    /**
     * Removes the declarations after the first one for each given field, deciding per field what happens to a
     * declaration which differs from the first one.
     * <p>
     * Polarion applies the last declaration of a field. So as long as a differing declaration is kept, the last
     * one is kept too, even if it is the same as the first: without it the differing one would take over.
     *
     * @param removeDifferingByFieldId the fields to repair, in the order of the results. The value false keeps a
     *                                 subsequent declaration which differs from the first one, and reports the
     *                                 field as not repaired; true removes it too
     * @throws IllegalArgumentException if the content is not well-formed XML
     * @throws IllegalStateException    if the declarations cannot be located in the text, or the result is not
     *                                  the expected one. Nothing may be written then
     */
    public @NotNull Outcome repair(@NotNull String location, @NotNull String xml, @NotNull Map<String, Boolean> removeDifferingByFieldId) {
        List<Declaration> declarations = readDeclarations(xml);
        Map<String, List<Declaration>> duplicates = findDuplicates(declarations);

        List<Declaration> toRemove = new ArrayList<>();
        List<DuplicateFieldRepairResult> results = new ArrayList<>();
        for (Map.Entry<String, Boolean> field : removeDifferingByFieldId.entrySet()) {
            String fieldId = field.getKey();
            boolean removeDiffering = Boolean.TRUE.equals(field.getValue());
            List<Declaration> fieldDeclarations = duplicates.get(fieldId);
            if (fieldDeclarations == null) {
                results.add(new DuplicateFieldRepairResult(location, fieldId, false, 0, 0,
                        "Issue does not exist anymore, possibly it was already fixed."));
                continue;
            }
            Declaration first = fieldDeclarations.get(0);
            Declaration last = fieldDeclarations.get(fieldDeclarations.size() - 1);
            List<Declaration> subsequent = fieldDeclarations.subList(1, fieldDeclarations.size());
            int differing = removeDiffering ? 0 : (int) subsequent.stream().filter(declaration -> !declaration.canonical().equals(first.canonical())).count();
            boolean lastKeptInEffect = differing > 0 && last.canonical().equals(first.canonical());
            int removed = 0;
            for (Declaration declaration : subsequent) {
                boolean removable = removeDiffering || declaration.canonical().equals(first.canonical());
                if (removable && !(lastKeptInEffect && declaration == last)) {
                    toRemove.add(declaration);
                    removed++;
                }
            }
            int kept = subsequent.size() - removed;
            results.add(new DuplicateFieldRepairResult(location, fieldId, kept == 0, removed, kept, keptMessage(differing, lastKeptInEffect)));
        }

        String repaired = remove(xml, toRemove);
        List<Canonical> expected = declarations.stream().filter(declaration -> !toRemove.contains(declaration)).map(Declaration::canonical).toList();
        List<Canonical> actual = readDeclarations(repaired).stream().map(Declaration::canonical).toList();
        if (!expected.equals(actual)) {
            throw new IllegalStateException("Removing the declarations from '%s' did not give the expected result, the file was left untouched.".formatted(location));
        }
        return new Outcome(repaired, results);
    }

    private @Nullable String keptMessage(int differing, boolean lastKeptInEffect) {
        if (differing == 0) {
            return null;
        }
        String message = "%d subsequent %s from the first one and %s kept.".formatted(differing,
                differing == 1 ? "declaration differs" : "declarations differ", differing == 1 ? "was" : "were");
        return lastKeptInEffect ? message + " The last declaration was kept too, it is the one Polarion applies." : message;
    }

    private @NotNull Map<String, List<Declaration>> findDuplicates(@NotNull List<Declaration> declarations) {
        Map<String, List<Declaration>> byId = new LinkedHashMap<>();
        for (Declaration declaration : declarations) {
            if (declaration.id() != null) {
                byId.computeIfAbsent(declaration.id(), id -> new ArrayList<>()).add(declaration);
            }
        }
        byId.values().removeIf(sameId -> sameId.size() < 2);
        return byId;
    }

    /**
     * The attributes whose value is not the same in every declaration, in the order they first appear, and
     * after them the nested content if that differs.
     */
    private @NotNull List<DeclarationDifference> findDifferences(@NotNull String xml, @NotNull List<Declaration> declarations) {
        List<Map<String, String>> attributes = declarations.stream().map(declaration -> attributesOf(declaration.element())).toList();
        Set<String> names = new LinkedHashSet<>();
        attributes.forEach(map -> names.addAll(map.keySet()));

        List<DeclarationDifference> differences = new ArrayList<>();
        for (String name : names) {
            List<String> values = attributes.stream().map(map -> map.get(name)).toList();
            if (!allEqual(values)) {
                differences.add(new DeclarationDifference(name, values));
            }
        }
        if (!allEqual(declarations.stream().map(declaration -> canonicalContent(declaration.element())).toList())) {
            differences.add(new DeclarationDifference(DeclarationDifference.NESTED_CONTENT,
                    declarations.stream().map(declaration -> innerXml(xml.substring(declaration.start(), declaration.end()))).toList()));
        }
        return differences;
    }

    private boolean allEqual(@NotNull List<?> values) {
        return values.stream().allMatch(value -> Objects.equals(value, values.get(0)));
    }

    /**
     * The direct {@code field} children of the {@code fields} root, which is exactly what Polarion reads. A file
     * with another root declares nothing.
     */
    private @NotNull List<Declaration> readDeclarations(@NotNull String xml) {
        Element root = parse(xml).getDocumentElement();
        if (root == null || !TAG_FIELDS.equals(root.getTagName())) {
            return List.of();
        }
        List<Element> elements = new ArrayList<>();
        for (Node child = root.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element element && TAG_FIELD.equals(element.getTagName())) {
                elements.add(element);
            }
        }
        List<int[]> ranges = findFieldRanges(xml);
        if (ranges.size() != elements.size()) {
            throw new IllegalStateException("Cannot locate the field declarations in the file: %d parsed, %d found in the text.".formatted(elements.size(), ranges.size()));
        }
        List<Declaration> declarations = new ArrayList<>();
        for (int i = 0; i < elements.size(); i++) {
            Element element = elements.get(i);
            String id = element.hasAttribute(ATTR_ID) ? element.getAttribute(ATTR_ID) : null;
            declarations.add(new Declaration(element, i + 1, ranges.get(i)[0], ranges.get(i)[1], id, canonical(element)));
        }
        return declarations;
    }

    private @NotNull Document parse(@NotNull String xml) {
        // A parser reading bytes skips the byte order mark, as Polarion's does; one reading characters refuses it.
        String content = xml.startsWith(BYTE_ORDER_MARK) ? xml.substring(BYTE_ORDER_MARK.length()) : xml;
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setExpandEntityReferences(false);
            return factory.newDocumentBuilder().parse(new InputSource(new StringReader(content)));
        } catch (ParserConfigurationException | SAXException | IOException e) {
            throw new IllegalArgumentException("The file is not well-formed XML: %s".formatted(e.getMessage()), e);
        }
    }

    private @NotNull Map<String, String> attributesOf(@NotNull Element element) {
        Map<String, String> attributes = new TreeMap<>();
        NamedNodeMap nodes = element.getAttributes();
        for (int i = 0; i < nodes.getLength(); i++) {
            attributes.put(nodes.item(i).getNodeName(), nodes.item(i).getNodeValue());
        }
        return attributes;
    }

    private @NotNull Canonical canonical(@NotNull Element element) {
        return new Canonical(element.getTagName(), attributesOf(element), canonicalContent(element));
    }

    private @NotNull List<Object> canonicalContent(@NotNull Element element) {
        List<Object> content = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        for (Node child = element.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element childElement) {
                addText(content, text);
                content.add(canonical(childElement));
            } else if (child.getNodeType() == Node.TEXT_NODE || child.getNodeType() == Node.CDATA_SECTION_NODE) {
                text.append(child.getNodeValue());
            }
        }
        addText(content, text);
        return content;
    }

    /** Ends a run of text: whitespace around it is formatting, and a run of nothing else says nothing. */
    private void addText(@NotNull List<Object> content, @NotNull StringBuilder text) {
        String stripped = text.toString().strip();
        if (!stripped.isEmpty()) {
            content.add(stripped);
        }
        text.setLength(0);
    }

    /** What is written between the start and the end tag of a declaration, null if there is nothing. */
    private @Nullable String innerXml(@NotNull String declarationXml) {
        int startTagEnd = endOfTag(declarationXml, 0);
        int endTagStart = declarationXml.lastIndexOf("</");
        if (endTagStart <= startTagEnd) {
            return null;
        }
        String inner = declarationXml.substring(startTagEnd + 1, endTagStart).strip();
        return inner.isEmpty() ? null : inner;
    }

    private int lineOf(@NotNull String xml, int offset) {
        return (int) xml.chars().limit(offset).filter(c -> c == '\n').count() + 1;
    }

    /**
     * Where each direct {@code field} child of the root starts and ends in the text, as [start, end). The parser
     * does not report positions, so the tags are walked here; comments, CDATA sections, processing instructions
     * and a DOCTYPE are skipped, and a {@code >} inside an attribute value does not end a tag.
     */
    @SuppressWarnings("java:S3776") // one linear walk over the markup, splitting it would only hide the state it carries
    private @NotNull List<int[]> findFieldRanges(@NotNull String xml) {
        List<int[]> ranges = new ArrayList<>();
        int depth = 0;
        int fieldStart = -1;
        int position = nextTag(xml, 0);
        while (position >= 0) {
            int tagEnd = endOfTag(xml, position);
            if (tagEnd < 0) {
                break;
            }
            boolean closing = xml.charAt(position + 1) == '/';
            boolean selfClosing = xml.charAt(tagEnd - 1) == '/';
            boolean field = depth == 1 && TAG_FIELD.equals(tagName(xml, position + 1, tagEnd));
            if (closing) {
                depth--;
                if (depth == 1 && fieldStart >= 0) {
                    ranges.add(new int[]{fieldStart, tagEnd + 1});
                    fieldStart = -1;
                }
            } else if (selfClosing) {
                if (field) {
                    ranges.add(new int[]{position, tagEnd + 1});
                }
            } else {
                if (field) {
                    fieldStart = position;
                }
                depth++;
            }
            position = nextTag(xml, tagEnd + 1);
        }
        return ranges;
    }

    /** The offset of the first tag from here on, past any comment, CDATA section and the like, or -1 if there is none. */
    private int nextTag(@NotNull String xml, int from) {
        int position = xml.indexOf('<', from);
        int skipped = position < 0 ? -1 : skipNonElement(xml, position);
        while (skipped >= 0) {
            position = xml.indexOf('<', skipped);
            skipped = position < 0 ? -1 : skipNonElement(xml, position);
        }
        return position;
    }

    /** The offset after the comment, CDATA section, processing instruction or DOCTYPE at this position, or -1 if it is a tag. */
    private int skipNonElement(@NotNull String xml, int position) {
        if (xml.startsWith("<!--", position)) {
            return after(xml, "-->", position);
        } else if (xml.startsWith("<![CDATA[", position)) {
            return after(xml, "]]>", position);
        } else if (xml.startsWith("<?", position)) {
            return after(xml, "?>", position);
        } else if (xml.startsWith("<!", position)) {
            int end = xml.indexOf('>', position);
            int subset = xml.indexOf('[', position);
            return subset >= 0 && subset < end ? after(xml, "]>", subset) : end + 1;
        }
        return -1;
    }

    private int after(@NotNull String xml, @NotNull String terminator, int from) {
        int found = xml.indexOf(terminator, from);
        return found < 0 ? xml.length() : found + terminator.length();
    }

    /** The offset of the {@code >} closing the tag which starts at the given offset, or -1. */
    private int endOfTag(@NotNull String xml, int tagStart) {
        char quote = 0;
        for (int i = tagStart + 1; i < xml.length(); i++) {
            char c = xml.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                }
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '>') {
                return i;
            }
        }
        return -1;
    }

    private @NotNull String tagName(@NotNull String xml, int from, int tagEnd) {
        int start = xml.charAt(from) == '/' ? from + 1 : from;
        int end = start;
        while (end < tagEnd && !Character.isWhitespace(xml.charAt(end)) && xml.charAt(end) != '/') {
            end++;
        }
        return xml.substring(start, end);
    }

    private @NotNull String remove(@NotNull String xml, @NotNull List<Declaration> declarations) {
        StringBuilder result = new StringBuilder(xml);
        declarations.stream()
                .sorted(Comparator.comparingInt(Declaration::start).reversed())
                .forEach(declaration -> {
                    int[] range = withOwnLine(xml, declaration.start(), declaration.end());
                    result.delete(range[0], range[1]);
                });
        return result.toString();
    }

    /**
     * A declaration alone on its line goes together with its indentation and line break, so that no empty line
     * stays behind. One sharing its line with something else is cut out alone.
     */
    private int[] withOwnLine(@NotNull String xml, int start, int end) {
        int lineStart = start;
        while (lineStart > 0 && isBlank(xml.charAt(lineStart - 1))) {
            lineStart--;
        }
        int lineEnd = end;
        while (lineEnd < xml.length() && isBlank(xml.charAt(lineEnd))) {
            lineEnd++;
        }
        boolean nothingBefore = lineStart == 0 || xml.charAt(lineStart - 1) == '\n';
        boolean nothingAfter = lineEnd == xml.length() || xml.charAt(lineEnd) == '\n' || xml.charAt(lineEnd) == '\r';
        if (!nothingBefore || !nothingAfter) {
            return new int[]{start, end};
        }
        if (lineEnd < xml.length() && xml.charAt(lineEnd) == '\r') {
            lineEnd++;
        }
        if (lineEnd < xml.length() && xml.charAt(lineEnd) == '\n') {
            lineEnd++;
        }
        return new int[]{lineStart, lineEnd};
    }

    private boolean isBlank(char c) {
        return c == ' ' || c == '\t';
    }

}
